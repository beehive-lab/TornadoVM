/*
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
package uk.ac.manchester.tornado.tc.ir;

import java.util.Map;
import java.util.Optional;

/**
 * Every diagnostic code TC reports, with what it means for the program and how to fix it. The
 * runtime turns the category into a TornadoVM exception (see the TC hook); hints are shown with the
 * error message. A test checks that every code in the sources is listed here.
 */
public final class ErrorCodes {

    /** What a diagnostic says about the kernel. */
    public enum Category {
        /** The kernel cannot run on a GPU as written (any compiler rejects it); the user must change it. */
        INVALID_KERNEL,
        /** A construct the GPU can run that TC does not compile yet: the task runs on the host instead. */
        UNSUPPORTED,
        /** A TC error that a pattern of the kernel provokes but that is not the user's fault to fix: TC gives up on the kernel. */
        BAILOUT,
        /** A bug in TC (an invariant broken); please report it with the kernel. */
        INTERNAL
    }

    public record Entry(Category category, String hint) {
    }

    private static final Map<String, Entry> CODES = Map.ofEntries(
            // Frontend: Java bytecode the kernel model cannot express.
            Map.entry("TC-E1001", new Entry(Category.INVALID_KERNEL, "kernels cannot catch exceptions; check inputs on the host before the launch")),
            Map.entry("TC-E1002", new Entry(Category.INVALID_KERNEL, "kernels cannot use null, strings, arrays of references, or objects other than those they "
                    + "allocate and keep (TC-E1011) or value objects (TC-E1020); pass data in arrays or TornadoVM types")),
            Map.entry("TC-E1003", new Entry(Category.UNSUPPORTED, "this call or field is not compiled by TC yet")),
            Map.entry("TC-E1004", new Entry(Category.INVALID_KERNEL, "the size of a kernel-local array must be a constant or a task argument")),
            Map.entry("TC-E1006", new Entry(Category.INTERNAL, "the frontend lost track of a local variable")),
            Map.entry("TC-E1007", new Entry(Category.INVALID_KERNEL, "the class of a called method is not on the class path of the task")),
            Map.entry("TC-E1008", new Entry(Category.INTERNAL, "a class file could not be read")),
            Map.entry("TC-E1009", new Entry(Category.INVALID_KERNEL, "kernels cannot recurse; rewrite the recursion as a loop")),
            Map.entry("TC-E1011", new Entry(Category.UNSUPPORTED,
                    "an object allocated in a kernel must stay in the kernel (escape analysis); otherwise create it on the host and pass it as a task argument")),
            Map.entry("TC-E1013", new Entry(Category.INVALID_KERNEL, "Debug.printf and KernelContext.launch read their operands at compile time: a constant format, "
                    + "a DeviceKernel from a static final field, a constant launch mode and the arguments written in the call")),
            Map.entry("TC-E1014", new Entry(Category.INVALID_KERNEL, "shared memory belongs to the launching work-group; pass a global array to the child kernel")),
            Map.entry("TC-E1015", new Entry(Category.INVALID_KERNEL, "loadLocalFloat4 reads a local array: allocate the tile with KernelContext.allocateFloatLocalArray")),
            Map.entry("TC-E1016", new Entry(Category.INVALID_KERNEL, "pass the MMAShape the MMA method computes (MMAShape.M16N8K8 for mmaTF32)")),
            Map.entry("TC-E1017", new Entry(Category.INVALID_KERNEL, "give mmaLoadBPairSwizzled a tileN that is a power of two of at least 64 (rows of at least 128 bytes)")),
            Map.entry("TC-E1018", new Entry(Category.UNSUPPORTED, "a vector is changed through a variable that refers to one of several vectors (w = c ? a : b; w.setX(..)), and another "
                    + "one is read afterwards; give the variable its own copy (w.set(a)) or change a and b directly")),
            Map.entry("TC-E1012", new Entry(Category.UNSUPPORTED, "a helper method that changes a vector argument (setX, set) is not compiled by TC yet; return the changed vector")),
            Map.entry("TC-E1010", new Entry(Category.INVALID_KERNEL, "vector lanes and tensor-core accumulator elements are registers: index them with a constant")),
            Map.entry("TC-E1020", new Entry(Category.UNSUPPORTED, "an object the kernel creates (a value object, or an object escape analysis keeps in the kernel) lives in the kernel: "
                    + "use its fields and methods (and == for value objects); keep it out of arrays, Object-typed code and host-visible results")),
            // IR text and verifier: broken invariants inside TC.
            Map.entry("TC-E2001", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2002", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2003", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2004", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2005", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2006", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2007", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2101", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2102", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2103", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2104", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2105", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2106", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2107", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2108", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2109", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2110", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2111", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2112", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2113", new Entry(Category.INVALID_KERNEL, "shared (local) memory can only be allocated in the kernel itself, not in a called method")),
            Map.entry("TC-E2114", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2116", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2117", new Entry(Category.INTERNAL, "")), Map.entry("TC-E2118", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2119", new Entry(Category.INVALID_KERNEL, "a kernel-local array needs at least one element")), Map.entry("TC-E2120", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E2121", new Entry(Category.INTERNAL, "")),
            // Structuring and TornadoVM lowering.
            Map.entry("TC-E2115", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E3001", new Entry(Category.BAILOUT, "the loops of this kernel jump into each other (irreducible control flow); restructure the loops")),
            Map.entry("TC-E3002", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E3101", new Entry(Category.UNSUPPORTED, "this object argument cannot be described to TC (its class is not the declared one, or it overrides methods)")),
            Map.entry("TC-E3102", new Entry(Category.UNSUPPORTED, "this field of an object argument cannot be accessed on the device yet")),
            Map.entry("TC-E3103", new Entry(Category.BAILOUT, "the bounds of @Parallel loops must be known when the task is compiled: constants, task arguments or array sizes")),
            Map.entry("TC-E3104", new Entry(Category.UNSUPPORTED, "getSize() in a device function on an array whose length it is not given: pass the length as a parameter instead")),
            Map.entry("TC-E3201", new Entry(Category.BAILOUT, "a @Parallel loop must count i = start; i < end; i += step with a step that does not change in the loop")),
            Map.entry("TC-E3202", new Entry(Category.BAILOUT, "at most three @Parallel loops can be nested (x, y, z)")),
            Map.entry("TC-E3204", new Entry(Category.BAILOUT, "a @Reduce reduction must be out[k] = out[k] op value (op: + * min max), one per @Parallel loop, on every iteration")),
            Map.entry("TC-E3205", new Entry(Category.INVALID_KERNEL, "an AtomicInteger must be created in the kernel with a constant initial value, or passed as an argument")),
            Map.entry("TC-E3207", new Entry(Category.UNSUPPORTED, "atomic counters in a kernel launched from the device (KernelContext.launch) are not compiled by TC yet")),
            Map.entry("TC-E3208", new Entry(Category.UNSUPPORTED, "give the overloads launched from the device different names: each becomes one entry point named after its method")),
            Map.entry("TC-E3209", new Entry(Category.UNSUPPORTED, "the launch domain is wider than the runtime's int domains; split the work into several launches")),
            Map.entry("TC-E3301", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E3401", new Entry(Category.INVALID_KERNEL, "a tile shape, axis or element type must be a compile-time constant (a literal or a static final); shapes must be powers of two")),
            Map.entry("TC-E3402", new Entry(Category.INVALID_KERNEL, "the tile operands do not fit together (rank, broadcast or element type); see the TileContext documentation")),
            Map.entry("TC-E3403", new Entry(Category.UNSUPPORTED, "this TileContext operation is not compiled by TC yet")),
            // Device-function output (a per-row UDF for cudf::transform rather than a kernel).
            Map.entry("TC-E3501", new Entry(Category.INVALID_KERNEL, "a device function takes primitive parameters and returns a primitive (boolean, byte, char, short, int, long, float, double)")),
            Map.entry("TC-E3502", new Entry(Category.INVALID_KERNEL, "a device function computes one row from its arguments: no thread indices, KernelContext, @Parallel loops, barriers, "
                    + "atomics, shared or local memory, device launches, tiles or printf")),
            Map.entry("TC-E3503", new Entry(Category.UNSUPPORTED, "this helper or type cannot be emitted inside a single device function yet")),
            Map.entry("TC-E3504", new Entry(Category.UNSUPPORTED, "device-function output is emitted as CUDA C++ only: use --target cuda")),
            Map.entry("TC-E3505", new Entry(Category.UNSUPPORTED, "a null-aware device function uses boxed values (Integer, Long, Double, ...) only through valueOf, the xxxValue() "
                    + "getters, comparisons with null and null itself; a null whose type cannot be told needs the class compiled with -g")),
            Map.entry("TC-E3506", new Entry(Category.UNSUPPORTED, "only ArithmeticException (Math.*Exact overflow, integer division by zero) becomes a device function's error code, "
                    + "and only with --errors (TcOptions.withDeviceFunctionErrors)")),
            Map.entry("TC-E4010", new Entry(Category.UNSUPPORTED, "CUDA Tile needs compute capability 8.0 or higher (Ampere and newer); rewrite the task with KernelContext for the SIMT path")),
            Map.entry("TC-E4011", new Entry(Category.UNSUPPORTED, "fp8 tiles need compute capability 9.0 (Hopper) or newer; use F16 or BF16 operands on this device")),
            Map.entry("TC-E4012", new Entry(Category.UNSUPPORTED, "the device has no double precision: use float")),
            Map.entry("TC-E4013", new Entry(Category.UNSUPPORTED, "the device has no half precision: use float")),
            Map.entry("TC-E4015", new Entry(Category.UNSUPPORTED, "warp operations need 32-lane warps on this backend")),
            Map.entry("TC-E4016", new Entry(Category.UNSUPPORTED, "launch the child kernel from the host (a TaskGraph) on this device")),
            Map.entry("TC-E4017", new Entry(Category.UNSUPPORTED, "tensor cores (mma.sync) and cp.async need an Ampere (sm_80) or newer GPU; use the scalar path on this device")),
            Map.entry("TC-E4018", new Entry(Category.UNSUPPORTED, "FP8 MMA needs an Ada (sm_89) or newer GPU and CUDA 12.4+; use F16 or BF16 MMA on this device")),
            Map.entry("TC-E4019", new Entry(Category.UNSUPPORTED, "synchronise the threads with KernelContext.localBarrier() instead of waiting on a local-memory flag")),
            Map.entry("TC-E4020", new Entry(Category.INVALID_KERNEL, "every thread of a work-group must reach a barrier, and every lane of a warp a warp operation: "
                    + "move it out of the thread-dependent branch (-Dtornado.tc.divergence=warn reports it without refusing the kernel)")),
            // Warnings: the kernel compiles; the runtime prints them.
            Map.entry("TC-W4020", new Entry(Category.INVALID_KERNEL, "every thread of a work-group must reach a barrier, and every lane of a warp a warp operation: "
                    + "move it out of the thread-dependent branch, or ignore this if the condition is the same for all of them")),
            // Code generation.
            Map.entry("TC-E4001", new Entry(Category.UNSUPPORTED, "this type or operation has no CUDA spelling in TC yet")),
            Map.entry("TC-E4002", new Entry(Category.UNSUPPORTED, "this intrinsic has no CUDA spelling in TC yet")),
            // Internal.
            Map.entry("TC-E9001", new Entry(Category.INTERNAL, "a pass produced invalid IR")),
            Map.entry("TC-E9002", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E9003", new Entry(Category.INTERNAL, "")),
            Map.entry("TC-E9004", new Entry(Category.INTERNAL, "a pass changed what the kernel computes (found by interpreting it before and after)")));

    private ErrorCodes() {
    }

    public static Optional<Entry> lookup(String code) {
        return Optional.ofNullable(CODES.get(code));
    }

    /** The category of {@code code}; an unknown code is treated as an internal error. */
    public static Category category(String code) {
        return lookup(code).map(Entry::category).orElse(Category.INTERNAL);
    }

    public static String hint(String code) {
        return lookup(code).map(Entry::hint).orElse("");
    }

    public static java.util.Set<String> codes() {
        return CODES.keySet();
    }
}
