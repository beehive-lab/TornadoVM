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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

public class TcCompilerTest {

    private static final String KERNEL = """
            kernel @K.scale(%a: array<f32>, %f: f32) -> void {
            ^entry:
              %i = tornado.thread_id.global<dim = 0>() : i32
              %x = array.load %a[%i] : f32
              %y = fmul %x, %f : f32
              array.store %a[%i], %y
              ret
            }
            """;

    @Test
    public void compilesThroughEveryStage() {
        var c = TcCompiler.compile(IrParser.parseFunction(KERNEL), TargetCaps.CUDA_SM89, TcOptions.DEFAULTS);
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertEquals("K_scale", c.entryName());
        assertEquals("input,verify.pre-abi,parallel,optimize,legality,abi,optimize.post-abi,structure,emit", String.join(",", c.stages().stream().map(TcCompiler.Stage::name).toList()));
        assertTrue(c.source().contains("extern \"C\" __global__ void K_scale("), c.source());
    }

    private static final String RECIPROCAL_SQRT = """
            kernel @K.inv(%a: array<f32>) -> void {
            ^entry:
              %i = tornado.thread_id.global<dim = 0>() : i32
              %x = array.load %a[%i] : f32
              %one = const 1.0 : f32
              %s = math.sqrt(%x) : f32
              %r = fdiv %one, %s : f32
              array.store %a[%i], %r
              ret
            }
            """;

    /**
     * 1 / sqrt(x) becomes rsqrt(x) under the math optimisations, but not in a strict or Java-exact
     * compilation: rsqrt is a few ulps off the IEEE result the host computes.
     */
    @Test
    public void strictFloatingPointKeepsTheReciprocalSquareRootExact() {
        var relaxed = TcCompiler.compile(IrParser.parseFunction(RECIPROCAL_SQRT), TargetCaps.CUDA_SM89, TcOptions.DEFAULTS);
        assertTrue(relaxed.succeeded(), relaxed.diagnostics().toString());
        assertTrue(relaxed.source().contains("rsqrt"), relaxed.source());
        for (var options : java.util.List.of(TcOptions.DEFAULTS.withStrictFloatingPoint(true), TcOptions.DEFAULTS.withJavaMath(true))) {
            var c = TcCompiler.compile(IrParser.parseFunction(RECIPROCAL_SQRT), TargetCaps.CUDA_SM89, options);
            assertTrue(c.succeeded(), c.diagnostics().toString());
            assertFalse(c.source().contains("rsqrt"), c.source());
            assertTrue(c.source().contains("sqrt"), c.source());
        }
    }

    /** verify=end still verifies, once, before structuring. */
    @Test
    public void verifyAtTheEndRunsOnce() {
        var options = new TcOptions(java.util.Set.of(), java.nio.file.Path.of("tc-dumps"), false, java.util.Optional.empty(), false);
        var c = TcCompiler.compile(IrParser.parseFunction(KERNEL), TargetCaps.CUDA_SM89, options);
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertEquals("input,verify.pre-abi,parallel,optimize,legality,abi,optimize.post-abi,verify.end,structure,emit", String.join(",", c.stages().stream().map(TcCompiler.Stage::name).toList()));
    }

    /**
     * A kernel that calls StrictMath directly compiles with strict floating point under any plan: the
     * FdLibm body is exact only when each multiply and add rounds separately (CUDA: __dmul_rn, no fma).
     * Measured before on an RTX 4090 under the default plan: StrictMath.sin differed from the JVM's on
     * 355 of 65536 inputs (CUDA) and 12927 (OpenCL).
     */
    @Test
    public void strictMathCompilesWithStrictFloatingPoint() {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.RegressionKernels", "strictMathSin", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertTrue(c.source().contains("__dmul_rn("), c.source());
        assertFalse(c.source().contains("fma("), c.source());
    }

    /** From Java, inlining and local collections are pipeline steps (dumped, timed and verified like the rest). */
    @Test
    public void javaKernelsInlineAsAPipelineStep() {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.Scalars", "helpers", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        var names = c.stages().stream().map(TcCompiler.Stage::name).toList();
        assertTrue(names.indexOf("inline") > names.indexOf("verify.pre-abi") && names.indexOf("local-collections") > names.indexOf("inline"), names.toString());
    }

    /** Legality refuses what the device's capabilities rule out, before any code is generated. */
    @Test
    public void legalityChecksTheTargetCapabilities() {
        var noDoubles = new TargetCaps(TargetCaps.Dialect.CUDA, 89, false, true, 1024, 48 * 1024, 32, true, 0);
        var doubles = TcCompiler.compile(IrParser.parseFunction(KERNEL.replace("f32", "f64")), noDoubles, TcOptions.DEFAULTS);
        assertFalse(doubles.succeeded());
        assertEquals("TC-E4012", doubles.diagnostics().get(0).code());
        assertTrue(TcCompiler.compile(IrParser.parseFunction(KERNEL), noDoubles, TcOptions.DEFAULTS).succeeded());

        // Local memory over the reported size is left to the driver, which knows the real limit and
        // refuses with its reason (LocalMemoryFail on Metal).
        var smallShared = new TargetCaps(TargetCaps.Dialect.CUDA, 89, true, true, 1024, 512, 32, true, 0);
        var withShared = IrParser.parseFunction(KERNEL.replace("^entry:\n", "^entry:\n  %buf = alloca.shared f32[256] : ptr<shared>\n"));
        assertTrue(uk.ac.manchester.tornado.tc.tornado.Legality.run(withShared, smallShared).isEmpty());
    }

    private static TargetCaps cuda(int cc, int nvrtc) {
        return new TargetCaps(TargetCaps.Dialect.CUDA, cc, true, true, 1024, 48 * 1024, 32, true, nvrtc);
    }

    private static List<String> legality(String intrinsic, TargetCaps target) {
        var f = IrParser.parseFunction("kernel @k() -> void {\n^entry:\n  " + intrinsic + "()\n  ret\n}\n");
        return uk.ac.manchester.tornado.tc.tornado.Legality.run(f, target).stream().map(d -> d.code()).toList();
    }

    /** TC-5: tensor cores and cp.async need sm_80; FP8 MMA sm_89 and an NVRTC that emits PTX ISA 8.4. */
    @Test
    public void legalityChecksTensorCoreSupport() {
        assertEquals(List.of("TC-E4017"), legality("tornado.mma.m16n8k16", cuda(75, 12060)));
        assertEquals(List.of("TC-E4017"), legality("tornado.async_copy.commit", cuda(75, 12060)));
        assertEquals(List.of(), legality("tornado.mma.m16n8k16", cuda(80, 12060)));
        assertEquals(List.of("TC-E4017"), legality("tornado.mma.m16n8k8_tf32", cuda(75, 12060)));
        assertEquals(List.of("TC-E4018"), legality("tornado.mma.m16n8k32_e4m3", cuda(80, 12060)));
        assertEquals(List.of("TC-E4018"), legality("tornado.mma.m16n8k32_e5m2", cuda(86, 12060)));
        assertEquals(List.of("TC-E4018"), legality("tornado.mma.m16n8k32_e4m3", cuda(89, 12003)));
        assertEquals(List.of(), legality("tornado.mma.m16n8k32_e4m3", cuda(89, 12004)));
        assertEquals(List.of(), legality("tornado.mma.m16n8k32_e5m2", cuda(90, 0)));
        assertEquals(List.of(), legality("tornado.mma.m16n8k32_e4m3", TargetCaps.CUDA_SM89));
    }

    private static TargetCaps hip(String arch) {
        return TargetCaps.hip(arch, true, true, 1024, 64 * 1024, arch.startsWith("gfx9") ? 64 : 32);
    }

    /** HIP: MMA (FP8 included) on CDNA MFMA and on gfx11, gfx1200/gfx1201 and gfx1250 WMMA; TC-E4017 on any other GPU. */
    @Test
    public void legalityChecksHipMatrixCores() {
        for (String arch : List.of("gfx908", "gfx90a", "gfx940", "gfx941", "gfx942", "gfx950")) {
            assertEquals(TargetCaps.MatrixCores.MFMA, hip(arch).matrixCores(), arch);
        }
        for (String arch : List.of("gfx1100", "gfx1101", "gfx1102", "gfx1103", "gfx1150", "gfx1151")) {
            assertEquals(TargetCaps.MatrixCores.WMMA_GFX11, hip(arch).matrixCores(), arch);
        }
        for (String arch : List.of("gfx1200", "gfx1201")) {
            assertEquals(TargetCaps.MatrixCores.WMMA_GFX12, hip(arch).matrixCores(), arch);
        }
        assertEquals(TargetCaps.MatrixCores.WMMA_GFX1250, hip("gfx1250").matrixCores());
        for (String arch : List.of("gfx908", "gfx942", "gfx950", "gfx1100", "gfx1151", "gfx1201", "gfx1250")) {
            assertTrue(hip(arch).mma() && hip(arch).fp8Mma(), arch);
            assertEquals(List.of(), legality("tornado.mma.m16n8k16", hip(arch)), arch);
            assertEquals(List.of(), legality("tornado.mma.m16n8k32_e4m3", hip(arch)), arch);
        }
        for (String arch : List.of("gfx900", "gfx906", "gfx943", "gfx951", "gfx1030", "gfx1251", "gfx1210", "")) {
            assertEquals(TargetCaps.MatrixCores.NONE, hip(arch).matrixCores(), arch);
            assertFalse(hip(arch).mma() || hip(arch).fp8Mma(), arch);
            assertEquals(List.of("TC-E4017"), legality("tornado.mma.m16n8k16", hip(arch)), arch);
            assertEquals(List.of("TC-E4017"), legality("tornado.mma.m16n8k32_e5m2", hip(arch)), arch);
        }
        // copies staged for MMA run synchronously on any AMD GPU
        assertEquals(List.of(), legality("tornado.async_copy.commit", hip("gfx906")));
        // TF32 is FP32 arithmetic on HIP: no matrix cores needed
        for (String tf32 : List.of("tornado.mma.m16n8k8_tf32", "tornado.mma.round_local_tf32", "tornado.mma.load_a_tf32.unrounded", "tornado.mma.fragment_b_tf32",
                "tornado.mma.load_a_tf32.swizzled", "tornado.mma.pair_low_tf32", "tornado.mma.pair_high_tf32")) {
            assertEquals(List.of(), legality(tf32, hip("gfx1030")), tf32);
        }
        // the accumulator fill and store a TF32 kernel shares with the other MMA kernels
        for (String accumulator : List.of("tornado.mma.fragment", "tornado.mma.store")) {
            assertEquals(List.of(), legality(accumulator, hip("gfx1030")), accumulator);
        }
        assertEquals(TargetCaps.MatrixCores.NONE, TargetCaps.CUDA_SM89.matrixCores());
    }

    /**
     * A wait on local memory: threads 32-63 of the group spin until thread 0 sets a flag. {@code WAIT}
     * is the waiting loop's body, {@code SET} the write.
     */
    private static final String LOCAL_WAIT = """
            kernel @wait(%out: array<i32>) -> void {
            ^entry:
              %flag = alloca.shared i32[1] : ptr<shared>
              %lid = tornado.thread_id.local<dim = 0>() : i32
              %zero = const 0 : i32
              %one = const 1 : i32
              %notFirst = icmp.ne %lid, %zero : i1
              cond_br %notFirst, ^init, ^clear
            ^clear:
              store %flag, %zero
              br ^init
            ^init:
              tornado.barrier.local()
              %c32 = const 32 : i32
              %low = icmp.slt %lid, %c32 : i1
              cond_br %low, ^writer, ^spin
            ^spin:
            WAIT
            ^again:
              br ^spin
            ^writer:
              cond_br %notFirst, ^done, ^set
            ^set:
            SET
              br ^done
            ^done:
              %gid = tornado.thread_id.global<dim = 0>() : i32
              array.store %out[%gid], %lid
              ret
            }
            """;

    private static final String CAS_WAIT = """
              %seen = tornado.atomic.cas(%flag, %one, %one) : i32
              %set = icmp.eq %seen, %one : i1
              cond_br %set, ^done, ^again""";

    private static List<String> waitLegality(String wait, String set, TargetCaps target) {
        var f = IrParser.parseFunction(LOCAL_WAIT.replace("WAIT", wait).replace("SET", set));
        return uk.ac.manchester.tornado.tc.tornado.Legality.run(f, target).stream().map(d -> d.code()).toList();
    }

    /** TC-E4019: on a 64-lane HIP wavefront, a loop that only waits for another thread to write local memory. */
    @Test
    public void legalityRefusesLocalWaitsOnWave64Hip() {
        var exchange = "  %old = tornado.atomic.exchange(%flag, %one) : i32";
        assertEquals(List.of("TC-E4019"), waitLegality(CAS_WAIT, exchange, hip("gfx950")));
        assertEquals(List.of("TC-E4019"), waitLegality(CAS_WAIT, exchange, hip("gfx90a")));
        // a plain load, and a plain store as the write
        var load = """
                  %seen = load %flag : i32
                  %set = icmp.ne %seen, %zero : i1
                  cond_br %set, ^done, ^again""";
        assertEquals(List.of("TC-E4019"), waitLegality(load, "  store %flag, %one", hip("gfx942")));
        // warps that are wavefronts of their own, or progress independently
        assertEquals(List.of(), waitLegality(CAS_WAIT, exchange, hip("gfx1100")));
        assertEquals(List.of(), waitLegality(CAS_WAIT, exchange, TargetCaps.CUDA_SM89));
        assertEquals(List.of(), waitLegality(CAS_WAIT, exchange, new TargetCaps(TargetCaps.Dialect.OPENCL, 0, true, true, 1024, 64 * 1024, 64, false, 0)));
        // not a wait: the loop synchronises, or updates the flag itself
        var barrier = """
                  tornado.barrier.local()
                  %seen = load %flag : i32
                  %set = icmp.ne %seen, %zero : i1
                  cond_br %set, ^done, ^again""";
        assertEquals(List.of(), waitLegality(barrier, exchange, hip("gfx950")));
        var increment = """
                  %seen = tornado.atomic.cas(%flag, %zero, %one) : i32
                  %set = icmp.eq %seen, %zero : i1
                  cond_br %set, ^done, ^again""";
        assertEquals(List.of(), waitLegality(increment, exchange, hip("gfx950")));
        // a wait on global memory: the writer may be another work-group
        var global = """
                  %g = array.load %out[%zero] : i32
                  %set = icmp.ne %g, %zero : i1
                  cond_br %set, ^done, ^again""";
        assertEquals(List.of(), waitLegality(global, exchange, hip("gfx950")));
        // a write the exits do not accept cannot end the wait; the remaining writer is thread 0
        assertEquals(List.of("TC-E4019"), waitLegality(CAS_WAIT, exchange + "\n  store %flag, %zero", hip("gfx950")));
        // KernelContext kernels: refused where a waiter certainly shares the only writer's wavefront
        assertEquals(List.of("TC-E4019"), localWaitKernel("sameWavefront"));
        assertEquals(List.of("TC-E4019"), localWaitKernel("sameSecondWavefront"));
        assertEquals(List.of(), localWaitKernel("writtenBeforeBarrier"));
        assertEquals(List.of(), localWaitKernel("ownWrite"));
        assertEquals(List.of(), localWaitKernel("writtenBeforeWaiting"));
        assertEquals(List.of(), localWaitKernel("otherWavefront"));
        assertEquals(List.of(), localWaitKernel("writersInTwoWavefronts"));
        assertEquals(List.of(), localWaitKernel("twoDimensional"));
        // documented false positive: launched with rows of 56 threads, a writer in another row releases the
        // waiters, but the check sees no work-group shape and refuses the kernel
        assertEquals(List.of("TC-E4019"), localWaitKernel("rowsOfFiftySix"));
    }

    /**
     * KernelContext.schedulingBarrier(): the HIP fence on HIP, the same fence behind __AMDGCN__ on OpenCL,
     * nothing on CUDA and Metal. On HIP it survives optimisation once, between the next step's load and
     * the current step's add.
     */
    @Test
    public void schedulingBarrierIsEmittedPerDialect() {
        var hipSource = schedulingKernel(hip("gfx1201"));
        int fences = hipSource.split(java.util.regex.Pattern.quote("__builtin_amdgcn_sched_barrier(0)"), -1).length - 1;
        assertEquals(1, fences, hipSource);
        assertTrue(java.util.regex.Pattern.compile("= in\\[[^\\n]*\\n\\s*__builtin_amdgcn_sched_barrier\\(0\\);[^\\n]*\\n\\s*sum = sum \\+").matcher(hipSource).find(), hipSource);
        var opencl = schedulingKernel(TargetCaps.OPENCL_GENERIC);
        assertTrue(opencl.contains("#if defined(__AMDGCN__)") && opencl.contains("__builtin_amdgcn_sched_barrier(0);") && opencl.contains("tc_sched_barrier()"), opencl);
        assertTrue(!schedulingKernel(TargetCaps.CUDA_SM89).contains("sched_barrier"));
        assertTrue(!schedulingKernel(TargetCaps.METAL_APPLE).contains("sched_barrier"));
    }

    private static String schedulingKernel(TargetCaps target) {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.SchedulingKernels", "prefetchedSum", target, TcOptions.DEFAULTS, java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        return c.source();
    }

    private static List<String> localWaitKernel(String method) {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.LocalWaitKernels", method, hip("gfx950"), TcOptions.DEFAULTS, java.util.List.of());
        return c.diagnostics().stream().map(d -> d.code()).toList();
    }

    /** A bounded search of local memory is not a wait: its exit also depends on the loop counter. */
    @Test
    public void legalityAcceptsLocalSearchOnWave64Hip() {
        var f = IrParser.parseFunction("""
                kernel @search(%out: array<i32>) -> void {
                ^entry:
                  %a = alloca.shared i32[64] : ptr<shared>
                  %lid = tornado.thread_id.local<dim = 0>() : i32
                  %wide = sext %lid : i64
                  %four = const 4 : i64
                  %offset = mul %wide, %four : i64
                  %slot = ptr.offset %a, %offset : ptr<shared>
                  store %slot, %lid
                  tornado.barrier.local()
                  %zero = const 0 : i32
                  br ^head(%zero)
                ^head(%i: i32):
                  %n = const 64 : i32
                  %end = icmp.sge %i, %n : i1
                  cond_br %end, ^done, ^test
                ^test:
                  %wi = sext %i : i64
                  %oi = mul %wi, %four : i64
                  %p = ptr.offset %a, %oi : ptr<shared>
                  %v = load %p : i32
                  %key = const 40 : i32
                  %found = icmp.eq %v, %key : i1
                  cond_br %found, ^done, ^next
                ^next:
                  %one = const 1 : i32
                  %j = add %i, %one : i32
                  br ^head(%j)
                ^done:
                  %gid = tornado.thread_id.global<dim = 0>() : i32
                  array.store %out[%gid], %i
                  ret
                }
                """);
        assertEquals(List.of(), uk.ac.manchester.tornado.tc.tornado.Legality.run(f, hip("gfx950")));
    }

    @Test
    public void failureBecomesDiagnosticsNotExceptions() {
        var broken = KERNEL.replace("%y = fmul %x, %f : f32", "%y = fmul %x, %i : f32");
        var c = TcCompiler.compile(IrParser.parseFunction(broken), TargetCaps.CUDA_SM89, TcOptions.DEFAULTS);
        assertFalse(c.succeeded());
        assertEquals("TC-E2107", c.diagnostics().get(0).code());
        assertTrue(c.source().isEmpty());
    }

    @Test
    public void dumpsRequestedStages() throws Exception {
        var dir = Files.createTempDirectory("tc-dump");
        var options = new TcOptions(java.util.Set.of("abi", "emit"), dir, true, java.util.Optional.empty(), false);
        TcCompiler.compile(IrParser.parseFunction(KERNEL), TargetCaps.CUDA_SM89, options);
        try (var files = Files.list(dir)) {
            assertEquals(java.util.List.of("K_scale.06-abi.tcir", "K_scale.09-emit.cu"), files.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    /** A recompilation (another specialisation) of a kernel keeps the dumps of the earlier ones. */
    @Test
    public void recompilationDumpsBesideEarlierOnes() throws Exception {
        var dir = Files.createTempDirectory("tc-dump");
        var options = new TcOptions(java.util.Set.of("emit"), dir, true, java.util.Optional.empty(), false);
        TcCompiler.compile(IrParser.parseFunction(KERNEL), TargetCaps.CUDA_SM89, options);
        TcCompiler.compile(IrParser.parseFunction(KERNEL), TargetCaps.CUDA_SM89, options);
        try (var files = Files.list(dir)) {
            assertEquals(java.util.List.of("K_scale.09-emit.cu", "K_scale~2.09-emit.cu"), files.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    public void inlinesHelperMethodsAndFoldsThem() {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.Scalars", "helpers", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertTrue(c.source().contains("return v3 + 4.0f;"), c.source());
    }

    @Test
    public void emitsFloatLoopExitsWithoutSwappingForever() {
        // Regression: two arm-swapping rules (direct comparison, no else after a jump) undid each
        // other on a float test whose else arm leaves the loop: StackOverflowError on juliaset.
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.ParallelKernels", "escapeTime", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertTrue(c.source().contains("while ("), c.source());
    }

    @Test
    public void vectorTypesAreValues() {
        // Float4 is a register vector: the parameter is loaded from the lanes the runtime copies,
        // Float4.mult inlines to make_float4, setY replaces one lane. Only lanes are read, so the
        // canonicaliser takes them straight from the lanes made (y is the 0 setY wrote).
        // The helpers' bytecode comes from the TornadoVM API classes.
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource
                .classpath("../tc-frontend/target/test-classes" + java.io.File.pathSeparator + "../../tornado-api/target/classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.ParallelKernels", "vectorValue", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        // With math optimisations (the default) the products fuse into fmaf on CUDA.
        assertTrue(c.source().contains("fmaf(v[3], 2.0f, fmaf(v[0], 2.0f, 0.0f))") && !c.source().contains("float4"), c.source());
        assertTrue(c.source().contains("float *v"), c.source());
    }

    @Test
    public void rejectsRecursion() {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classpath("../tc-frontend/target/test-classes");
        var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.Scalars", "recursive", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
        assertFalse(c.succeeded());
        assertEquals("TC-E1009", c.diagnostics().get(0).code());
    }

    /** KernelContext.launch: children resolved through the host classes, compiled once each, in one module. */
    @Test
    public void deviceLaunchesLinkChildKernelsIntoOneModule() throws Exception {
        var urls = new java.net.URL[] { java.nio.file.Path.of("../tc-frontend/target/test-classes").toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
        try (var loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(loader);
            var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.LaunchKernels", "parent", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(c.succeeded(), c.diagnostics().toString());
            var src = c.source();
            var ping = "uk_ac_manchester_tornado_tc_frontend_kernels_LaunchKernels_ping_dp";
            var pong = "uk_ac_manchester_tornado_tc_frontend_kernels_LaunchKernels_pong_dp";
            assertTrue(src.contains(ping + "<<<_dp_grid, _dp_block, 0, cudaStreamTailLaunch>>>"), src);
            assertTrue(src.contains(pong + "<<<_dp_grid, _dp_block>>>"), src);
            // One definition each, declared before any definition (the launches form a cycle).
            assertEquals(1, src.split("void " + ping + "\\(long long \\*_kernel_context[^;]*\\)\\n\\{", -1).length - 1, src);
            assertTrue(src.indexOf("void " + pong + "(") < src.indexOf(")\n{\n", src.indexOf("__global__")), src);
            assertEquals("LaunchKernels_parent", c.entryName());
        }
    }

    /**
     * A launched kernel stays a separate {@code __global__} kernel even when the launch sits in an
     * inlined helper and the same method is also called directly: the call is inlined, the launch is not.
     */
    @Test
    public void launchedKernelsAreNeverInlined() throws Exception {
        var urls = new java.net.URL[] { java.nio.file.Path.of("../tc-frontend/target/test-classes").toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
        try (var loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(loader);
            var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.LaunchKernels", "dispatch", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(c.succeeded(), c.diagnostics().toString());
            var src = c.source();
            var scale = "uk_ac_manchester_tornado_tc_frontend_kernels_LaunchKernels_scale_dp";
            assertTrue(src.contains(scale + "<<<_dp_grid, _dp_block>>>"), src);
            // One definition of the child (its forward declaration aside).
            assertEquals(1, src.split("void " + scale + "\\([^;{]*\\)\\n\\{", -1).length - 1, src);
            // The parent holds one launch and the inlined direct call (* 3.0f), with no device function call.
            var parent = src.substring(src.indexOf("void LaunchKernels_dispatch("));
            assertEquals(1, parent.split(scale + "<<<", -1).length - 1, src);
            assertTrue(parent.contains("3.0f"), src);
            assertFalse(parent.contains(scale + "(_kernel_context"), src);
            // The child is a full kernel with its own thread index.
            var child = src.substring(src.indexOf("void " + scale + "("), src.indexOf("void LaunchKernels_dispatch("));
            assertTrue(child.contains("3.0f") && child.contains("threadIdx.x"), src);
        }
    }

    /** Compile-time operands (DeviceKernel, varargs) reach their call through a merge that carries one value. */
    @Test
    public void launchArgumentsMayBeChosenByATernary() throws Exception {
        var urls = new java.net.URL[] { java.nio.file.Path.of("../tc-frontend/target/test-classes").toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
        try (var loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(loader);
            var c = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.LaunchKernels", "chosenArgument", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(c.succeeded(), c.diagnostics().toString());
            assertTrue(c.source().contains("uk_ac_manchester_tornado_tc_frontend_kernels_LaunchKernels_scale_dp<<<"), c.source());
        }
    }

    /** Every IR stage dump of every test kernel parses back and prints identically (the text is the IR). */
    @Test
    public void everyStageDumpRoundTrips() throws Exception {
        var classes = java.nio.file.Path.of("../tc-frontend/target/test-classes");
        var urls = new java.net.URL[] { classes.toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
        try (var loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader()); var files = Files.walk(classes.resolve("uk/ac/manchester/tornado/tc/frontend/kernels"))) {
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(loader);
            var options = TcOptions.DEFAULTS.withReport(true, Files.createTempDirectory("tc-roundtrip"));
            int stages = 0;
            for (var f : files.filter(p -> p.toString().endsWith(".class") && !p.toString().contains("$")).toList()) {
                var cls = "uk.ac.manchester.tornado.tc.frontend.kernels." + f.getFileName().toString().replace(".class", "");
                for (var m : Class.forName(cls, false, loader).getDeclaredMethods()) {
                    if (!java.lang.reflect.Modifier.isStatic(m.getModifiers()) || !java.lang.reflect.Modifier.isPublic(m.getModifiers())) {
                        continue;
                    }
                    for (var st : TcCompiler.compileJava(source, cls, m.getName(), TargetCaps.CUDA_SM89, options, java.util.List.of()).stages()) {
                        if (st.kind() == TcCompiler.Kind.IR && !st.text().isEmpty()) {
                            stages++;
                            assertEquals(st.text(), uk.ac.manchester.tornado.tc.ir.IrPrinter.print(IrParser.parseFunction(st.text())), cls + "." + m.getName() + " @" + st.name());
                        }
                    }
                }
            }
            assertTrue(stages > 200, "stages checked: " + stages);
        }
    }

    /**
     * MathDx Tile routines become calls into cusolverdx::tiles / cublasdx::tiles: a marker line and the
     * headers for the runtime to link the tilelibs, an auto-declared value for several results read
     * through .F0/.F1, mode tags, cuFFTDx with a worker-warp hint attribute, and a shape error from tile typing.
     */
    @Test
    public void mathDxRoutinesAreLinked() throws Exception {
        var urls = new java.net.URL[] { java.nio.file.Path.of("../tc-frontend/target/test-classes").toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
        try (var loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(loader);
            var solve = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "mathDxSolve", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(solve.succeeded(), solve.diagnostics().toString());
            var s = solve.source();
            assertTrue(s.contains("// tornado-mathdx-tilelibs: cusolverdx cublasdx\n#include \"cusolverdx_tile.hpp\"\n#include \"cublasdx_tile.hpp\""), s);
            assertTrue(s.contains("auto solved = cusolverdx::tiles::cholesky_solve(") && s.contains(", cusolverdx::tiles::lower);"), s);
            assertTrue(s.contains("= solved.F0;") && s.contains("= solved.F1;") && s.contains("ct::tile<int, ct::shape<>>"), s);
            assertTrue(s.contains("cublasdx::tiles::triangular_solve(") && s.contains("cublasdx::tiles::upper, cublasdx::tiles::unit, cublasdx::tiles::left, cublasdx::tiles::trans)"), s);
            var fft = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "mathDxFft", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(fft.succeeded(), fft.diagnostics().toString());
            var f = fft.source();
            assertTrue(f.contains("// tornado-mathdx-tilelibs: cufftdx\n#include \"cufftdx_tile.hpp\""), f);
            assertTrue(f.contains("extern \"C\" [[using cutile : hint(0, num_worker_warps_per_cta = 2)]] __tile_global__ void TileKernels_mathDxFft("), f);
            assertTrue(f.contains("cufftdx::tiles::rfft(") && f.contains(", cufftdx::tiles::axis<1>, cufftdx::tiles::full)") && f.contains("cufftdx::tiles::irfft("), f);
            assertTrue(f.contains("ct::tile<float, ct::shape<16, 16, 2>>") && f.contains("ct::cat(") && f.contains("ct::extract(") && f.contains(", 2_ic)"), f);
            assertTrue(f.contains("ct::shape<16, 16, 1>{}, 0, 0, 0)"), f);
            var bad = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "mathDxNotSquare", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertFalse(bad.succeeded());
            assertTrue(bad.diagnostics().toString().contains("TC-E3402") && bad.diagnostics().toString().contains("square"), bad.diagnostics().toString());
        }
    }

    /** TileContext kernels become CUDA Tile C++: typed tiles, auto views, a loop-carried mma accumulator. */
    @Test
    public void tileKernelsAreCudaTile() throws Exception {
        var urls = new java.net.URL[] { java.nio.file.Path.of("../tc-frontend/target/test-classes").toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
        try (var loader = new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(loader);
            var gemm = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "gemm", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(gemm.succeeded(), gemm.diagnostics().toString());
            var g = gemm.source();
            assertTrue(g.startsWith("#include \"cuda_tile.h\"") && g.contains("#include <cuda_fp16.h>") && g.contains("__tile_global__ void TileKernels_gemm("), g);
            assertTrue(g.contains("ct::tile<float, ct::shape<32, 32>> acc;") && g.contains("acc = ct::mma(") && g.contains("auto av = ct::partition_view{"), g);
            assertTrue(g.contains("reinterpret_cast<__half *>(a)") && g.contains("ct::full<ct::tile<float, ct::shape<32, 32>>>(0.0f)"), g);
            var counted = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "gemmCounted", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(counted.succeeded(), counted.diagnostics().toString());
            assertTrue(counted.source().contains("ct::irange("), counted.source());
            var early = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "gemmEarlyExit", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(early.succeeded(), early.diagnostics().toString());
            assertFalse(early.source().contains("ct::irange("), early.source());
            var sum = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "positiveRowSum", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(sum.succeeded(), sum.diagnostics().toString());
            var r = sum.source();
            assertTrue(r.contains("ct::tile<bool, ct::shape<1, 64>>") && r.contains(" > (float) 0.0") && r.contains("ct::select(") && r.contains("ct::sum(") && r.contains("1_ic)"), r);
            assertTrue(r.contains("ct::tile<float, ct::shape<1, 1>>"), r);
            var gs = TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.TileKernels", "gatherScatter", TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, java.util.List.of());
            assertTrue(gs.succeeded(), gs.diagnostics().toString());
            var s = gs.source();
            assertTrue(s.contains("ct::load_masked(reinterpret_cast<float *>(in) + (ct::broadcast(") && s.contains("ct::shape<32, 64>{}) * (int) ("), s);
            assertTrue(s.contains("ct::store_masked(reinterpret_cast<float *>(out) + ") && s.contains("ct::store(reinterpret_cast<float *>(out) + "), s);
            // The (32, 1) mask is broadcast to the (32, 64) pointer tile in both masked forms.
            assertTrue(java.util.regex.Pattern.compile("ct::load_masked\\(.*, ct::broadcast\\([^;]*, ct::shape<32, 64>\\{\\}\\), ct::full<").matcher(s).find(), s);
            assertTrue(java.util.regex.Pattern.compile("ct::store_masked\\(.*, ct::broadcast\\([^;]*, ct::shape<32, 64>\\{\\}\\)\\);").matcher(s).find(), s);
            assertTrue(s.contains("ct::permute(") && s.contains("ct::dimension_map<0, 1>{}") && s.contains(" + (float) (1.0)"), s);
            assertTrue(s.contains("ct::full<ct::tile<float, ct::shape<32, 64>>>((float) ("), s);
        }
    }

    /** As {@link #review}, from a class loader, which also resolves enum constants such as {@code MMAShape}. */
    private static TcCompiler.Compilation reviewLoaded(String kernel) {
        return reviewLoaded(kernel, TargetCaps.CUDA_SM89);
    }

    private static TcCompiler.Compilation reviewLoaded(String kernel, TargetCaps target) {
        try {
            var urls = new java.net.URL[] { java.nio.file.Path.of("../tc-frontend/target/test-classes").toUri().toURL(), java.nio.file.Path.of("../../tornado-api/target/classes").toUri().toURL() };
            var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource.classLoader(new java.net.URLClassLoader(urls, ClassLoader.getPlatformClassLoader()));
            return TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.RegressionKernels", kernel, target, TcOptions.DEFAULTS, java.util.List.of());
        } catch (java.net.MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static TcCompiler.Compilation review(String kernel, java.util.List<uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact> facts) {
        var source = uk.ac.manchester.tornado.tc.frontend.Frontend.BytecodeSource
                .classpath("../tc-frontend/target/test-classes" + java.io.File.pathSeparator + "../../tornado-api/target/classes");
        return TcCompiler.compileJava(source, "uk.ac.manchester.tornado.tc.frontend.kernels.RegressionKernels", kernel, TargetCaps.CUDA_SM89, TcOptions.DEFAULTS, facts);
    }

    /**
     * TC-12: an accumulator fragment passed to a helper that indexes it as float[] (jitLLM's
     * addTile). Inlined, the helper's array loads had the fragment vector as their array (TC-E2107);
     * they are now the lane reads the frontend emits in the kernel itself.
     */
    @Test
    public void fragmentReadThroughAHelperBecomesLaneReads() {
        var c = review("fragmentThroughHelper", java.util.List.of());
        assertTrue(c.succeeded(), c.diagnostics().toString());
        for (var lane : java.util.List.of(".x", ".y", ".z", ".w")) {
            assertTrue(c.source().contains(lane + ";") || c.source().contains(lane + ")"), lane + " in\n" + c.source());
        }
        var written = review("fragmentWrittenInHelper", java.util.List.of());
        assertFalse(written.succeeded());
        assertEquals("TC-E1010", written.diagnostics().get(0).code(), written.diagnostics().toString());
    }

    /** mmaTF32 computes only m16n8k8: another MMAShape is refused instead of being ignored. */
    @Test
    public void mmaTF32NeedsItsShape() {
        var ok = reviewLoaded("tf32Shape");
        assertTrue(ok.succeeded(), ok.diagnostics().toString());
        assertTrue(ok.source().contains("tc_mma_m16n8k8_tf32("), ok.source());
        var wrong = reviewLoaded("tf32WrongShape");
        assertFalse(wrong.succeeded());
        assertEquals("TC-E1016", wrong.diagnostics().get(0).code(), wrong.diagnostics().toString());
    }

    /**
     * Whole TF32 kernels (accumulator fill, fragments from registers or from local tiles, mmaTF32,
     * mmaStore) compile for an AMD GPU without matrix cores; an FP16 MMA kernel is still refused there.
     */
    @Test
    public void tf32KernelsCompileForHipWithoutMatrixCores() {
        for (String kernel : List.of("tf32Shape", "tf32LocalTiles")) {
            var c = reviewLoaded(kernel, hip("gfx1030"));
            assertTrue(c.succeeded(), kernel + ": " + c.diagnostics());
            assertTrue(c.source().contains("tc_mma_store("), c.source());
        }
        assertTrue(reviewLoaded("tf32LocalTiles").succeeded());
        assertEquals(List.of("TC-E4017"), legality("tornado.mma.m16n8k16", hip("gfx1030")));
    }

    /** mmaLoadBPairSwizzled takes a constant tileN only when it is a power of two of at least 64. */
    @Test
    public void swizzledPairNeedsAPowerOfTwoRow() {
        var ok = reviewLoaded("swizzledPairRow64");
        assertTrue(ok.succeeded(), ok.diagnostics().toString());
        assertTrue(ok.source().contains("tc_mma_load_b_pair_swz("), ok.source());
        var wrong = reviewLoaded("swizzledPairRow96");
        assertFalse(wrong.succeeded());
        assertEquals("TC-E1017", wrong.diagnostics().get(0).code(), wrong.diagnostics().toString());
    }

    /** loadLocalFloat4 compiles on a local array and is refused, with a TornadoVM diagnostic, on a private one. */
    @Test
    public void loadLocalFloat4NeedsALocalArray() {
        var local = review("localFloat4", java.util.List.of());
        assertTrue(local.succeeded(), local.diagnostics().toString());
        assertTrue(local.source().contains("(*(const float4 *)"), local.source());
        var priv = review("privateFloat4", java.util.List.of());
        assertFalse(priv.succeeded());
        assertEquals("TC-E1015", priv.diagnostics().get(0).code(), priv.diagnostics().toString());
    }

    /** Sibling @Parallel loops share dimension x (they ran once per thread of each other). */
    @Test
    public void siblingParallelLoopsShareADimension() {
        var c = review("siblings", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(100), new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(50)));
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertFalse(c.source().contains("threadIdx.y"), c.source());
        assertEquals(1, c.domain().size());
        assertEquals(100, c.domain().get(0).upper());
    }

    /** A reduction into out[1] is refused, not lowered into the partials. */
    /** A work-group reduction is an IR tree the dialect prints like any loop, sized from TargetCaps. */
    @Test
    public void reductionsAreIrTreesSizedByTheTarget() {
        var facts = java.util.List.<uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact>of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(4096),
                new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Reduce(17));
        var sum = review("sum", facts);
        assertTrue(sum.succeeded(), sum.diagnostics().toString());
        var src = sum.source();
        assertTrue(src.contains("__shared__ float reduce_scratch[1024] __attribute__((aligned(16)));") && src.contains("__syncthreads();") && !src.contains("tc_reduce_"), src);
        var max = review("maxOf", facts);
        assertTrue(max.succeeded() && max.source().contains("java_fmaxf("), max.diagnostics().toString());
    }

    @Test
    public void reductionMustAccumulateIntoElementZero() {
        var c = review("reduceAtOne", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(1024), new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Reduce(2)));
        assertFalse(c.succeeded());
        assertEquals("TC-E3204", c.diagnostics().get(0).code());
    }

    /** A matrix allocated and only written in the kernel is dropped (Graal's escape analysis does the same); a read is refused. */
    @Test
    public void writeOnlyAllocationsAreDropped() {
        var c = review("writeOnlyMatrix", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(4)));
        assertTrue(c.succeeded(), c.diagnostics().toString());
        // The matrix's store of 10 is gone with it.
        assertFalse(c.source().contains("10.0f"), c.source());
        var read = review("readMatrix", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(1)));
        assertFalse(read.succeeded());
        assertEquals("TC-E1011", read.diagnostics().get(0).code());
    }

    /** A helper that changes its vector argument is refused (the change was lost). */
    @Test
    public void helperChangingAVectorArgumentIsRefused() {
        var c = review("helperSetter", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(1)));
        assertFalse(c.succeeded());
        assertEquals("TC-E1012", c.diagnostics().get(0).code());
    }

    /** An array chosen at run time is lowered, and its length folds when all candidates agree. */
    @Test
    public void arraysThroughMergesAreLoweredAndTheirLengthsFold() {
        var L = new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(10);
        var same = review("lengthThroughMerge", java.util.List.of(L, L, new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(1),
                new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Unknown()));
        assertTrue(same.succeeded(), same.diagnostics().toString());
        assertTrue(same.source().contains("= 10;"), same.source());
        var different = review("lengthThroughMerge", java.util.List.of(L, new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(20),
                new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(1), new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Unknown()));
        assertTrue(different.succeeded(), different.diagnostics().toString());
    }

    /** In a batch, values see the global index and array indices stay chunk-local, per use. */
    @Test
    public void batchIndexIsGlobalAsValueAndLocalAsIndex() {
        var c = review("batchShared", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(100),
                new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.IndexOffset(1000)));
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertTrue(c.source().contains("i_global = i + 1000;") && c.source().contains("k = (int) ((unsigned int) i_global + (unsigned int) 1);")
                && c.source().contains("out[(int) ((unsigned int) (int) ((unsigned int) k - (unsigned int) 1) - (unsigned int) 1000)] = k;"), c.source());
    }

    /** Not reproduced as a failure: a vector setter after a branch that defined another reference compiles. */
    @Test
    public void vectorSetterAfterABranchCompiles() {
        var c = review("setterAfterBranch", java.util.List.of(new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Length(2),
                new uk.ac.manchester.tornado.tc.tornado.ValueSpecialisation.Fact.Unknown()));
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertTrue(c.source().contains("= 5.0f;"), c.source());
    }
}
