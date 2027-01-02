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
package uk.ac.manchester.tornado.api.options;

import static uk.ac.manchester.tornado.api.internal.options.Deadlines.NEXT_RELEASE;

/**
 * Options of the TornadoVM compiler (TC). The compiler modules do not read them: the drivers read them here and
 * pass them to TC.
 */
public final class TcFlags {

    private static final OptionCategory CATEGORY = OptionCategory.COMPILER;

    public static final Option<Boolean> ENABLE_FMA = Option.bool("tornado.enable.fma") //
            .defaultValue(true) //
            .description("Fuse multiplies and adds into `fma`. `false` keeps the two roundings of the host, also in NVRTC (`--fmad=false`). For one "
                    + "execution plan only, use `TornadoExecutionPlan.withStrictFloatingPoint()`.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> MATH_OPTIMIZATIONS = Option.bool("tornado.enable.math.optimizations") //
            .defaultValue(true) //
            .description("Rewrite math calls into faster equivalents, such as `1/sqrt(x)` into `rsqrt(x)`.") //
            .category(CATEGORY).deprecatedKey("tornado.enable.mathOptimizations", NEXT_RELEASE).build();

    public static final Option<Boolean> PARTIAL_UNROLL = Option.bool("tornado.experimental.partial.unroll") //
            .defaultValue(false) //
            .description("Experimental: partially unroll loops.") //
            .category(CATEGORY).dynamic().build();

    public static final Option<String> DUMP = Option.nameList("tornado.tc.dump") //
            .defaultValue("none") //
            .description("Compiler stages whose IR is written to `tornado.tc.dump.dir`: `none`, `all` or a comma-separated list.") //
            .category(CATEGORY).build();

    public static final Option<String> DUMP_DIR = Option.string("tornado.tc.dump.dir") //
            .defaultValue("tc-dumps") //
            .description("Directory of the compiler IR dumps and reports.") //
            .category(CATEGORY).deprecatedKey("tornado.tc.dumpDir", NEXT_RELEASE).build();

    public static final Option<String> VERIFY = Option.choice("tornado.tc.verify", "end", "each") //
            .defaultValue("end") //
            .description("When the compiler verifies its IR: `end` of the pipeline or after `each` stage.") //
            .category(CATEGORY).build();

    public static final Option<String> DIVERGENCE = Option.choice("tornado.tc.divergence", "warn", "error", "off") //
            .defaultValue("warn") //
            .description("A barrier or warp operation that only some threads reach (TC-W4020): `warn` prints it, `error` refuses the kernel, `off` ignores it.") //
            .category(CATEGORY).build();

    public static final Option<String> ONLY = Option.string("tornado.tc.only") //
            .defaultValue("") //
            .description("Dump and report only the functions whose name contains this text; empty selects every function.") //
            .category(CATEGORY).build();

    public static final Option<String> REPORT = Option.choice("tornado.tc.report", "none", "html") //
            .defaultValue("none") //
            .description("`html` writes an HTML report of every compilation to `tornado.tc.dump.dir`; `none` writes none.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> VERBOSE = Option.bool("tornado.tc.verbose") //
            .defaultValue(false) //
            .description("Print one line per compiled kernel.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> STATS = Option.bool("tornado.tc.stats") //
            .defaultValue(false) //
            .description("Print a summary of the compilations at exit.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> COMPILE_TIMES = Option.bool("tornado.tc.compile.times") //
            .defaultValue(false) //
            .description("With the profiler on, print the compiler's and the driver's compilation time of every task.") //
            .category(CATEGORY).deprecatedKey("tornado.tc.compileTimes", NEXT_RELEASE).build();

    public static final Option<Boolean> MEMOIZE = Option.bool("tornado.tc.memoize") //
            .defaultValue(true) //
            .description("Reuse a compilation for a task with the same method and facts as an earlier one.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> MEMOIZE_VERIFY = Option.bool("tornado.tc.memoize.verify") //
            .defaultValue(false) //
            .description("Compile a kernel again whenever an earlier compilation would be reused, and fail if the two differ.") //
            .category(CATEGORY).internal().build();

    public static final Option<Integer> VARYING_SCALARS = Option.integer("tornado.tc.varying.scalars") //
            .defaultValue(3) //
            .description("A scalar argument that took this many different values across the tasks of one kernel is compiled as a "
                    + "runtime value from then on; 0 specialises every value.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.tc.varyingScalars", NEXT_RELEASE).build();

    public static final Option<Boolean> DYNAMIC_SHAPES = Option.bool("tornado.tc.dynamic.shapes") //
            .defaultValue(false) //
            .description("Compile every task as with `withDynamicShapes()`: a kernel that never reads an array length is shared by tasks "
                    + "over arrays of any size.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.tc.dynamicShapes", NEXT_RELEASE).build();

    public static final Option<Boolean> NATIVE_HALF = Option.bool("tornado.tc.native.half") //
            .defaultValue(true) //
            .description("Compute half-precision arithmetic in half; `false` computes it through float.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.tc.nativeHalf", NEXT_RELEASE).build();

    public static final Option<Boolean> SIGNED_OVERFLOW_UNDEFINED = Option.bool("tornado.tc.signed.overflow.undefined") //
            .defaultValue(false) //
            .description("Emit int and long arithmetic as plain C, where signed overflow is undefined: faster where the driver "
                    + "compiler exploits it, wrong where Java code relies on wrapping.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.tc.signedOverflowUndefined", NEXT_RELEASE).build();

    public static final Option<Boolean> JAVA_MATH = Option.bool("tornado.tc.java.math") //
            .defaultValue(false) //
            .description("Java-exact math: `Math.sin`, `exp`, `pow` and the other functions `StrictMath` specifies are compiled from the "
                    + "JDK's FdLibm code instead of the device library, so their results are bit-identical to `StrictMath`'s. Implies "
                    + "strict floating point (no fused multiply-adds).") //
            .category(CATEGORY).deprecatedKey("tornado.tc.javaMath", NEXT_RELEASE).build();

    public static final Option<Boolean> BOUNDS_CHECK = Option.bool("tornado.tc.bounds.check") //
            .defaultValue(false) //
            .description("Java's array bounds checks in kernels: an index outside an array makes the task throw "
                    + "`ArrayIndexOutOfBoundsException` with Java's message after the launch, instead of reading or writing out of bounds. "
                    + "Indices proven in range (loop bounds, explicit guards) are not checked; only arrays passed to the kernel are. "
                    + "Under CUDA graphs an out-of-bounds access is skipped but not reported.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> FRAGMENT_PORTABLE = Option.bool("tornado.fragment.portable") //
            .defaultValue(false) //
            .description("Lower matrix fragments portably on every device, even where it has matrix units, to compare the two.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> TILE_UNROLL_K_LOOP = Option.bool("tornado.cuda.tile.unroll.k.loop") //
            .defaultValue(false) //
            .description("Unroll the loops of CUDA Tile kernels that load or multiply tiles, which are kept rolled by default. Straight-line "
                    + "k-loops can be faster for 128x128x64 tiles on compute capability 8.x.") //
            .category(CATEGORY).dynamic().deprecatedKey("tornado.cuda.tile.unrollKLoop", NEXT_RELEASE).build();

    public static final Option<String> TILE_RANGE_LOOPS = Option.choice("tornado.cuda.tile.range.loops", "auto", "always", "never") //
            .defaultValue("auto") //
            .description("Emit counted CUDA Tile loops as `ct::irange` loops: `auto` when they multiply 16-bit or narrower tiles, `always` or "
                    + "`never`.") //
            .category(CATEGORY).internal().dynamic().deprecatedKey("tornado.cuda.tile.rangeLoops", NEXT_RELEASE).build();

    public static final Option<String> TILE_HINTS = Option.string("tornado.cuda.tile.hints") //
            .defaultValue("") //
            .description("CUDA Tile compiler hints for every tile kernel, as `key=value` pairs separated by commas (for example "
                    + "`occupancy=2,num_worker_warps_per_cta=4`), for the keys a kernel does not set with `TileContext.hintWorkerWarps` or "
                    + "`hintOccupancy`. Emitted as one `[[using cutile : hint(0, ...)]]` attribute; the tile compiler does not validate the keys.") //
            .category(CATEGORY).internal().dynamic().build();

    private TcFlags() {
    }
}
