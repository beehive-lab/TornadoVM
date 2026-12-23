/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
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
package uk.ac.manchester.tornado.runtime.tasks;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;

/**
 * The tasks of a task-graph in the order they were added, in the encoding of {@link TornadoGraphBitcodes}. The
 * TornadoVM bytecode is generated from it.
 */
final class RecordedTasks {

    private static final int INITIAL_CAPACITY = 8192;

    private byte[] code;
    private ByteBuffer buffer;

    RecordedTasks() {
        this(new byte[INITIAL_CAPACITY]);
    }

    private RecordedTasks(byte[] code) {
        this(code, ByteBuffer.wrap(code).order(ByteOrder.LITTLE_ENDIAN));
    }

    private RecordedTasks(byte[] code, ByteBuffer buffer) {
        this.code = code;
        this.buffer = buffer;
    }

    /** The recording an immutable task-graph keeps. It shares this one's storage. */
    RecordedTasks snapshot() {
        return new RecordedTasks(code, buffer);
    }

    /** Starts a task; its {@code numArgs} arguments and {@link #launch()} follow. */
    void beginTask(int globalTaskId, int taskIndex, int numArgs) {
        ensureCapacity(numArgs);
        buffer.put(TornadoGraphBitcodes.CONTEXT.index());
        buffer.putInt(globalTaskId);
        buffer.putInt(taskIndex);
        buffer.put(TornadoGraphBitcodes.ARG_LIST.index());
        buffer.putInt(numArgs);
    }

    void loadPrimitive(int index) {
        buffer.put(TornadoGraphBitcodes.LOAD_PRIM.index());
        buffer.putInt(index);
    }

    void loadReference(int index) {
        buffer.put(TornadoGraphBitcodes.LOAD_REF.index());
        buffer.putInt(index);
    }

    void launch() {
        buffer.put(TornadoGraphBitcodes.LAUNCH.index());
    }

    /** A buffer over the recorded tasks, positioned at the first one. */
    ByteBuffer toRead() {
        return ByteBuffer.wrap(code).order(ByteOrder.LITTLE_ENDIAN).limit(buffer.position());
    }

    /**
     * Makes room in the high-level graph description for one more task with {@code numArgs}
     * arguments (CONTEXT, ARG_LIST, one load per argument and LAUNCH), doubling the buffer when it
     * is full so that graphs with many tasks can be recorded.
     */
    private void ensureCapacity(int numArgs) {
        final int needed = 1 + 2 * Integer.BYTES + 1 + Integer.BYTES + numArgs * (1 + Integer.BYTES) + 1;
        if (buffer.remaining() < needed) {
            final int position = buffer.position();
            code = Arrays.copyOf(code, Math.max(2 * code.length, position + needed));
            buffer = ByteBuffer.wrap(code);
            buffer.order(ByteOrder.LITTLE_ENDIAN);
            buffer.position(position);
        }
    }

    void dump() {
        final int width = 16;
        System.out.printf("code  : capacity = %s, in use = %s %n", RuntimeUtilities.humanReadableByteCount(buffer.capacity(), true), RuntimeUtilities.humanReadableByteCount(buffer.position(),
                true));
        for (int i = 0; i < buffer.position(); i += width) {
            System.out.printf("[0x%04x]: ", i);
            for (int j = 0; j < Math.min(buffer.capacity() - i, width); j++) {
                if (j % 2 == 0) {
                    System.out.print(" ");
                }
                if (j < buffer.position() - i) {
                    System.out.printf("%02x", buffer.get(i + j));
                } else {
                    System.out.print("..");
                }
            }
            System.out.println();
        }
    }
}
