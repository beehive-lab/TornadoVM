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

import java.util.LinkedHashSet;
import java.util.List;

import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;

/**
 * For a target whose kernels take only arrays and scalars: a parameter that wraps one array becomes
 * that array. These are the vector types ({@code Float4}), whose array holds the lanes, and the objects
 * the kernel reads nothing of but one array field, as is left of a vector collection, an image or a
 * matrix once its sizes are constants ({@link ValueSpecialisation}).
 */
public final class ArrayParameters {

    private ArrayParameters() {
    }

    public static void run(Function function) {
        for (var param : function.params()) {
            if (param.type() instanceof Type.VectorType vector) {
                unwrapVector(function, param, vector);
            } else if (param.type() instanceof Type.ObjectType) {
                unwrapObject(param);
            }
        }
    }

    private static void unwrapVector(Function function, BlockArg param, Type.VectorType vector) {
        var users = new LinkedHashSet<>(param.users());
        param.setType(new Type.ArrayType(vector.element()));
        var b = IrBuilder.insertingBefore(function.entry().insts().get(0));
        var first = b.constInt(Type.I32, 0);
        var value = b.arrayLoad(param, first, vector);
        value.setName(param.name());
        for (var user : users) {
            if (user.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.vector.store_param") && user.operand(0) == param) {
                // The kernel changed the vector: the host reads its lanes back.
                if (user.operand(1) != param) {
                    IrBuilder.insertingBefore(user).arrayStore(param, first, user.operand(1));
                }
                user.erase();
            } else {
                replace(user, param, value);
            }
        }
    }

    private static void replace(Inst user, Value old, Value value) {
        for (int i = 0; i < user.operandCount(); i++) {
            if (user.operand(i) == old) {
                user.setOperand(i, value);
            }
        }
        for (int s = 0; s < user.successors().size(); s++) {
            var passed = user.successors().get(s).args();
            if (passed.contains(old)) {
                user.setSuccessorArgs(s, passed.stream().map(v -> v == old ? value : v).toList());
            }
        }
    }

    private static void unwrapObject(BlockArg param) {
        var loads = List.copyOf(new LinkedHashSet<>(param.users()));
        boolean oneArray = !loads.isEmpty() && loads.stream().allMatch(u -> u.opcode() instanceof Opcode.FieldLoad && u.type() instanceof Type.ArrayType) //
                && loads.stream().map(u -> ((Opcode.FieldLoad) u.opcode()).field()).distinct().count() == 1;
        if (!oneArray) {
            return;
        }
        param.setType(loads.get(0).type());
        for (var load : loads) {
            load.replaceAllUsesWith(param);
            load.erase();
        }
    }
}
