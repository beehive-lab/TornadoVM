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
package uk.ac.manchester.tornado.tc.codegen.hlo;

import uk.ac.manchester.tornado.tc.ir.Type;

/** XLA element types, with the {@code PrimitiveType} number and the HLO text name. */
public enum HloType {
    PRED(1, "pred", 1), S8(2, "s8", 1), S16(3, "s16", 2), S32(4, "s32", 4), S64(5, "s64", 8), U8(6, "u8", 1), U16(7, "u16", 2), //
    F16(10, "f16", 2), F32(11, "f32", 4), BF16(16, "bf16", 2), F64(12, "f64", 8);

    final int number;
    final String text;
    private final int bytes;

    HloType(int number, String text, int bytes) {
        this.number = number;
        this.text = text;
        this.bytes = bytes;
    }

    /** Bytes one element takes in host and device memory. */
    public int bytes() {
        return bytes;
    }

    public String text() {
        return text;
    }

    public boolean isFloat() {
        return this == F16 || this == F32 || this == BF16 || this == F64;
    }

    boolean fits(long value) {
        return switch (this) {
            case PRED -> value == 0 || value == 1;
            case S8 -> value == (byte) value;
            case S16 -> value == (short) value;
            case S32 -> value == (int) value;
            default -> true;
        };
    }

    long wrap(long value) {
        return switch (this) {
            case PRED -> value & 1;
            case S8 -> (byte) value;
            case S16 -> (short) value;
            case S32 -> (int) value;
            default -> value;
        };
    }

    static HloType of(Type type) {
        return switch (type) {
            case Type.IntType(var bits) -> switch (bits) {
                case 1 -> PRED;
                case 8 -> S8;
                case 16 -> S16;
                case 32 -> S32;
                default -> S64;
            };
            case Type.FloatType(var kind) -> switch (kind) {
                case F16 -> F16;
                case BF16 -> BF16;
                case F32 -> F32;
                case F64 -> F64;
            };
            // The lanes of a vector are a dimension of its tensor.
            case Type.VectorType(var element, var lanes) -> of(element);
            default -> throw new HloEmitter.UnsupportedException("values of type " + type.text());
        };
    }
}
