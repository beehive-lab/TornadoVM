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
 *
 */
package uk.ac.manchester.tornado.runtime.ffm;

import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.ref.Cleaner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Shared plumbing for the Panama (java.lang.foreign) bindings, which replace the
 * hand-written JNI libraries each backend used to ship.
 *
 * <p>
 * The source of this class has to compile twice: once under {@code -source 21 --enable-preview},
 * where FFM is a preview API, and once under {@code --release 22}, where it is final. Only the
 * intersection of the two API surfaces may be used here, which rules out the methods that were
 * renamed in 22 ({@code allocateUtf8String} became {@code allocateFrom}, {@code getUtf8String}
 * became {@code getString}, {@code allocateArray} became an {@code allocate} overload). The
 * C-string and array helpers below exist so that no call site has to care.
 */
public final class FFMSupport {

    public static final Linker LINKER = Linker.nativeLinker();

    public static final ValueLayout.OfByte C_CHAR = ValueLayout.JAVA_BYTE;
    public static final ValueLayout.OfInt C_INT = ValueLayout.JAVA_INT;
    public static final ValueLayout.OfLong C_LONG = ValueLayout.JAVA_LONG;
    public static final ValueLayout.OfFloat C_FLOAT = ValueLayout.JAVA_FLOAT;
    public static final ValueLayout.OfDouble C_DOUBLE = ValueLayout.JAVA_DOUBLE;
    public static final AddressLayout C_POINTER = ValueLayout.ADDRESS;

    /**
     * Native memory that lives for the whole VM: symbol lookups and the boxed handles the Java
     * layer keeps addressing by {@code long}.
     */
    public static final Arena GLOBAL = Arena.global();

    private FFMSupport() {
    }

    /**
     * Opens the first of {@code sonames} that dlopen accepts. The candidates are tried in order so
     * that a caller can ask for the versioned soname first ({@code libcuda.so.1}), which is the one
     * a driver installation is guaranteed to ship; the unversioned name only exists when the
     * development package is installed.
     *
     * <p>
     * An {@link IllegalCallerException} is deliberately not caught: that means this module is
     * missing from {@code --enable-native-access}, which is a launcher misconfiguration and not an
     * absent library. Swallowing it would report "no such library" for a library that is right
     * there, which is a much harder thing to diagnose than the exception itself.
     *
     * @return the lookup, or {@code null} if none of the candidates could be loaded.
     */
    public static SymbolLookup loadLibrary(String... sonames) {
        for (var soname : sonames) {
            try {
                return SymbolLookup.libraryLookup(soname, GLOBAL);
            } catch (IllegalArgumentException e) {
                // Not present under this name; fall through to the next candidate.
            }
        }
        return null;
    }

    /**
     * The SDK's {@code lib/} directory, where it unpacks the native libraries it ships: found from
     * where this module was loaded ({@code <sdk>/share/java/tornado/tornado-runtime-*.jar}), so the
     * launcher need not set {@code java.library.path}. Empty when TornadoVM was not loaded from an
     * SDK (from Maven, say, or in a native image) or the SDK has no such directory.
     */
    public static Optional<Path> sdkLibraryDirectory() {
        try {
            var source = FFMSupport.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return Optional.empty();
            }
            var jar = Path.of(source.getLocation().toURI());
            var tornado = jar.getParent();
            if (tornado == null || tornado.getParent() == null || tornado.getParent().getParent() == null) {
                return Optional.empty();
            }
            var lib = tornado.getParent().getParent().resolveSibling("lib");
            return Files.isDirectory(lib) ? Optional.of(lib) : Optional.empty();
        } catch (SecurityException | java.net.URISyntaxException | IllegalArgumentException | java.nio.file.FileSystemNotFoundException e) {
            return Optional.empty();
        }
    }

    /** The directories a library TornadoVM ships is searched in: {@code java.library.path}, then the SDK's {@code lib/}. */
    private static List<String> bundledLibraryDirectories() {
        var directories = new ArrayList<String>(List.of(System.getProperty("java.library.path", "").split(java.io.File.pathSeparator)));
        sdkLibraryDirectory().ifPresent(lib -> directories.add(lib.toString()));
        return directories;
    }

    /**
     * Loads a JNI library TornadoVM ships ({@code name} as for {@link System#loadLibrary}), from
     * {@code java.library.path} or, failing that, from the SDK's {@code lib/}.
     *
     * @throws UnsatisfiedLinkError
     *     if neither has it
     */
    public static void loadBundledJniLibrary(String name) {
        try {
            System.loadLibrary(name);
        } catch (UnsatisfiedLinkError e) {
            Path library = sdkLibraryDirectory().map(lib -> lib.resolve(System.mapLibraryName(name))).filter(Files::isRegularFile).orElseThrow(() -> e);
            System.load(library.toString());
        }
    }

    /**
     * Opens a library TornadoVM ships itself, searching {@code java.library.path} and the SDK's
     * {@code lib/} before falling back to {@link #loadLibrary}. dlopen does not read that property,
     * so a shim unpacked into the SDK's {@code lib/} is not found by soname alone.
     *
     * @return the lookup, or {@code null} if none of the candidates could be loaded.
     */
    public static SymbolLookup loadBundledLibrary(String... sonames) {
        for (var directory : bundledLibraryDirectories()) {
            if (directory.isEmpty()) {
                continue;
            }
            for (var soname : sonames) {
                try {
                    var candidate = Path.of(directory, soname);
                    if (!Files.isRegularFile(candidate)) {
                        continue;
                    }
                    return SymbolLookup.libraryLookup(candidate, GLOBAL);
                } catch (IllegalArgumentException e) {
                    // Also catches InvalidPathException, a subclass. Try the next candidate.
                }
            }
        }
        return loadLibrary(sonames);
    }

    /**
     * Resolves the first of {@code candidates} the library exports.
     *
     * <p>
     * CUDA's headers rename most driver entry points to a versioned symbol ({@code cuCtxCreate} is
     * a macro for {@code cuCtxCreate_v2}), and the unversioned symbol is still exported with the
     * OLD, incompatible ABI. Every binding therefore names the versioned symbol first and the plain
     * one only as a last resort, which is what a C compilation would have linked against.
     */
    public static MemorySegment findSymbol(SymbolLookup lookup, String... candidates) {
        for (var candidate : candidates) {
            var symbol = lookup.find(candidate).orElse(null);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }

    /**
     * Builds a downcall handle for the first exported symbol among {@code candidates}, or returns
     * {@code null} when the library exports none of them. A missing symbol is not fatal by itself:
     * entry points that only exist from a given CUDA version onwards are resolved optionally and
     * the caller degrades instead of failing to load the backend.
     */
    public static MethodHandle downcall(SymbolLookup lookup, FunctionDescriptor descriptor, String... candidates) {
        var symbol = findSymbol(lookup, candidates);
        return symbol == null ? null : LINKER.downcallHandle(symbol, descriptor);
    }

    /**
     * Builds an upcall stub, so that native code can call back into Java.
     *
     * <p>
     * Like the library lookup and the downcall handles, this is a restricted method, and native
     * access is granted per module. Routing every restricted call through this class is what keeps
     * that grant to a single module: a backend that built its own stub would need its own grant, and
     * would fail at run time until someone remembered to add it.
     *
     * @param arena
     *     the lifetime of the stub. A callback the native side keeps -- an OpenCL context error
     *     callback, say -- must outlive every call that might reach it, so it belongs in
     *     {@link #GLOBAL}.
     */
    public static MemorySegment upcallStub(MethodHandle target, FunctionDescriptor descriptor, Arena arena) {
        return LINKER.upcallStub(target, descriptor, arena);
    }

    /** Allocates a NUL-terminated copy of {@code value}. */
    public static MemorySegment allocateCString(SegmentAllocator allocator, String value) {
        var bytes = value.getBytes(StandardCharsets.UTF_8);
        var segment = allocator.allocate(bytes.length + 1L, 1);
        MemorySegment.copy(bytes, 0, segment, C_CHAR, 0, bytes.length);
        segment.set(C_CHAR, bytes.length, (byte) 0);
        return segment;
    }

    /**
     * Reads a NUL-terminated string from a pointer the native side owns. The pointer arrives from a
     * downcall with zero size, so it is reinterpreted before being walked.
     */
    public static String readCString(MemorySegment pointer) {
        if (pointer == null || pointer.equals(MemorySegment.NULL)) {
            return null;
        }
        MemorySegment unbounded = pointer.byteSize() == 0 ? pointer.reinterpret(Long.MAX_VALUE) : pointer;
        long length = 0;
        while (unbounded.get(C_CHAR, length) != 0) {
            length++;
        }
        var bytes = new byte[(int) length];
        MemorySegment.copy(unbounded, C_CHAR, 0, bytes, 0, bytes.length);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Reads a NUL-terminated string that sits at the start of an already-sized segment. */
    public static String readCString(MemorySegment segment, long maxBytes) {
        long length = 0;
        while (length < maxBytes && segment.get(C_CHAR, length) != 0) {
            length++;
        }
        var bytes = new byte[(int) length];
        MemorySegment.copy(segment, C_CHAR, 0, bytes, 0, bytes.length);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Allocates room for {@code count} elements of {@code layout}, naturally aligned. */
    public static MemorySegment allocateArray(SegmentAllocator allocator, MemoryLayout layout, long count) {
        return allocator.allocate(layout.byteSize() * count, layout.byteAlignment());
    }

    /**
     * A small per-thread scratch buffer for the single-word out-parameters the driver writes.
     *
     * <p>
     * Every event created, every capture-status query and every stream created on a transfer needs
     * somewhere for the driver to write one word. Opening an arena for each of those puts three
     * allocations on the issue path of every transfer, and the cost lands inside the device
     * timestamps the profiler reports, because the end event cannot be recorded until the host has
     * finished doing it. The slots below are distinct, so two nested uses do not collide, and the
     * arena is automatic: it goes away with the thread.
     */
    private static final int SCRATCH_BYTES = 32;

    private static final ThreadLocal<MemorySegment> SCRATCH = ThreadLocal.withInitial(() -> Arena.ofAuto().allocate(SCRATCH_BYTES, 8));

    /** Scratch slot for a pointer or {@code size_t} out-parameter, zeroed. */
    public static MemorySegment scratchPointer() {
        var slot = SCRATCH.get().asSlice(0, C_POINTER.byteSize());
        slot.set(C_POINTER, 0, MemorySegment.NULL);
        return slot;
    }

    /** Scratch slot for a {@code long} out-parameter, distinct from {@link #scratchPointer()}. */
    public static MemorySegment scratchLong() {
        var slot = SCRATCH.get().asSlice(8, C_LONG.byteSize());
        slot.set(C_LONG, 0, 0L);
        return slot;
    }

    /** Scratch slot for an {@code int} out-parameter, distinct from the two above. */
    public static MemorySegment scratchInt() {
        var slot = SCRATCH.get().asSlice(16, C_INT.byteSize());
        slot.set(C_INT, 0, 0);
        return slot;
    }

    /** Scratch slot for a {@code float} out-parameter, distinct from the three above. */
    public static MemorySegment scratchFloat() {
        var slot = SCRATCH.get().asSlice(24, C_FLOAT.byteSize());
        slot.set(C_FLOAT, 0, 0.0f);
        return slot;
    }

    /** Allocates a single pointer-sized out-parameter, zeroed. */
    public static MemorySegment allocatePointer(SegmentAllocator allocator) {
        var segment = allocator.allocate(C_POINTER.byteSize(), C_POINTER.byteAlignment());
        segment.set(C_POINTER, 0, MemorySegment.NULL);
        return segment;
    }

    /** Allocates a single {@code int} out-parameter, zeroed. */
    public static MemorySegment allocateInt(SegmentAllocator allocator) {
        var segment = allocator.allocate(C_INT.byteSize(), C_INT.byteAlignment());
        segment.set(C_INT, 0, 0);
        return segment;
    }

    /** Allocates a single {@code long}/{@code size_t} out-parameter, zeroed. */
    public static MemorySegment allocateLong(SegmentAllocator allocator) {
        var segment = allocator.allocate(C_LONG.byteSize(), C_LONG.byteAlignment());
        segment.set(C_LONG, 0, 0L);
        return segment;
    }

    /** Copies {@code values} into a fresh native {@code long} array. */
    public static MemorySegment allocateLongArray(SegmentAllocator allocator, long[] values) {
        var segment = allocateArray(allocator, C_LONG, Math.max(values.length, 1));
        MemorySegment.copy(values, 0, segment, C_LONG, 0, values.length);
        return segment;
    }

    /**
     * A reusable per-thread native buffer, for the places where bytes have to cross between the
     * Java heap and a downcall.
     *
     * <p>
     * A downcall cannot address the Java heap, so an array argument or an info query answered into a
     * {@code byte[]} has to go through native memory. Allocating that memory per call would put an
     * allocation on paths that run per transfer and per event; a buffer that is per-thread and
     * grows to fit is reused instead, leaving one copy and no allocation.
     *
     * <p>
     * Each call site holds its own instance, because a single buffer cannot serve two purposes at
     * once. Within one instance, a caller must be done with the segment before asking for another:
     * every use here reads or writes it and returns before the next call.
     */
    public static final class Staging {

        private static final Cleaner CLEANER = Cleaner.create();

        private final ThreadLocal<Slot> slots = ThreadLocal.withInitial(Slot::new);

        private static final class Slot {
            private final Memory memory = new Memory();
            private MemorySegment segment;

            private Slot() {
                CLEANER.register(this, memory);
            }
        }

        /**
         * The native memory of a slot. The cleaner frees it after the thread has ended, so it must not refer to the slot.
         */
        private static final class Memory implements Runnable {
            private Arena arena;

            @Override
            public void run() {
                if (arena != null) {
                    arena.close();
                }
            }
        }

        /** A zeroed segment of at least {@code byteSize} bytes, for use by the calling thread. */
        public MemorySegment forBytes(long byteSize) {
            return forOverwrite(byteSize).fill((byte) 0);
        }

        /**
         * As {@link #forBytes}, but with whatever the last use left in it: for a transfer, which overwrites every
         * byte before one is read.
         */
        public MemorySegment forOverwrite(long byteSize) {
            var slot = slots.get();
            if (slot.segment == null || slot.segment.byteSize() < byteSize) {
                grow(slot, byteSize);
            }
            return slot.segment.asSlice(0, byteSize);
        }

        private static void grow(Slot slot, long byteSize) {
            // The old memory goes first, so that a large buffer is never held twice. The slot is empty until the
            // allocation has succeeded: if it fails, the next call starts from nothing.
            slot.segment = null;
            slot.memory.run();
            slot.memory.arena = null;
            // Shared, because the cleaner thread closes it.
            var arena = sharedArena();
            slot.memory.arena = arena;
            slot.segment = arena.allocate(Math.max(byteSize, 1), 8);
        }
    }

    /** Turns a raw address into a segment of the given size that can be read and written. */
    public static MemorySegment asSegment(long address, long byteSize) {
        return MemorySegment.ofAddress(address).reinterpret(byteSize);
    }

    /**
     * An arena for memory that outlives the allocating call and is used from any thread, closed
     * explicitly by its owner. On the JVM this is {@link Arena#ofShared()}. In a GraalVM native
     * image it is an automatic arena whose {@code close()} leaves the memory to the garbage
     * collector: shared arenas there need {@code -H:+SharedArenaSupport}, which the image builder
     * cannot combine with its Vector API support.
     */
    public static Arena sharedArena() {
        if (System.getProperty("org.graalvm.nativeimage.imagecode") == null) {
            // Checkstyle: allow shared arena (the one place that may create it, on the JVM only)
            return Arena.ofShared();
            // Checkstyle: end shared arena
        }
        return new AutoArena();
    }

    private static final class AutoArena implements Arena {
        private final Arena arena = Arena.ofAuto();

        @Override
        public MemorySegment allocate(long byteSize, long byteAlignment) {
            return arena.allocate(byteSize, byteAlignment);
        }

        @Override
        public MemorySegment.Scope scope() {
            return arena.scope();
        }

        @Override
        public void close() {
            // freed by the garbage collector once unreachable
        }
    }
}
