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
package uk.ac.manchester.tornado.tc.ir.interp;

import java.util.Arrays;

import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Type;

/**
 * The interpreter's memory: separate byte blocks, one per array argument, allocation or table, so an
 * access outside a block is an error instead of a read of a neighbour. Data is little-endian.
 */
public final class Memory {

    private Memory() {
    }

    /**
     * One allocation: its bytes, address space and the element type it was created with (for a Java
     * array, its length is {@code bytes / size(element)}).
     */
    public static final class Block {
        private final String name;
        private final AddressSpace space;
        private final Type element;
        private final byte[] data;

        public Block(String name, AddressSpace space, Type element, int bytes) {
            this.name = name;
            this.space = space;
            this.element = element;
            this.data = new byte[bytes];
        }

        public String name() {
            return name;
        }

        public AddressSpace space() {
            return space;
        }

        public Type element() {
            return element;
        }

        public byte[] data() {
            return data;
        }

        /** Elements of {@link #element()} the block holds. */
        public long length() {
            return data.length / size(element);
        }

        public Block copy() {
            var copy = new Block(name, space, element, data.length);
            System.arraycopy(data, 0, copy.data, 0, data.length);
            return copy;
        }

        public long read(long offset, int bytes) {
            long v = 0;
            for (int i = bytes - 1; i >= 0; i--) {
                v = (v << 8) | (data[(int) offset + i] & 0xffL);
            }
            return v;
        }

        public void write(long offset, int bytes, long value) {
            for (int i = 0; i < bytes; i++) {
                data[(int) offset + i] = (byte) (value >>> (8 * i));
            }
        }

        @Override
        public String toString() {
            return name + "[" + space.text() + ", " + data.length + " bytes]";
        }

        boolean sameBytes(Block other) {
            return Arrays.equals(data, other.data);
        }
    }

    /** A pointer, or a Java array before ABI lowering: a block and a byte offset into it. */
    public record Ref(Block block, long offset) {
        @Override
        public String toString() {
            return block.name() + "+" + offset;
        }
    }

    /** Bytes one value of {@code type} takes in memory. */
    public static int size(Type type) {
        return switch (type) {
            case Type.IntType(var bits) -> bits <= 8 ? 1 : bits / 8;
            case Type.FloatType f -> f.bits() / 8;
            case Type.VectorType(var element, var length) -> size(element) * length;
            case Type.PointerType p -> 8;
            default -> throw new Interpreter.UnsupportedException("no memory size for " + type.text());
        };
    }
}
