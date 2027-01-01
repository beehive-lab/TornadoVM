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
package uk.ac.manchester.tornado.tc.tornado;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Verifier;

/**
 * @Reduce lowering: the parallel loop runs one iteration per thread, the reduction store becomes a
 * work-group reduction and a write of the group's slot by thread 0; the domain covers the loop.
 */
public class ReductionLoweringTest {

    private static final String SUM = """
            kernel @K.sum(%in: array<f32>, %out: array<f32>) -> void {
            ^entry:
              %zero = const 0 : i32
              %fzero = const 0.0 : f32
              array.store %out[%zero], %fzero
              br ^head(%zero)
            ^head(%i: i32) [parallel<iv = 0>]:
              %n = const 4096 : i32
              %done = icmp.sge %i, %n : i1
              cond_br %done, ^exit, ^body
            ^body:
              %x = array.load %in[%i] : f32
              %k = const 0 : i32
              %acc = array.load %out[%k] : f32
              %s = fadd %acc, %x : f32
              array.store %out[%k], %s
              %one = const 1 : i32
              %next = add %i, %one : i32
              br ^head(%next)
            ^exit:
              ret
            }
            """;

    private static final String ROWS = """
            kernel @K.rows(%in: array<f32>, %out: array<f32>, %scratch: array<f32>) -> void {
            ^entry:
              %zero = const 0 : i32
              %one = const 1 : i32
              %reset = const 0.0 : f32
              %rows = array.length %out : i32
              br ^outer(%zero)
            ^outer(%t: i32) [parallel<iv = 0>]:
              %end = icmp.sge %t, %rows : i1
              cond_br %end, ^exit, ^start
            ^start:
              array.store %scratch[%zero], %reset
              br ^inner(%zero)
            ^inner(%i: i32) [parallel<iv = 0>]:
              %width = const 257 : i32
              %done = icmp.sge %i, %width : i1
              cond_br %done, ^copy, ^body
            ^body:
              %x = array.load %in[%i] : f32
              %old = array.load %scratch[%zero] : f32
              %sum = fadd %old, %x : f32
              array.store %scratch[%zero], %sum
              %next = add %i, %one : i32
              br ^inner(%next)
            ^copy:
              %value = array.load %scratch[%zero] : f32
              array.store %out[%t], %value
              %row = add %t, %one : i32
              br ^outer(%row)
            ^exit:
              ret
            }
            """;

    private static final String DIRECT_ROWS = ROWS.replace(", %scratch: array<f32>", "")
            .replace("array.length %out", "const 37")
            .replace("%value = array.load %scratch[%zero] : f32", "")
            .replace("array.store %out[%t], %value", "")
            .replace("%scratch[%zero]", "%out[%t]");

    @Test
    public void directRowsWriteOnlyTheRowResult() {
        for (String update : List.of("fadd %old, %x", "fmul %old, %x", "math.min(%old, %x)", "math.max(%old, %x)")) {
            var function = IrParser.parseFunction(DIRECT_ROWS.replace("fadd %old, %x", update));
            var info = ReductionLowering.info(function, List.of(1));
            assertEquals(List.of(1), info.rowWrites());
            assertTrue(info.operations().isEmpty());
            assertTrue(ReductionLowering.run(function, List.of(false, true), 64).isEmpty());
            assertTrue(Verifier.verify(function).isEmpty());
            String text = new IrPrinter(false).printFunction(function);
            assertTrue(text.contains("tornado.group_id"));
            assertTrue(!text.contains("last_row"));
        }
    }

    @Test
    public void rowMathInputsSurviveLowering() {
        for (String math : List.of("math.exp", "math.abs", "math.sqrt")) {
            for (boolean direct : List.of(true, false)) {
                String source = direct ? DIRECT_ROWS : ROWS.replace("array.length %out", "const 37");
                var function = IrParser.parseFunction(source.replace("%sum = fadd %old, %x", "%term = " + math + "(%x) : f32\n  %sum = fadd %old, %term"));
                var targets = direct ? List.of(false, true) : List.of(false, false, true);
                var diagnostics = ReductionLowering.run(function, targets, 64);
                assertTrue(diagnostics.isEmpty(), diagnostics.toString());
                assertTrue(Verifier.verify(function).isEmpty());
                assertTrue(new IrPrinter(false).printFunction(function).contains(math + "("));
            }
        }
    }

    @Test
    public void rowDiagnosticsIdentifyUnsupportedInputs() {
        assertRowRefusal(DIRECT_ROWS.replace("f32", "f64"), "only float");
        assertRowRefusal(DIRECT_ROWS.replace("fadd %old, %x", "fsub %old, %x"), "unsupported row reduction operation");
        assertRowRefusal(DIRECT_ROWS.replace("fadd %old, %x", "math.pow(%old, %x)"), "unsupported row reduction operation");
        assertRowRefusal(DIRECT_ROWS.replace("%old = array.load", "tornado.barrier.local()\n  %old = array.load"), "tornado.barrier.local");
    }

    private static void assertRowRefusal(String source, String reason) {
        var function = IrParser.parseFunction(source);
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        String before = new IrPrinter(false).printFunction(function);
        var diagnostic = ReductionLowering.run(function, List.of(false, true), 64).getFirst();
        assertEquals("TC-E3204", diagnostic.code());
        assertTrue(diagnostic.message().contains(reason), diagnostic.message());
        assertEquals(before, new IrPrinter(false).printFunction(function));
    }

    @Test
    public void directRowsRequireConsistentRowIndices() {
        for (String source : List.of(DIRECT_ROWS.replace("%out[%t], %reset", "%out[%zero], %reset"),
                DIRECT_ROWS.replace("array.load %out[%t]", "array.load %out[%zero]"),
                DIRECT_ROWS.replace("%out[%t], %sum", "%out[%zero], %sum"), DIRECT_ROWS.replace("%out[%t]", "%out[%zero]"))) {
            var function = IrParser.parseFunction(source);
            String before = new IrPrinter(false).printFunction(function);
            assertEquals("TC-E3204", ReductionLowering.run(function, List.of(false, true), 64).getFirst().code());
            assertEquals(before, new IrPrinter(false).printFunction(function));
        }
    }

    @Test
    public void readOnlyReduceParameterDoesNotHideRowProducer() {
        var function = IrParser.parseFunction(ROWS.replace("array.length %out", "const 37"));
        var info = ReductionLowering.info(function, List.of(0, 2));
        assertEquals(List.of(1, 2), info.rowWrites());
        assertTrue(info.rowReduction());
        assertTrue(info.operations().isEmpty());
        assertTrue(ReductionLowering.run(function, List.of(true, false, true), 64).isEmpty());
        assertTrue(Verifier.verify(function).isEmpty());
    }

    @Test
    public void rowClassificationSurvivesSpecialisation() {
        var function = IrParser.parseFunction(ROWS);
        assertTrue(ReductionLowering.info(function, List.of(2)).rowReduction());
        var specialised = IrParser.parseFunction(ROWS.replace("array.length %out", "const 37"));
        assertTrue(ReductionLowering.info(specialised, List.of(2)).rowReduction());
        assertTrue(ReductionLowering.run(specialised, List.of(false, false, true), 64).isEmpty());
        assertTrue(Verifier.verify(specialised).isEmpty(), Verifier.verify(specialised).toString());
        var ir = new IrPrinter(false).printFunction(specialised);
        assertTrue(ir.contains("tornado.group_count<dim = 0>()"), ir);
        assertTrue(!ir.contains("tornado.global_size"), ir);
        assertEquals(List.of(new ParallelLoopLowering.Domain(0, 0, 1, 37 * 257)), ParallelLoopLowering.domain(specialised));
    }

    @Test
    public void rowOperationsWithScalarSeedStartAndStep() {
        for (String op : List.of("add", "mul", "max", "min")) {
            String update = switch (op) {
                case "add", "mul" -> "f" + op + " %old, %x";
                default -> "math." + op + "(%old, %x)";
            };
            var function = IrParser.parseFunction(ROWS.replace("%scratch: array<f32>)", "%scratch: array<f32>, %seed: f32, %first: i32, %step: i32)")
                    .replace("%reset = const 0.0 : f32", "").replace("%reset", "%seed").replace("fadd %old, %x", update)
                    .replace("br ^outer(%zero)", "br ^outer(%first)").replace("br ^inner(%zero)", "br ^inner(%first)")
                    .replace(", %one : i32", ", %step : i32").replace("%scratch[%zero]", "%scratch[%first]"));
            assertTrue(ReductionLowering.info(function, List.of(2)).rowReduction());
            ValueSpecialisation.run(function, List.of(new ValueSpecialisation.Fact.Length(37 * 257), new ValueSpecialisation.Fact.Length(37),
                    new ValueSpecialisation.Fact.Reduce(1), new ValueSpecialisation.Fact.Scalar(op.equals("add") ? 0f : 2f),
                    new ValueSpecialisation.Fact.Scalar(0), new ValueSpecialisation.Fact.Scalar(1)));
            assertTrue(ReductionLowering.info(function, List.of(2)).rowReduction());
            assertTrue(ReductionLowering.run(function, List.of(false, false, true, false, false, false), 64).isEmpty(), op);
            assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        }
    }

    @Test
    public void mixedScratchIndicesNeverTriggerScalarFold() {
        // Each bit selects a parameter instead of literal zero at reset, load, store or copy.
        for (String update : List.of("fadd %old, %x", "fmul %old, %x", "math.min(%old, %x)", "math.max(%old, %x)")) {
            for (int mask = 1; mask < 16; mask++) {
                String source = ROWS.replace("%scratch: array<f32>)", "%scratch: array<f32>, %slot: i32)")
                        .replace("array.length %out", "const 37").replace("fadd %old, %x", update);
                var parts = source.split("%scratch\\[%zero\\]");
                assertEquals(5, parts.length);
                var ir = new StringBuilder(parts[0]);
                for (int bit = 0; bit < 4; bit++) {
                    ir.append((mask & (1 << bit)) == 0 ? "%scratch[%zero]" : "%scratch[%slot]").append(parts[bit + 1]);
                }
                for (int slot : List.of(0, 1)) {
                    var function = IrParser.parseFunction(ir.toString());
                    var info = ReductionLowering.info(function, List.of(2));
                    assertTrue(info.rowReduction());
                    assertTrue(info.operations().isEmpty());
                    ValueSpecialisation.run(function, List.of(new ValueSpecialisation.Fact.Length(257), new ValueSpecialisation.Fact.Length(37),
                            new ValueSpecialisation.Fact.Reduce(2), new ValueSpecialisation.Fact.Scalar(slot)));
                    assertEquals(info, ReductionLowering.info(function, List.of(2)));
                    var diagnostics = ReductionLowering.run(function, List.of(false, false, true, false), 64);
                    if (slot == 0) {
                        assertTrue(diagnostics.isEmpty(), update + " mask " + mask);
                    } else {
                        assertEquals("TC-E3204", diagnostics.get(0).code());
                    }
                    assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
                }
            }
        }
    }

    @Test
    public void rejectUnsupportedRowIndicesBeforeRewriting() {
        var rows = ROWS.replace("array.length %out", "const 37");
        for (String invalid : List.of(rows.replace("^outer(%zero)", "^outer(%one)"), rows.replace("^inner(%zero)", "^inner(%one)"),
                rows.replace("add %t, %one", "add %t, %zero"), rows.replace("add %i, %one", "add %i, %zero"),
                rows.replace("%scratch[%zero]", "%scratch[%one]"))) {
            var function = IrParser.parseFunction(invalid);
            assertTrue(ReductionLowering.info(function, List.of(2)).rowReduction());
            assertEquals("TC-E3204", ReductionLowering.run(function, List.of(false, false, true)).get(0).code());
            assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        }
    }

    @Test
    public void rejectInvertedRowLoopConditions() {
        for (String iv : List.of("%t", "%i")) {
            var function = IrParser.parseFunction(ROWS.replace("array.length %out", "const 37").replace("icmp.sge " + iv, "icmp.slt " + iv));
            assertTrue(ReductionLowering.info(function, List.of(2)).rowReduction());
            assertEquals("TC-E3204", ReductionLowering.run(function, List.of(false, false, true)).get(0).code());
        }
    }

    @Test
    public void acceptAscendingLoopsWithTrueBranchToBody() {
        var function = IrParser.parseFunction(ROWS.replace("array.length %out", "const 37").replace("icmp.sge", "icmp.slt")
                .replace("^exit, ^start", "^start, ^exit").replace("^copy, ^body", "^body, ^copy"));
        assertTrue(ReductionLowering.run(function, List.of(false, false, true)).isEmpty());
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
    }

    @Test
    public void rejectScratchReadBeforeInnerLoop() {
        String read = "%old = array.load %scratch[%zero] : f32";
        var function = IrParser.parseFunction(ROWS.replace("array.length %out", "const 37").replace(read, "").replace("br ^inner(%zero)", read + "\n  br ^inner(%zero)"));
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        assertTrue(ReductionLowering.info(function, List.of(2)).rowReduction());
        assertEquals("TC-E3204", ReductionLowering.run(function, List.of(false, false, true)).get(0).code());
    }

    @Test
    public void sumBecomesWorkGroupReduction() {
        var function = IrParser.parseFunction(SUM);
        assertTrue(ReductionLowering.run(function, List.of(false, true), 256).isEmpty());
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        var text = new IrPrinter(false).printFunction(function);
        // The tree is IR: a shared array sized by the largest work-group, barriers and a halving fold.
        assertTrue(text.contains("alloca.shared") && text.contains("[256] : ptr<shared>"), text);
        assertTrue(text.contains("tornado.barrier.local()") && text.contains("%half"), text);
        // Each thread accumulates a grid-stride loop from the neutral element.
        assertTrue(text.contains("tornado.global_size<dim = 0>()") && text.contains("%acc: f32"), text);
        assertTrue(!text.contains("array.load %out"), text);
        assertTrue(!text.contains("tornado.reduce"), text);
        assertTrue(text.contains("tornado.group_id<dim = 0>()"), text);
        assertTrue(!text.contains("parallel<iv = 0>"), text);
        assertEquals(List.of(new ParallelLoopLowering.Domain(0, 0, 1, 4096)), ParallelLoopLowering.domain(function));
    }

    /**
     * The initial value stored before the loop ({@code out[0] = 0}) is sequential code: run by every thread it was a
     * write-write race on {@code out[0]} (SentryWard: conflicting accesses with no required ordering, on every
     * {@code @Reduce} kernel with such a store). It runs on global thread 0 only.
     */
    @Test
    public void initialValueIsStoredByOneThread() {
        var function = IrParser.parseFunction(SUM);
        assertTrue(ReductionLowering.run(function, List.of(false, true), 256).isEmpty());
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        var text = new IrPrinter(false).printFunction(function);
        String initBlock = block(text, "^entry.init:");
        assertTrue(initBlock.contains("array.store %out[%zero], %fzero"), text);
        String entry = block(text, "^entry:");
        assertTrue(entry.contains("tornado.thread_id.global<dim = 0>()") && entry.contains("icmp.eq"), entry);
        assertTrue(entry.contains("cond_br") && entry.contains("^entry.init") && entry.contains("^entry.after_init"), entry);
        assertTrue(!entry.contains("array.store %out"), entry);
    }

    /** The printed block whose label line is {@code label}, up to the next label. */
    private static String block(String text, String label) {
        int start = text.indexOf("\n" + label);
        assertTrue(start >= 0, label + " in\n" + text);
        int end = text.indexOf("\n^", start + 1);
        return text.substring(start, end < 0 ? text.length() : end);
    }

    /** Read back outside the loop, the array keeps the store on every thread: one writer would race with the readers. */
    @Test
    public void initialValueReadBackIsNotGuarded() {
        var readBack = SUM.replace("""
                ^exit:
                  ret""", """
                ^exit:
                  %r = array.load %out[%zero] : f32
                  ret""");
        var function = IrParser.parseFunction(readBack);
        assertTrue(ReductionLowering.run(function, List.of(false, true), 256).isEmpty());
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        assertTrue(!new IrPrinter(false).printFunction(function).contains("^entry.init:"));
    }

    @Test
    public void chainOfTheSameOperationIsAReduction() {
        // out[0] = (out[0] + x) + 1: the read of out[0] is anywhere along a chain of additions.
        var chain = SUM.replace("""
                  %s = fadd %acc, %x : f32""", """
                  %y = fadd %acc, %x : f32
                  %c = const 1.0 : f32
                  %s = fadd %y, %c : f32""");
        var function = IrParser.parseFunction(chain);
        assertTrue(ReductionLowering.run(function, List.of(false, true)).isEmpty());
        assertTrue(Verifier.verify(function).isEmpty(), Verifier.verify(function).toString());
        assertTrue(ReductionLowering.info(IrParser.parseFunction(chain), List.of(1)).operations().equals(List.of("add")));
    }

    @Test
    public void mixedOperationsAreRefused() {
        var mixed = SUM.replace("""
                  %s = fadd %acc, %x : f32""", """
                  %y = fmul %acc, %x : f32
                  %s = fadd %y, %x : f32""");
        assertEquals("TC-E3204", ReductionLowering.run(IrParser.parseFunction(mixed), List.of(false, true)).get(0).code());
    }

    @Test
    public void readOnlyReduceArrayIsAnOrdinaryKernel() {
        var function = IrParser.parseFunction(SUM.replace("array.store %out[%k], %s", "array.store %in[%i], %s"));
        assertTrue(ReductionLowering.run(function, List.of(false, true)).isEmpty());
        assertTrue(new IrPrinter(false).printFunction(function).contains("parallel<iv = 0>"));
    }

    @Test
    public void conditionalReductionIsRefused() {
        var conditional = SUM.replace("""
                  %x = array.load %in[%i] : f32""", """
                  %x = array.load %in[%i] : f32
                  %neg = fcmp.olt %x, %fzero : i1
                  cond_br %neg, ^add, ^skip
                ^add:""").replace("""
                  %one = const 1 : i32""", """
                  br ^skip
                ^skip:
                  %one = const 1 : i32""");
        var problems = ReductionLowering.run(IrParser.parseFunction(conditional), List.of(false, true));
        assertEquals("TC-E3204", problems.get(0).code());
    }
}
