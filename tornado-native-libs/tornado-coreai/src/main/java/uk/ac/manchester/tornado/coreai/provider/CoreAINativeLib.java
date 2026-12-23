/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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
package uk.ac.manchester.tornado.coreai.provider;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.coreai.ComputeUnit;
import uk.ac.manchester.tornado.coreai.CoreAIDataType;
import uk.ac.manchester.tornado.coreai.CoreAIModel;
import uk.ac.manchester.tornado.coreai.CoreAIModel.Feature;
import uk.ac.manchester.tornado.coreai.CoreAIModel.Role;
import uk.ac.manchester.tornado.coreai.CoreAIOptions;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Panama binding to {@code libtornado-coreai}, the C interface to Core AI that TornadoVM builds from
 * {@code tornado-native-libs/coreai-swift}. The library is missing where TornadoVM was built without
 * the macOS 27 SDK, and does not load on an older macOS.
 */
public final class CoreAINativeLib {

    private static final SymbolLookup LIBRARY = FFMSupport.loadBundledLibrary("libtornado-coreai.dylib");

    private static final MethodHandle FREE = bind("tornado_coreai_free", FunctionDescriptor.ofVoid(FFMSupport.C_POINTER));
    private static final MethodHandle COMPUTE_UNITS = bind("tornado_coreai_compute_units", FunctionDescriptor.of(FFMSupport.C_INT));
    private static final MethodHandle LOAD = bind("tornado_coreai_load", FunctionDescriptor.of(FFMSupport.C_POINTER, FFMSupport.C_POINTER, FFMSupport.C_POINTER, FFMSupport.C_INT,
            FFMSupport.C_POINTER, FFMSupport.C_POINTER));
    private static final MethodHandle IS_QUEUED = bind("tornado_coreai_is_queued", FunctionDescriptor.of(FFMSupport.C_INT, FFMSupport.C_LONG));
    private static final MethodHandle RELEASE_MODEL = bind("tornado_coreai_release_model", FunctionDescriptor.ofVoid(FFMSupport.C_LONG));
    private static final MethodHandle NEW_STREAM = bind("tornado_coreai_new_stream", FunctionDescriptor.of(FFMSupport.C_LONG, FFMSupport.C_LONG));
    private static final MethodHandle RELEASE_STREAM = bind("tornado_coreai_release_stream", FunctionDescriptor.ofVoid(FFMSupport.C_LONG));
    private static final MethodHandle RUN = bind("tornado_coreai_run", FunctionDescriptor.of(FFMSupport.C_POINTER, FFMSupport.C_LONG, FFMSupport.C_LONG, FFMSupport.C_POINTER,
            FFMSupport.C_POINTER, FFMSupport.C_INT));

    /** Asked once: every launch of a task checks it. */
    private static final Set<ComputeUnit> AVAILABLE = queryComputeUnits();

    private static final FFMSupport.Staging ARGUMENTS = new FFMSupport.Staging();

    private CoreAINativeLib() {
    }

    private static MethodHandle bind(String name, FunctionDescriptor descriptor) {
        return LIBRARY == null ? null : FFMSupport.downcall(LIBRARY, descriptor, name);
    }

    /** Whether the library is there and Core AI has a compute unit to run on. */
    public static boolean isAvailable() {
        return !availableComputeUnits().isEmpty();
    }

    public static Set<ComputeUnit> availableComputeUnits() {
        return AVAILABLE;
    }

    private static Set<ComputeUnit> queryComputeUnits() {
        Set<ComputeUnit> units = EnumSet.noneOf(ComputeUnit.class);
        if (COMPUTE_UNITS != null) {
            int available;
            try {
                available = (int) COMPUTE_UNITS.invokeExact();
            } catch (Throwable t) {
                throw failure(t);
            }
            Arrays.stream(ComputeUnit.values()).filter(unit -> (unit.value() & available) != 0).forEach(units::add);
        }
        return Collections.unmodifiableSet(units);
    }

    static void checkAvailable() {
        if (!isAvailable()) {
            throw new TornadoLibraryTaskNotSupported("Core AI is not available: it needs macOS 27 or newer on Apple silicon, and a TornadoVM built with the macOS 27 SDK");
        }
    }

    public static CoreAIModel load(String path, CoreAIOptions options) {
        checkAvailable();
        if (!Files.exists(Path.of(path))) {
            throw new TornadoRuntimeException("[ERROR] Core AI model not found: " + path);
        }
        long handle;
        String description;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment model = FFMSupport.allocateLong(arena);
            MemorySegment text = FFMSupport.allocatePointer(arena);
            check("load", path, (MemorySegment) LOAD.invokeExact(FFMSupport.allocateCString(arena, path), FFMSupport.allocateCString(arena, options.getFunction()), options.getComputeUnit()
                    .value(), model, text));
            handle = model.get(FFMSupport.C_LONG, 0);
            description = take(text.get(FFMSupport.C_POINTER, 0));
        } catch (Throwable t) {
            throw failure(t);
        }
        try {
            // On the CPU and the Neural Engine Core AI runs a model as soon as it is encoded
            boolean canQueue = options.isQueued() && (options.getComputeUnit() == ComputeUnit.GPU || options.getComputeUnit() == ComputeUnit.DEFAULT);
            boolean queued = canQueue && (int) IS_QUEUED.invokeExact(handle) == 1;
            return new CoreAIModel(path, options, features(description), queued, handle);
        } catch (Throwable t) {
            releaseModel(handle);
            throw failure(t);
        }
    }

    private static List<Feature> features(String description) {
        List<Feature> features = new ArrayList<>();
        for (String line : description.split("\n")) {
            String[] fields = line.split("\t", 4);
            long[] shape = fields[2].isEmpty() ? new long[0] : Arrays.stream(fields[2].split(",")).mapToLong(Long::parseLong).toArray();
            features.add(new Feature(Role.valueOf(fields[0].toUpperCase()), fields[3], CoreAIDataType.valueOf(fields[1].toUpperCase()), shape));
        }
        return features;
    }

    public static void releaseModel(long model) {
        try {
            RELEASE_MODEL.invokeExact(model);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** A Core AI stream on an {@code MTLCommandQueue}. */
    static long newStream(long queue) {
        try {
            return (long) NEW_STREAM.invokeExact(queue);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** Waits for the work on the stream and releases it. */
    static void releaseStream(long stream) {
        try {
            RELEASE_STREAM.invokeExact(stream);
        } catch (Throwable t) {
            throw failure(t);
        }
    }

    /** Return once the run is encoded. */
    static final int NO_WAIT = 0;
    /** Return once the run has finished. */
    static final int WAIT = 1;
    /** Wait for the command queue, encode the run, and return once it has finished. */
    static final int DRAIN_AND_WAIT = 2;

    /** Encodes one run; buffers and byte offsets are in the order of the native library. */
    static void run(CoreAIModel model, long stream, long[] buffers, long[] offsets, int wait) {
        long bytes = buffers.length * 8L;
        MemorySegment arguments = ARGUMENTS.forBytes(2 * bytes);
        MemorySegment.copy(buffers, 0, arguments, FFMSupport.C_LONG, 0, buffers.length);
        MemorySegment.copy(offsets, 0, arguments, FFMSupport.C_LONG, bytes, offsets.length);
        model.withHandle(handle -> {
            try {
                check("run", model.getPath(), (MemorySegment) RUN.invokeExact(handle, stream, arguments, arguments.asSlice(bytes), wait));
            } catch (Throwable t) {
                throw failure(t);
            }
        });
    }

    private static void check(String action, String path, MemorySegment error) throws Throwable {
        if (!error.equals(MemorySegment.NULL)) {
            throw new TornadoRuntimeException("[ERROR] Core AI could not " + action + " " + path + ": " + take(error));
        }
    }

    /** The contents of a string of the library, which is released. */
    private static String take(MemorySegment string) throws Throwable {
        String text = FFMSupport.readCString(string);
        FREE.invokeExact(string);
        return text;
    }

    private static RuntimeException failure(Throwable t) {
        return t instanceof RuntimeException e ? e : new TornadoRuntimeException("[ERROR] Core AI call failed: " + t);
    }
}
