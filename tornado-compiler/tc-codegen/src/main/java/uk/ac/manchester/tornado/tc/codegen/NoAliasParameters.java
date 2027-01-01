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
package uk.ac.manchester.tornado.tc.codegen;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.IntrinsicRegistry;
import uk.ac.manchester.tornado.tc.ir.IntrinsicRegistry.Effect;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * Which kernel parameters are declared {@code restrict}. The function's {@code noalias} attribute names
 * the arrays whose memory no other argument overlaps. That says nothing about other threads, and C
 * compilers take {@code restrict} to mean that nobody else changes the memory. So in a kernel that
 * synchronises its threads (barriers, atomics, warp operations), where one thread may read what
 * another wrote, only arrays the kernel never writes qualify.
 */
final class NoAliasParameters {

    private NoAliasParameters() {
    }

    /** The names of the parameters of {@code f} to declare {@code restrict}. */
    static Set<String> of(Function f, boolean tiles) {
        var names = f.attributes().stream().filter(a -> a.name().equals("noalias")).flatMap(a -> a.values().string("params").stream())
                .flatMap(text -> Arrays.stream(text.split(","))).map(String::trim).filter(t -> !t.isEmpty()).collect(Collectors.toSet());
        if (!names.isEmpty() && !tiles && synchronises(f)) {
            f.params().stream().filter(p -> !onlyRead(p)).forEach(p -> names.remove(p.name()));
        }
        return names;
    }

    /** {@code unsigned char *a} as {@code unsigned char *__restrict__ a}. */
    static String restrict(String declaration, String name, String qualifier) {
        return declaration.endsWith(name) ? declaration.substring(0, declaration.length() - name.length()) + qualifier + " " + name : declaration;
    }

    private static boolean synchronises(Function f) {
        return f.blocks().stream().flatMap(b -> b.insts().stream())
                .anyMatch(i -> i.opcode() instanceof Opcode.Intrinsic(var name)
                        && IntrinsicRegistry.lookup(name).map(d -> d.effects().contains(Effect.CONVERGENT) || d.effects().contains(Effect.SIDE_EFFECT)).orElse(true));
    }

    /** Whether every use of {@code pointer} is a plain load, directly or through an element address. */
    private static boolean onlyRead(Value pointer) {
        return pointer.users().stream().allMatch(user -> switch (user.opcode()) {
            case Opcode.Load l -> true;
            case Opcode.PointerIndex p -> user.operand(0) == pointer && onlyRead(user);
            case Opcode.PointerOffset p -> user.operand(0) == pointer && onlyRead(user);
            default -> false;
        });
    }
}
