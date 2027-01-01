/*
 * Copyright (c) 2027, APT Group, Department of Computer Science,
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree;
import uk.ac.manchester.tornado.tc.ir.analysis.IntRanges;

/** Dominance against its definition on random control-flow graphs, and on a function that is one deep chain. */
public class DominatorTreeTest {

    @Test
    public void agreesWithTheDefinitionOnRandomGraphs() {
        for (int seed = 0; seed < 300; seed++) {
            var function = randomFunction(new Random(seed), 2 + seed % 15);
            var tree = new DominatorTree(function);
            var reachable = reach(function, null);
            for (var a : function.blocks()) {
                var without = reach(function, a);
                for (var b : function.blocks()) {
                    // a dominates b if b can run, but cannot be reached around a
                    boolean expected = reachable.contains(a) && reachable.contains(b) && !without.contains(b);
                    assertEquals(expected, tree.dominates(a, b), "seed " + seed + ": " + a.label() + " dominates " + b.label() + "\n" + function);
                }
            }
        }
    }

    /** Nested comparisons of one value: each question about its range asks which of them dominate a block. */
    @Test
    public void aDeepChainOfBranchesIsFast() {
        int depth = 3000;
        var function = new Function("chain", Function.Kind.KERNEL, Type.VOID);
        var block = function.newBlock("entry");
        var x = block.addArg(Type.I32, "x");
        for (int i = 0; i < depth; i++) {
            var inner = function.newBlock("inner" + i);
            var out = function.newBlock("out" + i);
            new IrBuilder(out).ret();
            var b = new IrBuilder(block);
            var bound = b.constInt(Type.I32, i);
            b.add(x, bound);
            b.condBr(b.icmp(Opcode.IntPredicate.SGT, x, bound), inner, List.of(), out, List.of());
            block = inner;
        }
        new IrBuilder(block).ret();
        var ranges = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> new IntRanges(function));
        assertEquals(depth, ranges.at(x, block).lo());
        var tree = new DominatorTree(function);
        assertTrue(tree.dominates(function.entry(), block));
        assertFalse(tree.dominates(block, function.entry()));
    }

    private static Function randomFunction(Random random, int blocks) {
        var function = new Function("random", Function.Kind.KERNEL, Type.VOID);
        var all = new ArrayList<Block>();
        for (int i = 0; i < blocks; i++) {
            all.add(function.newBlock("b" + i));
        }
        var condition = all.get(0).addArg(Type.I1, "condition");
        for (var block : all) {
            // The entry block has no predecessors.
            var target = all.get(1 + random.nextInt(blocks - 1));
            switch (random.nextInt(4)) {
                case 0 -> new IrBuilder(block).ret();
                case 1 -> new IrBuilder(block).br(target, List.of());
                default -> new IrBuilder(block).condBr(condition, target, List.of(), all.get(1 + random.nextInt(blocks - 1)), List.of());
            }
        }
        return function;
    }

    /** The blocks that the entry reaches without going through {@code avoided}. */
    private static Set<Block> reach(Function function, Block avoided) {
        var seen = new HashSet<Block>();
        var open = new ArrayDeque<Block>(List.of(function.entry()));
        while (!open.isEmpty()) {
            var block = open.pop();
            if (block != avoided && seen.add(block)) {
                open.addAll(block.successors());
            }
        }
        return seen;
    }
}
