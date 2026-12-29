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
package uk.ac.manchester.tornado.tc.ir.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.Function;

/**
 * Post-dominator tree of a function's control-flow graph: the dominator tree of the reversed graph,
 * rooted at a virtual exit that every block without successors (a {@code ret} or {@code unreachable})
 * flows into. It uses the same Cooper-Harvey-Kennedy algorithm as {@link DominatorTree}.
 *
 * <p>A block from which no exit can be reached (an infinite loop) has no post-dominator; neither has a
 * block whose only post-dominator is the virtual exit. {@link #immediatePostDominator} is empty for both.</p>
 */
public final class PostDominatorTree {

    private final Map<Block, Integer> index = new IdentityHashMap<>();
    private final List<Block> blocks;
    /** Immediate post-dominator by index; {@code exit} for the virtual exit's children, -1 when none. */
    private final int[] ipdom;
    /** Position in reverse postorder of the reversed graph; the virtual exit is 0. */
    private final int[] order;
    private final int exit;

    public PostDominatorTree(Function function) {
        this.blocks = List.copyOf(function.blocks());
        int n = blocks.size();
        for (int i = 0; i < n; i++) {
            index.put(blocks.get(i), i);
        }
        this.exit = n;
        // Reversed edges: the successors of b in the reversed graph are its predecessors.
        var reversedSuccessors = new ArrayList<List<Integer>>();
        for (int i = 0; i <= n; i++) {
            reversedSuccessors.add(new ArrayList<>());
        }
        var reversedPredecessors = new ArrayList<List<Integer>>();
        for (int i = 0; i <= n; i++) {
            reversedPredecessors.add(new ArrayList<>());
        }
        for (int b = 0; b < n; b++) {
            var successors = blocks.get(b).successors();
            if (successors.isEmpty()) {
                reversedSuccessors.get(exit).add(b);
                reversedPredecessors.get(b).add(exit);
            }
            for (var s : successors) {
                Integer si = index.get(s);
                if (si != null && !reversedSuccessors.get(si).contains(b)) {
                    reversedSuccessors.get(si).add(b);
                    reversedPredecessors.get(b).add(si);
                }
            }
        }
        var rpo = reversePostorder(reversedSuccessors);
        this.order = new int[n + 1];
        Arrays.fill(order, -1);
        for (int i = 0; i < rpo.size(); i++) {
            order[rpo.get(i)] = i;
        }
        this.ipdom = new int[n + 1];
        Arrays.fill(ipdom, -1);
        ipdom[exit] = exit;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int b : rpo) {
                if (b == exit) {
                    continue;
                }
                int next = -1;
                for (int p : reversedPredecessors.get(b)) {
                    if (ipdom[p] < 0) {
                        continue;
                    }
                    next = next < 0 ? p : intersect(p, next);
                }
                if (next >= 0 && ipdom[b] != next) {
                    ipdom[b] = next;
                    changed = true;
                }
            }
        }
    }

    /** True when an exit ({@code ret} or {@code unreachable}) can be reached from {@code block}. */
    public boolean reachesExit(Block block) {
        Integer i = index.get(block);
        return i != null && order[i] >= 0;
    }

    /** The nearest block that every path from {@code block} to an exit passes through, if any. */
    public Optional<Block> immediatePostDominator(Block block) {
        Integer i = index.get(block);
        if (i == null || ipdom[i] < 0 || ipdom[i] == exit) {
            return Optional.empty();
        }
        return Optional.of(blocks.get(ipdom[i]));
    }

    /** True when every path from {@code b} to an exit passes through {@code a} (reflexive). */
    public boolean postDominates(Block a, Block b) {
        Integer ai = index.get(a);
        Integer bi = index.get(b);
        if (ai == null || bi == null || order[ai] < 0 || order[bi] < 0) {
            return false;
        }
        int current = bi;
        while (true) {
            if (current == ai) {
                return true;
            }
            if (current == exit) {
                return false;
            }
            current = ipdom[current];
        }
    }

    private int intersect(int a, int b) {
        int finger1 = a;
        int finger2 = b;
        while (finger1 != finger2) {
            while (order[finger1] > order[finger2]) {
                finger1 = ipdom[finger1];
            }
            while (order[finger2] > order[finger1]) {
                finger2 = ipdom[finger2];
            }
        }
        return finger1;
    }

    private List<Integer> reversePostorder(List<List<Integer>> successors) {
        var postorder = new ArrayList<Integer>();
        var visited = new boolean[successors.size()];
        record Frame(int node, int next) {
        }
        var stack = new ArrayDeque<Frame>();
        stack.push(new Frame(exit, 0));
        visited[exit] = true;
        while (!stack.isEmpty()) {
            var frame = stack.pop();
            var out = successors.get(frame.node());
            if (frame.next() < out.size()) {
                stack.push(new Frame(frame.node(), frame.next() + 1));
                int s = out.get(frame.next());
                if (!visited[s]) {
                    visited[s] = true;
                    stack.push(new Frame(s, 0));
                }
            } else {
                postorder.add(frame.node());
            }
        }
        java.util.Collections.reverse(postorder);
        return postorder;
    }
}
