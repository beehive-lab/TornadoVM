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
package uk.ac.manchester.tornado.tc.runtime;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import uk.ac.manchester.tornado.tc.frontend.Frontend;

/**
 * Options of a TC compilation. The compiler reads no system properties: the drivers build these options from the
 * {@code tornado.tc.*} flags of {@code uk.ac.manchester.tornado.api.options.TcFlags}, where each is documented.
 *
 * @param dump
 *     stage names whose IR is written to {@code dumpDir}; {@code all} for every stage
 * @param dumpDir
 *     directory for dumps and reports
 * @param verifyEach
 *     run the verifier after every pass and stage, which names the pass that broke the IR and costs about 15% of
 *     the compile time, instead of once before structuring; {@link #DEFAULTS}, used by TC's own tests and tools,
 *     verifies after each
 * @param only
 *     compile-and-dump only functions whose name contains this text
 * @param htmlReport
 *     write a self-contained HTML report per compilation
 * @param mathOptimizations
 *     rewrite math calls into faster equivalents (rsqrt); off under strict floating point and Java-exact math,
 *     whose results must be the host's
 * @param task
 *     the runtime's task id, printed by reports
 * @param fuseMultiplyAdd
 *     fused multiply-adds; a plan with {@code withStrictFloatingPoint()} turns them off for its tasks
 * @param nativeHalf
 *     half-precision arithmetic in half rather than through float
 * @param signedOverflowUndefined
 *     print int and long arithmetic as plain C, where signed overflow is undefined, instead of wrapping as Java does
 * @param deviceFunction
 *     compile a scalar method as a CUDA {@code __device__} function in the shape {@code cudf::transform} calls,
 *     {@code void f(R *out, A0 in0, ...)}, rather than as a kernel (no flag; {@link #withDeviceFunction},
 *     {@code tc emit --device-fn}). A device function stands in for a CPU UDF, so it is strict floating point
 *     unless asked otherwise: {@link #withDeviceFunction} turns fused multiply-adds off, and
 *     {@link #withFusedMultiplyAdd} after it turns them back on.
 * @param deviceFunctionModes
 *     null-aware and error-reporting modes of a device function
 * @param javaMath
 *     Java-exact math ({@code tornado.tc.java.math}): the functions {@code StrictMath} specifies are compiled from
 *     the JDK's own FdLibm code instead of the device library, so their results are bit-identical to
 *     {@code StrictMath}'s. Implies strict floating point. See {@link #withJavaMath}.
 */
public record TcOptions(Set<String> dump, Path dumpDir, boolean verifyEach, Optional<String> only, boolean htmlReport, boolean mathOptimizations, String task,
        boolean fuseMultiplyAdd, boolean nativeHalf, boolean signedOverflowUndefined, boolean deviceFunction, Frontend.DeviceFunctionModes deviceFunctionModes,
        boolean javaMath) {

    /** A kernel, not a device function, and no Java-exact math. */
    public TcOptions(Set<String> dump, Path dumpDir, boolean verifyEach, Optional<String> only, boolean htmlReport, boolean mathOptimizations, String task,
            boolean fuseMultiplyAdd, boolean nativeHalf, boolean signedOverflowUndefined) {
        this(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, fuseMultiplyAdd, nativeHalf, signedOverflowUndefined, false,
                Frontend.DeviceFunctionModes.NONE, false);
    }

    /** Native half arithmetic, int and long arithmetic that wraps as in Java, and a kernel. */
    public TcOptions(Set<String> dump, Path dumpDir, boolean verifyEach, Optional<String> only, boolean htmlReport, boolean mathOptimizations, String task,
            boolean fuseMultiplyAdd) {
        this(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, fuseMultiplyAdd, true, false);
    }

    /** Fused multiply-adds on. */
    public TcOptions(Set<String> dump, Path dumpDir, boolean verifyEach, Optional<String> only, boolean htmlReport, boolean mathOptimizations, String task) {
        this(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, true);
    }

    /** Math optimisations (rsqrt) on, as on the Graal path by default; no task id. */
    public TcOptions(Set<String> dump, Path dumpDir, boolean verifyEach, Optional<String> only, boolean htmlReport) {
        this(dump, dumpDir, verifyEach, only, htmlReport, true, "?");
    }

    public static final TcOptions DEFAULTS = new TcOptions(Set.of(), Path.of("tc-dumps"), true, Optional.empty(), false);

    /**
     * @param stages
     *     {@code none} (or blank), {@code all}, or a comma-separated list of stage names
     * @return the stages to dump
     */
    public static Set<String> dumpStages(String stages) {
        return switch (stages) {
            case "none", "" -> Set.of();
            case "all" -> Set.of("all");
            default -> Set.of(stages.split(","));
        };
    }

    public boolean dumps(String stage) {
        return dump.contains("all") || dump.contains(stage);
    }

    public boolean selects(String functionName) {
        return only.map(functionName::contains).orElse(true);
    }

    public TcOptions withReport(boolean html, Path dir) {
        return new TcOptions(dump, dir, verifyEach, only, html, mathOptimizations, task, fuseMultiplyAdd, nativeHalf, signedOverflowUndefined, deviceFunction, deviceFunctionModes, javaMath);
    }

    /** The task being compiled, as the runtime names it (device-launch reports print it, as on the Graal path). */
    public TcOptions withTask(String id) {
        return new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, id, fuseMultiplyAdd, nativeHalf, signedOverflowUndefined, deviceFunction, deviceFunctionModes, javaMath);
    }

    /**
     * A plan with strict floating point: the multiply and the add round separately, as on the host, and
     * {@code 1 / sqrt(x)} stays a square root and a division (the rsqrt rewrite of the math optimisations
     * is a few ulps off the host's result).
     */
    public TcOptions withStrictFloatingPoint(boolean strict) {
        return strict ? new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, false, task, false, nativeHalf, signedOverflowUndefined, deviceFunction,
                deviceFunctionModes, javaMath) : this;
    }

    /**
     * Compile as a device function ({@code __device__ void f(R *out, A0 in0, ...)}) instead of a kernel.
     * Turning it on also makes the compilation strict floating point: a device function replaces a CPU
     * UDF, and a product contracted into an fma would differ from the CPU's result in the last bits.
     * Call {@link #withFusedMultiplyAdd} afterwards to allow contraction anyway.
     */
    public TcOptions withDeviceFunction(boolean on) {
        return new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, on ? false : fuseMultiplyAdd, nativeHalf, signedOverflowUndefined, on,
                deviceFunctionModes, javaMath);
    }

    /**
     * Java-exact math: the functions {@code StrictMath} specifies ({@code sin}, {@code cos}, {@code tan},
     * {@code asin}, {@code acos}, {@code atan}, {@code atan2}, {@code exp}, {@code log}, {@code log10},
     * {@code pow}, {@code cbrt}, {@code sinh}, {@code cosh}, {@code tanh}), called through {@code Math}
     * or {@code StrictMath}, are compiled from the JDK's FdLibm code rather than mapped to the device
     * library, so each result is bit-identical to {@code StrictMath}'s. The FdLibm code is exact only
     * when every multiply and add rounds separately, so this also turns fused multiply-adds off, as
     * {@link #withStrictFloatingPoint} does, and the math optimisations off. {@code sqrt} stays the
     * device's, which is correctly rounded as Java's is.
     */
    public TcOptions withJavaMath(boolean on) {
        return on ? new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, false, task, false, nativeHalf, signedOverflowUndefined, deviceFunction, deviceFunctionModes, true) : this;
    }

    /** Fused multiply-adds on or off, whatever was chosen before (the opposite of {@link #withStrictFloatingPoint}). */
    public TcOptions withFusedMultiplyAdd(boolean on) {
        return new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, on, nativeHalf, signedOverflowUndefined, deviceFunction, deviceFunctionModes, javaMath);
    }

    /**
     * A null-aware device function ({@code tc emit --null-aware}), for {@code cudf::transform} with
     * {@code null_aware::YES}: each input arrives as a {@code cuda::std::optional}, boxed parameters and
     * results ({@code Integer}, {@code Long}, {@code Double}, ...) are SQL values that may be null, and the
     * output is a {@code cuda::std::optional} too. A primitive parameter that is null makes the result
     * null without running the method (Spark's rule for a primitive UDF argument).
     */
    public TcOptions withNullAwareDeviceFunction(boolean on) {
        return new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, fuseMultiplyAdd, nativeHalf, signedOverflowUndefined, deviceFunction,
                new Frontend.DeviceFunctionModes(on, deviceFunctionModes.errors()), javaMath);
    }

    /**
     * A device function that reports {@code ArithmeticException}s ({@code tc emit --errors}): overflow in
     * {@code Math.*Exact} and integer division by zero end the row with cudf's error code, and
     * {@code cudf::transform} throws {@code cudf::evaluation_error} for the call (Spark ANSI mode's
     * failure), instead of the compilation being refused.
     */
    public TcOptions withDeviceFunctionErrors(boolean on) {
        return new TcOptions(dump, dumpDir, verifyEach, only, htmlReport, mathOptimizations, task, fuseMultiplyAdd, nativeHalf, signedOverflowUndefined, deviceFunction,
                new Frontend.DeviceFunctionModes(deviceFunctionModes.nullAware(), on), javaMath);
    }
}
