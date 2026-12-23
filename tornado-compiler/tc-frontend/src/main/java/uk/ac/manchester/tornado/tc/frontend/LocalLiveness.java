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
package uk.ac.manchester.tornado.tc.frontend;

import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ALOAD;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ALOAD_3;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ASTORE;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ASTORE_3;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ATHROW;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.GOTO;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.GOTO_W;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ISTORE;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.ISTORE_0;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.LOOKUPSWITCH;
import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.TABLESWITCH;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode;
import uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.Insn;

/**
 * Which local slots of a method hold a reference that is read later (backward liveness over the
 * bytecode). A live slot is assigned on every path to that point and holds a reference on all of them, as
 * the JVM verifies; a dead one may be unassigned or left over from another variable.
 */
final class LocalLiveness {

    private final List<Insn> insns;
    /** The live slots after each instruction; computed on first use. */
    private BitSet[] after;

    LocalLiveness(List<Insn> insns) {
        this.insns = insns;
    }

    BitSet referencesLiveAfter(int index) {
        if (after == null) {
            compute();
        }
        return after[index];
    }

    private void compute() {
        Map<Integer, Integer> indexOfBci = new HashMap<>();
        for (int i = 0; i < insns.size(); i++) {
            indexOfBci.put(insns.get(i).bci(), i);
        }
        var before = new BitSet[insns.size()];
        after = new BitSet[insns.size()];
        for (int i = 0; i < insns.size(); i++) {
            before[i] = new BitSet();
            after[i] = new BitSet();
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = insns.size() - 1; i >= 0; i--) {
                var insn = insns.get(i);
                int op = insn.opcode();
                for (var target : insn.targets()) {
                    after[i].or(before[indexOfBci.get(target)]);
                }
                boolean leaves = op == GOTO || op == GOTO_W || op == TABLESWITCH || op == LOOKUPSWITCH || op == ATHROW || Bytecode.isReturn(op);
                if (!leaves && i + 1 < insns.size()) {
                    after[i].or(before[i + 1]);
                }
                var live = (BitSet) after[i].clone();
                if (op >= ISTORE && op <= ASTORE) {
                    live.clear(insn.index());
                } else if (op >= ISTORE_0 && op <= ASTORE_3) {
                    live.clear((op - ISTORE_0) % 4);
                } else if (op == ALOAD) {
                    live.set(insn.index());
                } else if (op >= ALOAD_3 - 3 && op <= ALOAD_3) {
                    live.set(op - (ALOAD_3 - 3));
                }
                if (!live.equals(before[i])) {
                    before[i] = live;
                    changed = true;
                }
            }
        }
    }
}
