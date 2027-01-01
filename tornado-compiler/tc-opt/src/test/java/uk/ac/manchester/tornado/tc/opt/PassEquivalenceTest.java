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
package uk.ac.manchester.tornado.tc.opt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrParseException;
import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Verifier;
import uk.ac.manchester.tornado.tc.ir.interp.Interpreter;

/**
 * The standard pass pipeline and the math passes do not change what any function of TC's IR test
 * files computes: every pass that changes a function is checked by interpreting the function before
 * and after it ({@link PassEquivalence}). Needs no GPU.
 */
public class PassEquivalenceTest {

    /** Every IR file of the compiler's file tests and the selftest kernels. */
    private static List<Path> corpus() throws IOException {
        // Only the source directories that hold IR: walking whole modules races with their builds, which
        // create and delete target/ directories (surefire's) while this test runs.
        var files = new ArrayList<Path>();
        try (Stream<Path> modules = Files.list(Path.of(".."))) {
            for (var module : modules.sorted().toList()) {
                for (var dir : List.of(module.resolve("src/test/lit"), module.resolve("src/main/resources/selftest"))) {
                    if (Files.isDirectory(dir)) {
                        try (Stream<Path> walk = Files.walk(dir)) {
                            walk.filter(p -> p.toString().endsWith(".tcir")).sorted().forEach(files::add);
                        }
                    }
                }
            }
        }
        return files;
    }

    private record CorpusResult(List<String> mismatches, Map<String, Integer> changedByPass) {
    }

    private static CorpusResult runCorpus(PassManagerFactory factory, PassEquivalence checker, String label, boolean swallowPassDiagnostics) throws IOException {
        var mismatches = new ArrayList<String>();
        var changed = new HashMap<String, Integer>();
        int functions = 0;
        for (var file : corpus()) {
            uk.ac.manchester.tornado.tc.ir.IrModule module;
            try {
                module = IrParser.parseModule(Files.readString(file));
            } catch (IrParseException e) {
                continue; // a parser test of invalid text
            }
            for (var function : module.functions()) {
                Verifier.Stage stage;
                if (Verifier.verify(function, Verifier.Stage.PRE_ABI).isEmpty()) {
                    stage = Verifier.Stage.PRE_ABI;
                } else if (Verifier.verify(function, Verifier.Stage.POST_ABI).isEmpty()) {
                    stage = Verifier.Stage.POST_ABI;
                } else {
                    continue; // a verifier test of invalid IR
                }
                functions++;
                var pm = factory.create(stage).checkSemantics(checker).observe((run, fn) -> {
                    if (run.changed()) {
                        changed.merge(run.pass(), 1, Integer::sum);
                    }
                });
                try {
                    pm.run(function);
                } catch (IllegalStateException e) {
                    if (swallowPassDiagnostics || (e.getMessage() != null && e.getMessage().contains(PassEquivalence.CODE))) {
                        mismatches.add(file.getFileName() + " @" + function.name() + ": " + e.getMessage());
                    } else {
                        throw e;
                    }
                } catch (RuntimeException e) {
                    if (!swallowPassDiagnostics) {
                        throw e;
                    }
                }
            }
        }
        var stats = checker.stats();
        System.out.println("[PassEquivalenceTest/" + label + "] " + functions + " functions; " + stats + "; changed=" + changed);
        assertTrue(functions > 150, "functions checked: " + functions);
        return new CorpusResult(mismatches, changed);
    }

    @FunctionalInterface
    private interface PassManagerFactory {
        PassManager create(Verifier.Stage stage);
    }

    @Test
    public void standardPipelineKeepsSemantics() throws IOException {
        var checker = new PassEquivalence();
        var result = runCorpus(PassManager::standard, checker, "standard", true);
        assertTrue(checker.stats().inputsChecked > 500, "inputs checked: " + checker.stats().inputsChecked);
        assertTrue(result.mismatches().isEmpty(), String.join("\n", result.mismatches()));
    }

    @Test
    public void exactMathPassesKeepSemantics() throws IOException {
        var exact = new PassEquivalence();
        var rExact = runCorpus(stage -> new PassManager(stage).add(new FloatNarrowing(true)).add(new DeadCodeElimination()), exact, "float-narrowing-exact", false);
        assertTrue(rExact.changedByPass().getOrDefault("float-narrowing", 0) > 0, "float-narrowing(true) did not transform any function");
        assertTrue(exact.stats().inputsChecked > 0, "float-narrowing(true) checked 0 inputs");
        assertTrue(rExact.mismatches().isEmpty(), String.join("\n", rExact.mismatches()));

        var safe = new PassEquivalence();
        var rSafe = runCorpus(stage -> new PassManager(stage).add(new FloatNarrowing(false)).add(new DeadCodeElimination()), safe, "float-narrowing-opencl", false);
        assertTrue(rSafe.changedByPass().getOrDefault("float-narrowing", 0) > 0, "float-narrowing(false) did not transform any function");
        assertTrue(safe.stats().inputsChecked > 0, "float-narrowing(false) checked 0 inputs");
        assertTrue(rSafe.mismatches().isEmpty(), String.join("\n", rSafe.mismatches()));

        var half = new PassEquivalence();
        var rHalf = runCorpus(stage -> new PassManager(stage).add(new NativeHalfArithmetic()), half, "native-half", false);
        assertTrue(rHalf.changedByPass().getOrDefault("native-half", 0) > 0, "native-half did not transform any function");
        assertTrue(half.stats().inputsChecked > 0, "native-half checked 0 inputs");
        assertTrue(rHalf.mismatches().isEmpty(), String.join("\n", rHalf.mismatches()));
    }

    /** The interpreter traps if arithmetic marked nsw overflows, and the checker reports a trap that only the pass causes. */
    @Test
    public void noWrapMarksOnlyWhatCannotOverflow() throws IOException {
        var checker = new PassEquivalence();
        var result = runCorpus(stage -> new PassManager(stage).add(new NoWrapInference()), checker, "no-wrap", false);
        assertTrue(result.changedByPass().getOrDefault("no-wrap", 0) > 0, "no-wrap did not transform any function");
        assertTrue(checker.stats().inputsChecked > 0, "no-wrap checked 0 inputs");
        assertTrue(result.mismatches().isEmpty(), String.join("\n", result.mismatches()));
    }

    @Test
    public void mathPeepholesWithinOneUlpButNotBitExact() throws IOException {
        var oneUlp = new PassEquivalence().withMaxUlps(1);
        var rOne = runCorpus(stage -> new PassManager(stage).add(new MathPeepholes()).add(new DeadCodeElimination()), oneUlp, "math-peepholes-1ulp", false);
        assertTrue(rOne.changedByPass().getOrDefault("math-peepholes", 0) > 0, "math-peepholes did not transform any function");
        assertTrue(oneUlp.stats().inputsChecked > 0, "math-peepholes checked 0 inputs");
        assertTrue(rOne.mismatches().isEmpty(), String.join("\n", rOne.mismatches()));

        // Strict bit-for-bit checking must catch math-peepholes's 1-ULP change (1.0f / sqrt(x) vs rsqrt(x)).
        var strict = new PassEquivalence();
        var rStrict = runCorpus(stage -> new PassManager(stage).add(new MathPeepholes()).add(new DeadCodeElimination()), strict, "math-peepholes-strict", false);
        assertTrue(rStrict.mismatches().stream().anyMatch(m -> m.contains("rsqrt.tcir") && m.contains("pass 'math-peepholes'") && m.contains(PassEquivalence.CODE)),
                "expected strict bit-exact check to catch math-peepholes on rsqrt.tcir: " + rStrict.mismatches());
    }

    @Test
    public void fmaRematerializationCheckedAndStrictDetectsSingleRounding() throws IOException {
        var fma = new PassEquivalence();
        var result = runCorpus(stage -> new PassManager(stage).add(new FmaRematerialization()), fma, "fma-remat", false);
        assertTrue(result.changedByPass().getOrDefault("fma-remat", 0) > 0, "fma-remat did not transform any function");
        assertTrue(fma.stats().inputsChecked > 0, "fma-remat checked 0 inputs");
        assertTrue(result.mismatches().isEmpty(), String.join("\n", result.mismatches()));

        // Deterministic cancellation: a = 1 + 2^-23, c = -(1 + 2^-22).
        // Double-rounded a*a + c yields 0.0f; single-rounded fma(a, a, c) keeps the exact 2^-46 residual.
        float a = 1.0f + Math.ulp(1.0f);
        float c = -(1.0f + 2.0f * Math.ulp(1.0f));
        float expectedResidual = Math.ulp(1.0f) * Math.ulp(1.0f);
        var module = IrParser.parseModule(
                "device @cancel() -> f32 {\n^entry:\n  %a = const " + Float.toString(a) + " : f32\n  %c = const " + Float.toString(c)
                        + " : f32\n  %p = fmul %a, %a : f32\n  %s = fadd %p, %c : f32\n  ret %s\n}\n");
        Function before = module.functions().get(0);
        Function after = before.copy();
        assertTrue(new FmaRematerialization().run(after));
        var diff = new PassEquivalence(1, 0, 1000).compare("fma-remat", before, after);
        assertTrue(diff.isPresent(), "strict PassEquivalence must catch single-rounding fma cancellation");
        assertTrue(diff.get().contains(PassEquivalence.CODE), "expected " + PassEquivalence.CODE + " in: " + diff.get());
        var interp = new Interpreter();
        var rBefore = (Interpreter.Outcome.Returned) interp.run(before, List.of(), Interpreter.Thread.single(), 1000);
        var rAfter = (Interpreter.Outcome.Returned) interp.run(after, List.of(), Interpreter.Thread.single(), 1000);
        assertEquals(0L, rBefore.value(), "mul+add rounds away the 2^-46 term");
        assertEquals(Float.floatToRawIntBits(expectedResidual) & 0xffff_ffffL, rAfter.value(), "fma must retain exact 2^-46 residual");
    }

    @Test
    public void rejectsBrokenMathPassAndUlpEdgeCases() {
        // Broken rewrite (1 / sqrt(x) -> sqrt(x)) must fail even with a 1-ULP tolerance.
        var inv = IrParser.parseModule("""
                device @inv(%x: f32) -> f32 {
                ^entry:
                  %one = const 1.0 : f32
                  %s = math.sqrt(%x) : f32
                  %r = fdiv %one, %s : f32
                  ret %r
                }
                """).functions().get(0);
        var broken = new Pass() {
            @Override
            public String name() {
                return "broken-math";
            }

            @Override
            public boolean run(Function f) {
                for (var block : f.blocks()) {
                    for (var inst : List.copyOf(block.insts())) {
                        if (inst.opcode() instanceof Opcode.Binary(var op) && op == Opcode.BinaryOp.FDIV
                                && inst.operand(1) instanceof Inst sqrt) {
                            inst.replaceAllUsesWith(sqrt);
                            inst.erase();
                            return true;
                        }
                    }
                }
                return false;
            }
        };
        var err = new PassEquivalence().withMaxUlps(1).compare("broken-math", inv.copy(), apply(inv, broken));
        assertTrue(err.isPresent(), "broken math pass must be caught even at 1 ULP");
        assertTrue(err.get().contains(PassEquivalence.CODE), "expected " + PassEquivalence.CODE + " in: " + err.get());
        assertEquals("TC-E9004", PassEquivalence.CODE);

        // Even with maxUlps=1 (or Long.MAX_VALUE), signed zero, NaN vs non-NaN, Inf vs finite, and 2-ULP drift fail.
        assertFailsWithConst("signed-zero", "0.0", "-0.0", 1);
        assertFailsWithConst("signed-zero-huge-ulp", "0.0", "-0.0", Long.MAX_VALUE);
        assertFailsWithConst("nan-vs-finite", "nan", "1.0", 1);
        assertFailsWithConst("nan-vs-finite-huge-ulp", "nan", "1.0", Long.MAX_VALUE);
        assertFailsWithConst("nan-vs-inf", "nan", "inf", 1);
        assertFailsWithConst("inf-vs-max", "inf", Float.toString(Float.MAX_VALUE), 1);
        float base = 1.0f;
        float twoUlps = Math.nextUp(Math.nextUp(base));
        assertFailsWithConst("two-ulps", Float.toString(base), Float.toString(twoUlps), 1);

        // Distinct NaN payloads must compare equal through PassEquivalence with maxUlps=1.
        var nanA = IrParser.parseModule("""
                device @nan_id() -> f32 {
                ^entry:
                  %k = const 2143289345 : i32
                  %f = bitcast %k : f32
                  ret %f
                }
                """).functions().get(0);
        var nanB = IrParser.parseModule("""
                device @nan_id() -> f32 {
                ^entry:
                  %k = const 2143289346 : i32
                  %f = bitcast %k : f32
                  ret %f
                }
                """).functions().get(0);
        assertTrue(new PassEquivalence(1, 0, 1000).withMaxUlps(1).compare("nan-payloads", nanA, nanB).isEmpty(),
                "distinct NaN payloads must compare equal with maxUlps=1");

        // Same-sign zero and smallest subnormal are 1 encoding apart and pass at maxUlps=1.
        assertTrue(new PassEquivalence(1, 0, 1000).withMaxUlps(1).compare("zero-subnormal", constFn("0.0"), constFn(Float.toString(Float.MIN_VALUE))).isEmpty());
        // Opposite-sign smallest subnormals differ in sign bit and fail even at maxUlps=2.
        assertFailsWithConst("neg-pos-subnormal", Float.toString(-Float.MIN_VALUE), Float.toString(Float.MIN_VALUE), 2);
    }

    private static Function constFn(String v) {
        return IrParser.parseModule("device @c() -> f32 {\n^entry:\n  %v = const " + v + " : f32\n  ret %v\n}\n").functions().get(0);
    }

    private static void assertFailsWithConst(String label, String a, String b, long ulps) {
        var err = new PassEquivalence(1, 0, 1000).withMaxUlps(ulps).compare(label, constFn(a), constFn(b));
        assertTrue(err.isPresent(), label + " must fail even with maxUlps=" + ulps);
        assertTrue(err.get().contains(PassEquivalence.CODE), label + " missing " + PassEquivalence.CODE);
    }

    private static Function apply(Function fn, Pass pass) {
        pass.run(fn);
        return fn;
    }
}
