/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package uk.ac.manchester.tornado.runtime.library.spi;

import uk.ac.manchester.tornado.api.options.Option;
import uk.ac.manchester.tornado.api.options.LibraryFlags;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which AMD GPU architectures a native library has code for, so that a library provider claims only
 * the HIP devices that library can run on.
 *
 * <p>A HIP library carries its device code in an ELF section {@code .hip_fatbin}: a sequence of
 * clang offload bundles, each listing one entry per architecture it was compiled for
 * ({@code hipv4-amdgcn-amd-amdhsa--gfx942}). Every bundle of a library lists the same
 * architectures, so the first bundle's header is enough; reading it touches a few kilobytes even
 * of a multi-gigabyte library. AMD's ROCm-DS libraries (hipDF, hipVS), for one, are built for the
 * CDNA GPUs only (gfx90a, gfx942, gfx950): a Radeon GPU can load them but finds no code to run.
 *
 * <p>{@code -Dtornado.lib.<name>.gpuTargets=gfx942,gfx950} replaces what is read from the file,
 * and {@code -Dtornado.lib.gpuTargetCheck=false} turns the check off (every architecture runs, as
 * before the check existed). When the targets cannot be read -- the library is not loaded, not ELF,
 * or its bundles are compressed -- the answer is "unknown" and the check passes.
 */
public final class GpuCodeObjects {

    private static final String BUNDLE_MAGIC = "__CLANG_OFFLOAD_BUNDLE__";
    private static final String AMDGCN_PREFIX = "amdgcn-amd-amdhsa--";

    /** Targets per library path; an empty set means "could not be read". */
    private static final Map<Path, Set<String>> TARGETS = new ConcurrentHashMap<>();

    private GpuCodeObjects() {
    }

    /**
     * Whether the loaded library whose file name is {@code libraryFileName} (for example
     * {@code libcudf.so}) has code for the AMD GPU architecture {@code architecture} (for example
     * {@code gfx1201} or {@code gfx942:sramecc+:xnack-}). True when either is unknown.
     *
     * @param override
     *     the option that names the library's architectures instead, such as {@code tornado.lib.cudf.gpu.targets}
     */
    public static boolean runsOn(Option<String> override, String libraryFileName, String architecture) {
        if (architecture == null || architecture.isBlank() || !LibraryFlags.GPU_TARGET_CHECK.get()) {
            return true;
        }
        Set<String> targets = targets(override, libraryFileName);
        return targets.isEmpty() || covers(targets, architecture);
    }

    /**
     * The AMD GPU architectures of the loaded library {@code libraryFileName}, from the override
     * property or the library file; empty when unknown.
     */
    public static Set<String> targets(Option<String> override, String libraryFileName) {
        String stated = override.find().orElse("");
        if (!stated.isBlank()) {
            Set<String> targets = new LinkedHashSet<>();
            Arrays.stream(stated.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(targets::add);
            return Collections.unmodifiableSet(targets);
        }
        Path path = loadedLibrary(libraryFileName);
        return path == null ? Set.of() : TARGETS.computeIfAbsent(path, GpuCodeObjects::readTargets);
    }

    /**
     * Whether code compiled for one of {@code targets} runs on {@code architecture}: the same
     * processor, or a generic target of its family ({@code gfx11-generic} runs on every gfx11xx).
     * Target features ({@code :xnack-}) are ignored.
     */
    public static boolean covers(Set<String> targets, String architecture) {
        String processor = processor(architecture);
        for (String target : targets) {
            String t = processor(target);
            if (t.equals(processor) || (t.endsWith("-generic") && genericFamily(t, processor))) {
                return true;
            }
        }
        return false;
    }

    private static String processor(String architecture) {
        String a = architecture.trim().toLowerCase(Locale.ROOT);
        int colon = a.indexOf(':');
        return colon < 0 ? a : a.substring(0, colon);
    }

    /** LLVM's generic AMDGPU targets and the processors each runs on. */
    private static boolean genericFamily(String generic, String processor) {
        return switch (generic) {
            case "gfx9-generic" -> processor.matches("gfx90[0-9c]");
            case "gfx9-4-generic" -> processor.matches("gfx94[0-9]|gfx950");
            case "gfx10-1-generic" -> processor.startsWith("gfx101");
            case "gfx10-3-generic" -> processor.startsWith("gfx103");
            case "gfx11-generic" -> processor.startsWith("gfx11");
            case "gfx12-generic" -> processor.startsWith("gfx120");
            default -> false;
        };
    }

    /** The path of the loaded library with this file name, from {@code /proc/self/maps}; null if none. */
    private static Path loadedLibrary(String libraryFileName) {
        Path maps = Path.of("/proc/self/maps");
        if (!Files.isReadable(maps)) {
            return null;
        }
        try (var lines = Files.lines(maps)) {
            return lines.map(line -> {
                int slash = line.indexOf('/');
                return slash < 0 ? null : line.substring(slash);
            }).filter(p -> p != null && isLibrary(Path.of(p).getFileName().toString(), libraryFileName)).findFirst().map(Path::of).orElse(null);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** {@code libcudf.so} names the loaded file {@code libcudf.so.26} as well: the maps hold the resolved name. */
    static boolean isLibrary(String fileName, String libraryFileName) {
        return fileName.equals(libraryFileName) || (fileName.startsWith(libraryFileName + ".") && fileName.substring(libraryFileName.length() + 1).matches("[0-9.]+"));
    }

    /** The AMD architectures of the first offload bundle in {@code .hip_fatbin}; empty if unreadable. */
    static Set<String> readTargets(Path library) {
        try (FileChannel file = FileChannel.open(library, StandardOpenOption.READ)) {
            long section = fatbinOffset(file);
            if (section < 0) {
                return Set.of();
            }
            // Most headers fit in 4 KB; a build for many processor/feature combinations may not.
            for (int length : new int[] { 4096, MAX_HEADER }) {
                Set<String> targets = parseHeader(read(file, section, length));
                if (targets != null) {
                    return targets;
                }
            }
            return Set.of();
        } catch (IOException | RuntimeException e) {
            return Set.of();
        }
    }

    /** The largest bundle header read: far beyond any real list of targets. */
    private static final int MAX_HEADER = 1 << 20;

    /**
     * The AMD architectures listed by the bundle header at the start of {@code header}; empty when
     * it is not an uncompressed bundle, null when an entry runs past the bytes read (read more).
     */
    static Set<String> parseHeader(ByteBuffer header) {
        byte[] magic = new byte[BUNDLE_MAGIC.length()];
        if (header.limit() < 32) {
            return Set.of();
        }
        header.get(0, magic);
        if (!BUNDLE_MAGIC.equals(new String(magic, StandardCharsets.US_ASCII))) {
            return Set.of(); // compressed (CCOB) or another format: unknown
        }
        long entries = header.getLong(24);
        long at = 32;
        Set<String> targets = new LinkedHashSet<>();
        for (long i = 0; i < entries; i++) {
            if (at + 24 > header.limit()) {
                return null;
            }
            long idLength = header.getLong((int) at + 16);
            at += 24;
            if (idLength <= 0 || idLength > MAX_HEADER) {
                return Set.of(); // malformed: unknown
            }
            if (at + idLength > header.limit()) {
                return null;
            }
            byte[] id = new byte[(int) idLength];
            header.get((int) at, id);
            at += idLength;
            String entry = new String(id, StandardCharsets.US_ASCII);
            int amdgcn = entry.indexOf(AMDGCN_PREFIX);
            if (amdgcn >= 0) {
                targets.add(entry.substring(amdgcn + AMDGCN_PREFIX.length()));
            }
        }
        return Collections.unmodifiableSet(targets);
    }

    /** File offset of the {@code .hip_fatbin} section of a 64-bit little-endian ELF file; -1 if none. */
    private static long fatbinOffset(FileChannel file) throws IOException {
        ByteBuffer elf = read(file, 0, 64);
        if (elf.limit() < 64 || elf.getInt(0) != 0x464c457f || elf.get(4) != 2 || elf.get(5) != 1) {
            return -1;
        }
        long sectionTable = elf.getLong(0x28);
        int entrySize = Short.toUnsignedInt(elf.getShort(0x3a));
        int count = Short.toUnsignedInt(elf.getShort(0x3c));
        int namesIndex = Short.toUnsignedInt(elf.getShort(0x3e));
        if (entrySize < 64 || count == 0 || namesIndex >= count) {
            return -1;
        }
        ByteBuffer sections = read(file, sectionTable, entrySize * count);
        long namesOffset = sections.getLong(namesIndex * entrySize + 0x18);
        long namesSize = sections.getLong(namesIndex * entrySize + 0x20);
        ByteBuffer names = read(file, namesOffset, (int) Math.min(namesSize, 1 << 20));
        for (int i = 0; i < count; i++) {
            int base = i * entrySize;
            if (".hip_fatbin".equals(name(names, sections.getInt(base)))) {
                return sections.getLong(base + 0x18);
            }
        }
        return -1;
    }

    private static String name(ByteBuffer names, int offset) {
        if (offset < 0 || offset >= names.limit()) {
            return "";
        }
        int end = offset;
        while (end < names.limit() && names.get(end) != 0) {
            end++;
        }
        byte[] bytes = new byte[end - offset];
        names.get(offset, bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static ByteBuffer read(FileChannel file, long position, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (buffer.hasRemaining() && file.read(buffer, position + buffer.position()) > 0) {
            // keep reading until full or end of file
        }
        return buffer.flip();
    }
}
