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
package uk.ac.manchester.tornado.portable;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.List;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.runtime.ffm.ROCmLibraries;

/**
 * Fills 32-bit words of a device buffer on a stream (hipMemsetD32Async, cuMemsetD32Async): how a
 * library task that has no rows to work on writes its zero counts without running a nested plan.
 */
final class DeviceMemset {

    private static MethodHandle hip;
    private static MethodHandle cuda;
    private static boolean hipLoaded;
    private static boolean cudaLoaded;

    private DeviceMemset() {
    }

    /** Whether {@code backend} has the fill this class needs. */
    static synchronized boolean available(TornadoVMBackendType backend) {
        return handle(backend) != null;
    }

    /** Sets {@code words} 32-bit words at {@code device} to {@code value}, queued on {@code stream}. */
    static void fill32(TornadoVMBackendType backend, long device, int value, long words, long stream) {
        MethodHandle h;
        synchronized (DeviceMemset.class) {
            h = handle(backend);
        }
        if (h == null) {
            throw new TornadoRuntimeException("[ERROR] tier B: no device fill for " + backend);
        }
        int status;
        try {
            status = (int) h.invoke(device, value, words, stream);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new TornadoRuntimeException("[ERROR] tier B device fill: " + t);
        }
        if (status != 0) {
            throw new TornadoRuntimeException("[ERROR] tier B device fill failed with status " + status);
        }
    }

    private static MethodHandle handle(TornadoVMBackendType backend) {
        if (backend == TornadoVMBackendType.HIP) {
            if (!hipLoaded) {
                hipLoaded = true;
                SymbolLookup lib = ROCmLibraries.load(List.of("libamdhip64.so.7", "libamdhip64.so.6", "libamdhip64.so"), List.of("amdhip64_7.dll", "amdhip64_6.dll"));
                hip = lib == null ? null : FFMSupport.downcall(lib, FunctionDescriptor.of(C_INT, C_LONG, C_INT, C_LONG, C_LONG), "hipMemsetD32Async");
            }
            return hip;
        }
        if (backend == TornadoVMBackendType.CUDA) {
            if (!cudaLoaded) {
                cudaLoaded = true;
                SymbolLookup lib = FFMSupport.loadLibrary("libcuda.so.1", "libcuda.so", "nvcuda.dll");
                cuda = lib == null ? null : FFMSupport.downcall(lib, FunctionDescriptor.of(C_INT, C_LONG, C_INT, C_LONG, C_LONG), "cuMemsetD32Async");
            }
            return cuda;
        }
        return null;
    }
}
