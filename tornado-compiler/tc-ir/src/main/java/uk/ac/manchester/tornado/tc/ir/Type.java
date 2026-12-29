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
package uk.ac.manchester.tornado.tc.ir;

/**
 * Types of TC-SSA values. See {@code compiler-replacement/ir-specification.md} (section 1.2) in
 * mikepapadim/tornado-compiler-spec.
 *
 * <p>Scalar and vector types are target-independent. {@link ArrayType} and {@link ObjectType} are
 * Java-level types that exist only before TornadoVM ABI lowering; {@link PointerType} is the
 * post-ABI representation of memory.</p>
 */
public sealed interface Type {

    IntType I1 = new IntType(1);
    IntType I8 = new IntType(8);
    IntType I16 = new IntType(16);
    IntType I32 = new IntType(32);
    IntType I64 = new IntType(64);
    FloatType F16 = new FloatType(FloatType.Kind.F16);
    FloatType BF16 = new FloatType(FloatType.Kind.BF16);
    FloatType F32 = new FloatType(FloatType.Kind.F32);
    FloatType F64 = new FloatType(FloatType.Kind.F64);
    VoidType VOID = new VoidType();
    TokenType TOKEN = new TokenType();

    /** The textual form used by the printer and accepted by the parser. */
    String text();

    default boolean isInteger() {
        return this instanceof IntType;
    }

    default boolean isFloat() {
        return this instanceof FloatType;
    }

    /** Integer of {@code bits} width; {@code i1} is the boolean type. */
    record IntType(int bits) implements Type {
        public IntType {
            if (bits != 1 && bits != 8 && bits != 16 && bits != 32 && bits != 64) {
                throw new IllegalArgumentException("unsupported integer width: " + bits);
            }
        }

        @Override
        public String text() {
            return "i" + bits;
        }
    }

    /** IEEE 754 binary floating point, plus bfloat16. */
    record FloatType(Kind kind) implements Type {
        public enum Kind {
            F16("f16", 16), BF16("bf16", 16), F32("f32", 32), F64("f64", 64);

            final String text;
            final int bits;

            Kind(String text, int bits) {
                this.text = text;
                this.bits = bits;
            }
        }

        public int bits() {
            return kind.bits;
        }

        @Override
        public String text() {
            return kind.text;
        }
    }

    /** Fixed-length vector of a scalar element type, for TornadoVM vector types such as {@code Float4}. */
    record VectorType(Type element, int length) implements Type {
        public VectorType {
            if (!(element instanceof IntType || element instanceof FloatType)) {
                throw new IllegalArgumentException("vector element must be scalar: " + element.text());
            }
            if (length != 2 && length != 3 && length != 4 && length != 8 && length != 16) {
                throw new IllegalArgumentException("unsupported vector length: " + length);
            }
        }

        @Override
        public String text() {
            return "vec<" + length + " x " + element.text() + ">";
        }
    }

    /** Opaque pointer into one address space (post-ABI memory). */
    record PointerType(AddressSpace space) implements Type {
        @Override
        public String text() {
            return "ptr<" + space.text() + ">";
        }
    }

    /** A Java or TornadoVM native array before ABI lowering. */
    record ArrayType(Type element) implements Type {
        @Override
        public String text() {
            return "array<" + element.text() + ">";
        }
    }

    /** A Java object; only legal before TornadoVM lowering removes it. */
    record ObjectType(String className) implements Type {
        @Override
        public String text() {
            return "obj<" + className + ">";
        }
    }

    /**
     * An object reduced to its fields: an object of a Java value class (JEP 401), which has no identity
     * and final fields, or an object the kernel allocates that escape analysis has shown never leaves
     * it. Either is exactly the tuple of its field values. Only legal before the frontend splits every
     * such value into its fields, right after inlining. Fields keep the type Java computes with
     * ({@code i32} for sub-int fields of value classes; the memory width for allocated objects); a field
     * may itself be such a value.
     */
    record ValueType(String className, java.util.List<Field> fields) implements Type {

        /** A field of the object. */
        public record Field(String name, Type type) {
            public Field {
                if (!(type instanceof IntType || type instanceof FloatType || type instanceof VectorType || type instanceof ValueType)) {
                    throw new IllegalArgumentException("value-class field " + name + " must be a scalar, a vector or a value object: " + type.text());
                }
            }
        }

        public ValueType {
            fields = java.util.List.copyOf(fields);
        }

        /** The position of the field called {@code name}, or -1. */
        public int index(String name) {
            for (int i = 0; i < fields.size(); i++) {
                if (fields.get(i).name().equals(name)) {
                    return i;
                }
            }
            return -1;
        }

        @Override
        public String text() {
            var list = fields.stream().map(f -> f.name() + ": " + f.type().text()).collect(java.util.stream.Collectors.joining(", "));
            return "value<" + className + "{" + list + "}>";
        }
    }

    /**
     * A CUDA Tile value ({@code TileContext}): element type (a {@code DType} name such as
     * {@code F32} or {@code PRED}) and a static shape; {@code view} for a partition view, which
     * addresses tiles of that shape in memory instead of holding one.
     */
    record TileType(String dtype, java.util.List<Integer> shape, boolean view) implements Type {
        public TileType {
            shape = java.util.List.copyOf(shape);
        }

        @Override
        public String text() {
            var dims = shape.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
            return (view ? "tileview<" : "tile<") + dtype + (dims.isEmpty() ? "" : ", " + dims) + ">";
        }
    }

    /** Ordering-only result, for example of a barrier. */
    record TokenType() implements Type {
        @Override
        public String text() {
            return "token";
        }
    }

    /** The type of instructions that produce no value. */
    record VoidType() implements Type {
        @Override
        public String text() {
            return "void";
        }
    }
}
