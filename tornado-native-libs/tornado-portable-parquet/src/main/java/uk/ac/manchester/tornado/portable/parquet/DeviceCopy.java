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
package uk.ac.manchester.tornado.portable.parquet;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.List;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.runtime.ffm.ROCmLibraries;

/**
 * Copies between host memory and a TornadoVM device buffer, on the execution plan's stream, for the
 * backends whose library tasks get raw device addresses: CUDA (driver API) and HIP. Every copy is
 * queued on the plan's stream, so it is ordered after the kernels that produced its source, and the
 * stream is synchronised before the host memory is released.
 */
abstract class DeviceCopy {

    abstract void toDevice(long stream, long device, MemorySegment host, long bytes);

    abstract void toHost(long stream, MemorySegment host, long device, long bytes);

    abstract void synchronize(long stream);

    static DeviceCopy forBackend(TornadoVMBackendType backend) {
        return switch (backend) {
            case CUDA -> Cuda.INSTANCE.available() ? Cuda.INSTANCE : null;
            case HIP -> Hip.INSTANCE.available() ? Hip.INSTANCE : null;
            default -> null;
        };
    }

    private static void check(int status, String what) {
        if (status != 0) {
            throw new TornadoRuntimeException("[ERROR] tier C Parquet: " + what + " failed with status " + status);
        }
    }

    private static int invoke(MethodHandle handle, Object... args) {
        try {
            return (int) handle.invokeWithArguments(args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] tier C Parquet: " + t);
        }
    }

    private static final class Cuda extends DeviceCopy {
        static final Cuda INSTANCE = new Cuda();
        private final MethodHandle htod;
        private final MethodHandle dtoh;
        private final MethodHandle sync;

        private Cuda() {
            SymbolLookup cuda = FFMSupport.loadLibrary("libcuda.so.1", "libcuda.so", "nvcuda.dll");
            htod = cuda == null ? null : FFMSupport.downcall(cuda, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_LONG), "cuMemcpyHtoDAsync_v2", "cuMemcpyHtoDAsync");
            dtoh = cuda == null ? null : FFMSupport.downcall(cuda, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_LONG), "cuMemcpyDtoHAsync_v2", "cuMemcpyDtoHAsync");
            sync = cuda == null ? null : FFMSupport.downcall(cuda, FunctionDescriptor.of(C_INT, C_LONG), "cuStreamSynchronize");
        }

        boolean available() {
            return htod != null && dtoh != null && sync != null;
        }

        @Override
        void toDevice(long stream, long device, MemorySegment host, long bytes) {
            if (bytes > 0) {
                check(invoke(htod, device, host.address(), bytes, stream), "cuMemcpyHtoDAsync");
            }
        }

        @Override
        void toHost(long stream, MemorySegment host, long device, long bytes) {
            if (bytes > 0) {
                check(invoke(dtoh, host.address(), device, bytes, stream), "cuMemcpyDtoHAsync");
            }
        }

        @Override
        void synchronize(long stream) {
            check(invoke(sync, stream), "cuStreamSynchronize");
        }
    }

    private static final class Hip extends DeviceCopy {
        static final Hip INSTANCE = new Hip();
        private static final int HOST_TO_DEVICE = 1;
        private static final int DEVICE_TO_HOST = 2;
        private final MethodHandle copy;
        private final MethodHandle sync;

        private Hip() {
            SymbolLookup hip = ROCmLibraries.load(List.of("libamdhip64.so.7", "libamdhip64.so.6", "libamdhip64.so"), List.of("amdhip64_7.dll", "amdhip64_6.dll"));
            copy = hip == null ? null : FFMSupport.downcall(hip, FunctionDescriptor.of(C_INT, C_LONG, C_LONG, C_LONG, C_INT, C_LONG), "hipMemcpyAsync");
            sync = hip == null ? null : FFMSupport.downcall(hip, FunctionDescriptor.of(C_INT, C_LONG), "hipStreamSynchronize");
        }

        boolean available() {
            return copy != null && sync != null;
        }

        @Override
        void toDevice(long stream, long device, MemorySegment host, long bytes) {
            if (bytes > 0) {
                check(invoke(copy, device, host.address(), bytes, HOST_TO_DEVICE, stream), "hipMemcpyAsync");
            }
        }

        @Override
        void toHost(long stream, MemorySegment host, long device, long bytes) {
            if (bytes > 0) {
                check(invoke(copy, host.address(), device, bytes, DEVICE_TO_HOST, stream), "hipMemcpyAsync");
            }
        }

        @Override
        void synchronize(long stream) {
            check(invoke(sync, stream), "hipStreamSynchronize");
        }
    }
}
