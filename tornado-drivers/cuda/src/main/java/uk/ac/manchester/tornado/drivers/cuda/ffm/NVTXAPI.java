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
package uk.ac.manchester.tornado.drivers.cuda.ffm;

import uk.ac.manchester.tornado.runtime.ffm.DowncallHandles;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_POINTER;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.findSymbol;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Panama bindings for the NVTX ranges the backend publishes so that Nsight Systems can attribute
 * time to task graphs, library tasks and individual kernels.
 *
 * <p>
 * NVTX v3 is header-only and dispatches through an injection library at run time, which is not
 * something a Panama binding can reproduce; the ABI-stable entry points live in
 * {@code libnvToolsExt}, the compatibility library the CUDA toolkit still ships. When that library
 * is absent every method here is a no-op, exactly as an NVTX build with no profiler attached is.
 */
public final class NVTXAPI {

    private static final SymbolLookup LIBNVTX = FFMSupport.loadLibrary("libnvToolsExt.so.1", "libnvToolsExt.so", "nvToolsExt64_1.dll", "libnvToolsExt.dylib");

    private static final MemorySegment NVTX_RANGE_PUSH_A;
    private static final MemorySegment NVTX_RANGE_POP;
    private static final MemorySegment NVTX_NAME_CU_STREAM_A;

    static {
        if (LIBNVTX == null) {
            NVTX_RANGE_PUSH_A = null;
            NVTX_RANGE_POP = null;
            NVTX_NAME_CU_STREAM_A = null;
        } else {
            NVTX_RANGE_PUSH_A = findSymbol(LIBNVTX, "nvtxRangePushA");
            NVTX_RANGE_POP = findSymbol(LIBNVTX, "nvtxRangePop");
            NVTX_NAME_CU_STREAM_A = findSymbol(LIBNVTX, "nvtxNameCuStreamA");
        }
    }

    private NVTXAPI() {
    }

    /**
     * The handles of the functions above, which take the address as their first argument. Initialised
     * when a native image is built, so nothing here may depend on the machine it runs on; see
     * {@link DowncallHandles}.
     */
    private static final class Handles {
        static final MethodHandle NVTX_RANGE_PUSH_A = DowncallHandles.ofInt(C_POINTER);
        static final MethodHandle NVTX_RANGE_POP = DowncallHandles.ofInt();
        static final MethodHandle NVTX_NAME_CU_STREAM_A = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_POINTER));

        private Handles() {
        }
    }

    /** Whether NVTX is present; when false all the calls below do nothing. */
    public static boolean isAvailable() {
        return NVTX_RANGE_PUSH_A != null;
    }

    /**
     * Range labels interned as native strings. A range is pushed around every kernel launch and
     * every transfer, so allocating and encoding the label afresh each time would add host cost to
     * the issue path even with no profiler attached. The labels repeat -- kernel names, and
     * transfer labels rounded to a unit -- so they are encoded once and reused. The cache is
     * capped: a workload that somehow produces unbounded distinct labels falls back to allocating
     * per call rather than growing without limit.
     */
    private static final int LABEL_CACHE_LIMIT = 1024;

    private static final Map<String, MemorySegment> LABELS = new ConcurrentHashMap<>();

    public static void rangePush(String name) {
        if (NVTX_RANGE_PUSH_A == null || name == null) {
            return;
        }
        var label = LABELS.get(name);
        if (label != null) {
            push(label);
            return;
        }
        if (LABELS.size() < LABEL_CACHE_LIMIT) {
            label = LABELS.computeIfAbsent(name, key -> FFMSupport.allocateCString(FFMSupport.GLOBAL, key));
            push(label);
            return;
        }
        try (var arena = Arena.ofConfined()) {
            push(FFMSupport.allocateCString(arena, name));
        }
    }

    private static void push(MemorySegment label) {
        try {
            int ignored = (int) Handles.NVTX_RANGE_PUSH_A.invokeExact(NVTX_RANGE_PUSH_A, label);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    public static void rangePop() {
        if (NVTX_RANGE_POP == null) {
            return;
        }
        try {
            int ignored = (int) Handles.NVTX_RANGE_POP.invokeExact(NVTX_RANGE_POP);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    public static void nameStream(long stream, String name) {
        if (NVTX_NAME_CU_STREAM_A == null || name == null || stream == 0) {
            return;
        }
        try (var arena = Arena.ofConfined()) {
            var text = FFMSupport.allocateCString(arena, name);
            Handles.NVTX_NAME_CU_STREAM_A.invokeExact(NVTX_NAME_CU_STREAM_A, stream, text);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
