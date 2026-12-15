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

import uk.ac.manchester.tornado.api.options.LibraryFlags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * How {@link GpuCodeObjects} reads the AMD architectures of a library and matches a device's
 * architecture against them. The libraries are synthetic ELF files with a {@code .hip_fatbin}
 * section, laid out the way clang's offload bundler writes one.
 */
class GpuCodeObjectsTest {

    @TempDir
    Path dir;

    @AfterEach
    void clearProperties() {
        System.clearProperty("tornado.lib.test.gpuTargets");
        System.clearProperty("tornado.lib.gpuTargetCheck");
    }

    @Test
    void readsTheArchitecturesOfTheFirstBundle() throws IOException {
        Path library = elf(bundle("host-x86_64-unknown-linux-gnu-", "hipv4-amdgcn-amd-amdhsa--gfx90a", "hipv4-amdgcn-amd-amdhsa--gfx942", "hipv4-amdgcn-amd-amdhsa--gfx950"));
        assertEquals(List.of("gfx90a", "gfx942", "gfx950"), List.copyOf(GpuCodeObjects.readTargets(library)));
    }

    @Test
    void keepsTargetFeaturesAndGenericTargets() throws IOException {
        Path library = elf(bundle("host-x86_64-unknown-linux-gnu-", "hipv4-amdgcn-amd-amdhsa--gfx942:sramecc+:xnack-", "hipv4-amdgcn-amd-amdhsa--gfx11-generic"));
        assertEquals(List.of("gfx942:sramecc+:xnack-", "gfx11-generic"), List.copyOf(GpuCodeObjects.readTargets(library)));
    }

    @Test
    void unknownWhenThereIsNoFatbinOrItIsCompressed() throws IOException {
        Path noFatbin = dir.resolve("plain.so");
        Files.write(noFatbin, new byte[] { 0x7f, 'E', 'L', 'F', 2, 1, 1 });
        assertTrue(GpuCodeObjects.readTargets(noFatbin).isEmpty());

        byte[] compressed = new byte[64];
        compressed[0] = 'C';
        compressed[1] = 'C';
        compressed[2] = 'O';
        compressed[3] = 'B';
        assertTrue(GpuCodeObjects.readTargets(elf(compressed)).isEmpty());
    }

    @Test
    void readsAHeaderLongerThanTheFirstRead() throws IOException {
        // many processor/feature combinations: the header outgrows 4 KB, and the last target still counts
        String[] ids = new String[202];
        ids[0] = "host-x86_64-unknown-linux-gnu-";
        for (int i = 1; i < 201; i++) {
            ids[i] = "hipv4-amdgcn-amd-amdhsa--gfx90a:sramecc+:xnack" + (i % 2 == 0 ? "+" : "-") + ":feature" + i;
        }
        ids[201] = "hipv4-amdgcn-amd-amdhsa--gfx1201";
        Set<String> targets = GpuCodeObjects.readTargets(elf(bundle(65536, ids)));
        assertEquals(201, targets.size());
        assertTrue(GpuCodeObjects.covers(targets, "gfx1201"));
    }

    @Test
    void aTruncatedHeaderIsUnknown() throws IOException {
        byte[] full = bundle("host-x86_64-unknown-linux-gnu-", "hipv4-amdgcn-amd-amdhsa--gfx942");
        byte[] cut = java.util.Arrays.copyOf(full, 40); // the entry count promises more than the section holds
        assertTrue(GpuCodeObjects.readTargets(elf(cut)).isEmpty());
    }

    @Test
    void versionedLibraryNames() {
        assertTrue(GpuCodeObjects.isLibrary("libcudf.so", "libcudf.so"));
        assertTrue(GpuCodeObjects.isLibrary("libcudf.so.26", "libcudf.so"));
        assertTrue(GpuCodeObjects.isLibrary("libcuvs.so.26.02.00", "libcuvs.so"));
        assertFalse(GpuCodeObjects.isLibrary("libcudf.so.backup", "libcudf.so"));
        assertFalse(GpuCodeObjects.isLibrary("libcudf_kafka.so", "libcudf.so"));
    }

    @Test
    void matchesProcessorsIgnoringFeatures() {
        Set<String> cdna = Set.of("gfx90a", "gfx942", "gfx950");
        assertTrue(GpuCodeObjects.covers(cdna, "gfx942:sramecc+:xnack-"));
        assertTrue(GpuCodeObjects.covers(cdna, "gfx90a"));
        assertFalse(GpuCodeObjects.covers(cdna, "gfx1201"));
        assertFalse(GpuCodeObjects.covers(cdna, "gfx1100"));
        assertFalse(GpuCodeObjects.covers(cdna, "gfx940x"));
    }

    @Test
    void genericTargetsRunOnTheirFamily() {
        assertTrue(GpuCodeObjects.covers(Set.of("gfx12-generic"), "gfx1201"));
        assertTrue(GpuCodeObjects.covers(Set.of("gfx11-generic"), "gfx1151"));
        assertTrue(GpuCodeObjects.covers(Set.of("gfx9-4-generic"), "gfx942"));
        assertTrue(GpuCodeObjects.covers(Set.of("gfx9-4-generic"), "gfx950"));
        assertFalse(GpuCodeObjects.covers(Set.of("gfx11-generic"), "gfx1201"));
        assertFalse(GpuCodeObjects.covers(Set.of("gfx9-4-generic"), "gfx90a"));
    }

    @Test
    void overrideAndOffSwitch() {
        try {
            System.setProperty("tornado.lib.cudf.gpu.targets", "gfx942, gfx950");
            assertEquals(Set.of("gfx942", "gfx950"), GpuCodeObjects.targets(LibraryFlags.CUDF_GPU_TARGETS, "libnot-loaded.so"));
            assertFalse(GpuCodeObjects.runsOn(LibraryFlags.CUDF_GPU_TARGETS, "libnot-loaded.so", "gfx1201"));
            assertTrue(GpuCodeObjects.runsOn(LibraryFlags.CUDF_GPU_TARGETS, "libnot-loaded.so", "gfx942:sramecc+:xnack-"));

            System.setProperty("tornado.lib.gpu.target.check", "false");
            assertTrue(GpuCodeObjects.runsOn(LibraryFlags.CUDF_GPU_TARGETS, "libnot-loaded.so", "gfx1201"));
        } finally {
            System.clearProperty("tornado.lib.cudf.gpu.targets");
            System.clearProperty("tornado.lib.gpu.target.check");
        }
    }

    @Test
    void unknownLibraryOrArchitectureRuns() {
        assertTrue(GpuCodeObjects.runsOn(LibraryFlags.CUDF_GPU_TARGETS, "libnot-loaded.so", "gfx1201"));
        assertTrue(GpuCodeObjects.runsOn(LibraryFlags.CUDF_GPU_TARGETS, "libnot-loaded.so", null));
    }

    /** One offload bundle: magic, entry count, then (offset, size, id length, id) per entry. */
    private static byte[] bundle(String... ids) {
        return bundle(4096, ids);
    }

    private static byte[] bundle(int size, String... ids) {
        ByteBuffer b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        b.put("__CLANG_OFFLOAD_BUNDLE__".getBytes(StandardCharsets.US_ASCII));
        b.putLong(ids.length);
        long offset = 4096;
        for (String id : ids) {
            byte[] bytes = id.getBytes(StandardCharsets.US_ASCII);
            b.putLong(offset).putLong(id.startsWith("host") ? 0 : 1024).putLong(bytes.length).put(bytes);
            offset += 1024;
        }
        return b.array();
    }

    /** A 64-bit little-endian ELF file whose sections are a name table and {@code .hip_fatbin}. */
    private Path elf(byte[] fatbin) throws IOException {
        byte[] names = "\0.shstrtab\0.hip_fatbin\0".getBytes(StandardCharsets.US_ASCII);
        int namesAt = 64;
        int fatbinAt = 4096;
        int sectionsAt = fatbinAt + fatbin.length;
        ByteBuffer file = ByteBuffer.allocate(sectionsAt + 3 * 64).order(ByteOrder.LITTLE_ENDIAN);
        file.putInt(0, 0x464c457f).put(4, (byte) 2).put(5, (byte) 1).put(6, (byte) 1);
        file.putLong(0x28, sectionsAt).putShort(0x3a, (short) 64).putShort(0x3c, (short) 3).putShort(0x3e, (short) 1);
        file.put(namesAt, names);
        file.put(fatbinAt, fatbin);
        // section 1: .shstrtab (name offset 1); section 2: .hip_fatbin (name offset 11)
        file.putInt(sectionsAt + 64, 1).putLong(sectionsAt + 64 + 0x18, namesAt).putLong(sectionsAt + 64 + 0x20, names.length);
        file.putInt(sectionsAt + 128, 11).putLong(sectionsAt + 128 + 0x18, fatbinAt).putLong(sectionsAt + 128 + 0x20, fatbin.length);
        Path path = Files.createTempFile(dir, "lib", ".so");
        Files.write(path, file.array());
        return path;
    }
}
