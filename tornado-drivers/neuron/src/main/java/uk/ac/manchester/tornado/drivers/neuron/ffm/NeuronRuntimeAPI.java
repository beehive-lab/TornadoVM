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
package uk.ac.manchester.tornado.drivers.neuron.ffm;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_CHAR;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.api.options.NeuronFlags;
import uk.ac.manchester.tornado.drivers.neuron.NeuronException;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Panama bindings for the Neuron runtime, {@code libnrt.so.1} (package {@code aws-neuronx-runtime-lib}).
 * Models and tensors are passed around as the addresses the runtime returns.
 */
public final class NeuronRuntimeAPI {

    /** A tensor a model reads ({@code input}) or writes. */
    public record TensorInfo(String name, boolean input, long bytes) {
    }

    private static final int NRT_SUCCESS = 0;
    private static final int NRT_RESOURCE = 4;
    private static final int NRT_FRAMEWORK_TYPE_NO_FW = 1;
    private static final int NRT_TENSOR_PLACEMENT_DEVICE = 0;
    private static final int NRT_TENSOR_USAGE_INPUT = 0;

    /** {@code nrt_tensor_info_t}: char name[256]; enum usage; size_t size; enum dtype; uint32_t *shape; uint32_t ndim. */
    private static final long NAME_BYTES = 256;
    private static final long USAGE_OFFSET = 256;
    private static final long SIZE_OFFSET = 264;
    private static final long INFO_BYTES = 296;

    private static final SymbolLookup LIBRARY = load();

    private static final MethodHandle NRT_INIT = bind("nrt_init", C_INT, C_POINTER, C_POINTER);
    private static final MethodHandle NRT_GET_VISIBLE_NC_COUNT = bind("nrt_get_visible_nc_count", C_POINTER);
    private static final MethodHandle NRT_LOAD = bind("nrt_load", C_POINTER, C_LONG, C_INT, C_INT, C_POINTER);
    private static final MethodHandle NRT_UNLOAD = bind("nrt_unload", C_POINTER);
    private static final MethodHandle NRT_GET_MODEL_TENSOR_INFO = bind("nrt_get_model_tensor_info", C_POINTER, C_POINTER);
    private static final MethodHandle NRT_FREE_MODEL_TENSOR_INFO = bind("nrt_free_model_tensor_info", C_POINTER);
    private static final MethodHandle NRT_TENSOR_ALLOCATE = bind("nrt_tensor_allocate", C_INT, C_INT, C_LONG, C_POINTER, C_POINTER);
    private static final MethodHandle NRT_TENSOR_FREE = bindVoid("nrt_tensor_free", C_POINTER);
    private static final MethodHandle NRT_TENSOR_READ = bind("nrt_tensor_read", C_POINTER, C_POINTER, C_LONG, C_LONG);
    private static final MethodHandle NRT_TENSOR_WRITE = bind("nrt_tensor_write", C_POINTER, C_POINTER, C_LONG, C_LONG);
    private static final MethodHandle NRT_ALLOCATE_TENSOR_SET = bind("nrt_allocate_tensor_set", C_POINTER);
    private static final MethodHandle NRT_DESTROY_TENSOR_SET = bindVoid("nrt_destroy_tensor_set", C_POINTER);
    private static final MethodHandle NRT_ADD_TENSOR_TO_TENSOR_SET = bind("nrt_add_tensor_to_tensor_set", C_POINTER, C_POINTER, C_POINTER);
    private static final MethodHandle NRT_EXECUTE = bind("nrt_execute", C_POINTER, C_POINTER, C_POINTER);

    private static final MemorySegment TENSOR_NAME = FFMSupport.allocateCString(FFMSupport.GLOBAL, "tornado");

    private static boolean initialised;

    private NeuronRuntimeAPI() {
    }

    private static SymbolLookup load() {
        var configured = NeuronFlags.RUNTIME_LIBRARY.get();
        return configured.isEmpty() ? FFMSupport.loadLibrary("libnrt.so.1", "/opt/aws/neuron/lib/libnrt.so.1", "libnrt.so") : FFMSupport.loadLibrary(configured);
    }

    private static MethodHandle bind(String name, java.lang.foreign.MemoryLayout... parameters) {
        return LIBRARY == null ? null : FFMSupport.downcall(LIBRARY, FunctionDescriptor.of(C_INT, parameters), name);
    }

    private static MethodHandle bindVoid(String name, java.lang.foreign.MemoryLayout... parameters) {
        return LIBRARY == null ? null : FFMSupport.downcall(LIBRARY, FunctionDescriptor.ofVoid(parameters), name);
    }

    public static boolean isAvailable() {
        return LIBRARY != null;
    }

    /** A call of the runtime that returns its status. */
    private interface Call {
        int invoke() throws Throwable;
    }

    private static int status(Call call) {
        try {
            return call.invoke();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static void check(String function, Call call) {
        int status = status(call);
        if (status != NRT_SUCCESS) {
            throw new NeuronException("[ERROR] " + function + " failed: " + describe(status));
        }
    }

    private static String describe(int status) {
        return switch (status) {
            case 1 -> "NRT_FAILURE (1)";
            case 2 -> "NRT_INVALID (2)";
            case 3 -> "NRT_INVALID_HANDLE (3)";
            case NRT_RESOURCE -> "NRT_RESOURCE (4)";
            case 5 -> "NRT_TIMEOUT (5)";
            case 6 -> "NRT_HW_ERROR (6)";
            case 7 -> "NRT_QUEUE_FULL (7)";
            case 9 -> "NRT_LOAD_NOT_ENOUGH_NC (9)";
            case 10 -> "NRT_UNSUPPORTED_NEFF_VERSION (10)";
            case 13 -> "NRT_UNINITIALIZED (13)";
            default -> "status " + status;
        };
    }

    private static MemorySegment pointer(long address) {
        return MemorySegment.ofAddress(address);
    }

    /** Takes the NeuronCores of this process ({@code NEURON_RT_VISIBLE_CORES}, or all of them) until it exits. */
    public static synchronized void initialise() {
        if (!initialised) {
            try (var arena = Arena.ofConfined()) {
                var empty = FFMSupport.allocateCString(arena, "");
                check("nrt_init", () -> (int) NRT_INIT.invokeExact(NRT_FRAMEWORK_TYPE_NO_FW, empty, empty));
            }
            initialised = true;
        }
    }

    public static int visibleCores() {
        try (var arena = Arena.ofConfined()) {
            var count = FFMSupport.allocateInt(arena);
            check("nrt_get_visible_nc_count", () -> (int) NRT_GET_VISIBLE_NC_COUNT.invokeExact(count));
            return count.get(C_INT, 0);
        }
    }

    /** Loads an executable on {@code core}. */
    public static long load(byte[] executable, int core) {
        try (var arena = Arena.ofConfined()) {
            var bytes = arena.allocate(executable.length, Long.BYTES);
            MemorySegment.copy(executable, 0, bytes, C_CHAR, 0, executable.length);
            var model = FFMSupport.allocatePointer(arena);
            check("nrt_load", () -> (int) NRT_LOAD.invokeExact(bytes, (long) executable.length, core, 1, model));
            return model.get(C_POINTER, 0).address();
        }
    }

    public static void unload(long model) {
        check("nrt_unload", () -> (int) NRT_UNLOAD.invokeExact(pointer(model)));
    }

    /** The tensors of a model. */
    public static List<TensorInfo> tensorInfo(long model) {
        try (var arena = Arena.ofConfined()) {
            var out = FFMSupport.allocatePointer(arena);
            check("nrt_get_model_tensor_info", () -> (int) NRT_GET_MODEL_TENSOR_INFO.invokeExact(pointer(model), out));
            long address = out.get(C_POINTER, 0).address();
            try {
                long count = FFMSupport.asSegment(address, Long.BYTES).get(C_LONG, 0);
                var array = FFMSupport.asSegment(address + Long.BYTES, count * INFO_BYTES);
                var tensors = new ArrayList<TensorInfo>();
                for (long i = 0; i < count; i++) {
                    var info = array.asSlice(i * INFO_BYTES, INFO_BYTES);
                    tensors.add(new TensorInfo(FFMSupport.readCString(info, NAME_BYTES), info.get(C_INT, USAGE_OFFSET) == NRT_TENSOR_USAGE_INPUT, info.get(C_LONG, SIZE_OFFSET)));
                }
                return tensors;
            } finally {
                check("nrt_free_model_tensor_info", () -> (int) NRT_FREE_MODEL_TENSOR_INFO.invokeExact(pointer(address)));
            }
        }
    }

    /** A tensor in the memory of {@code core}. Its contents are undefined. */
    public static long allocateTensor(int core, long bytes) {
        try (var arena = Arena.ofConfined()) {
            var tensor = FFMSupport.allocatePointer(arena);
            int status = status(() -> (int) NRT_TENSOR_ALLOCATE.invokeExact(NRT_TENSOR_PLACEMENT_DEVICE, core, bytes, TENSOR_NAME, tensor));
            if (status == NRT_RESOURCE) {
                throw new TornadoOutOfMemoryException("[ERROR] Unable to allocate " + bytes + " bytes on NeuronCore " + core);
            }
            if (status != NRT_SUCCESS) {
                throw new NeuronException("[ERROR] nrt_tensor_allocate of " + bytes + " bytes failed: " + describe(status));
            }
            return tensor.get(C_POINTER, 0).address();
        }
    }

    public static void freeTensor(long tensor) {
        withPointer(tensor, holder -> {
            NRT_TENSOR_FREE.invokeExact(holder);
        });
    }

    public static void readTensor(long tensor, MemorySegment host, long offset, long bytes) {
        check("nrt_tensor_read", () -> (int) NRT_TENSOR_READ.invokeExact(pointer(tensor), host, offset, bytes));
    }

    public static void writeTensor(long tensor, MemorySegment host, long offset, long bytes) {
        check("nrt_tensor_write", () -> (int) NRT_TENSOR_WRITE.invokeExact(pointer(tensor), host, offset, bytes));
    }

    /** Runs a model once, and returns when it has finished. */
    public static void execute(long model, String[] inputNames, long[] inputs, String[] outputNames, long[] outputs) {
        long inputSet = tensorSet(inputNames, inputs);
        try {
            long outputSet = tensorSet(outputNames, outputs);
            try {
                check("nrt_execute", () -> (int) NRT_EXECUTE.invokeExact(pointer(model), pointer(inputSet), pointer(outputSet)));
            } finally {
                destroyTensorSet(outputSet);
            }
        } finally {
            destroyTensorSet(inputSet);
        }
    }

    private static long tensorSet(String[] names, long[] tensors) {
        try (var arena = Arena.ofConfined()) {
            var out = FFMSupport.allocatePointer(arena);
            check("nrt_allocate_tensor_set", () -> (int) NRT_ALLOCATE_TENSOR_SET.invokeExact(out));
            long set = out.get(C_POINTER, 0).address();
            try {
                for (int i = 0; i < names.length; i++) {
                    var name = FFMSupport.allocateCString(arena, names[i]);
                    var tensor = pointer(tensors[i]);
                    check("nrt_add_tensor_to_tensor_set", () -> (int) NRT_ADD_TENSOR_TO_TENSOR_SET.invokeExact(pointer(set), name, tensor));
                }
            } catch (RuntimeException e) {
                destroyTensorSet(set);
                throw e;
            }
            return set;
        }
    }

    private static void destroyTensorSet(long set) {
        withPointer(set, holder -> {
            NRT_DESTROY_TENSOR_SET.invokeExact(holder);
        });
    }

    private interface PointerCall {
        void invoke(MemorySegment holder) throws Throwable;
    }

    /** The runtime's release functions take the address of the pointer, which they clear. */
    private static void withPointer(long address, PointerCall call) {
        try (var arena = Arena.ofConfined()) {
            var holder = FFMSupport.allocatePointer(arena);
            holder.set(C_POINTER, 0, pointer(address));
            call.invoke(holder);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
