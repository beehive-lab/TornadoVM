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
package uk.ac.manchester.tornado.unittests.arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.function.Function;
import java.util.function.LongFunction;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.DataRange;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.arrays.BFloat16Array;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.CharArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FP8Array;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.Int8Array;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.api.types.collections.VectorFloat;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * The layout of a native array: its segment holds the elements and nothing else, element 0 at byte 0,
 * on the host and on the device alike. Lengths are not stored with the data; a kernel still sees the
 * length of every array it is given, whole, wrapped, sliced, batched or consumed from another graph.
 *
 * <p>How to run:</p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.arrays.TestArrayLayout
 * </code>
 */
public class TestArrayLayout extends TornadoTestBase {

    /** Lengths around powers of two, where an off-by-one in a byte count shows. */
    private static final int[] SIZES = { 1, 31, 33, 1025 };

    /** Host allocations are aligned to at least this many bytes. */
    private static final long HOST_ALIGNMENT = 16;

    private record Type(String name, int elementBytes, LongFunction<TornadoNativeArray> allocate, Function<MemorySegment, TornadoNativeArray> wrap) {
    }

    private static final List<Type> TYPES = List.of( //
            new Type("ByteArray", 1, ByteArray::new, ByteArray::wrap), //
            new Type("Int8Array", 1, Int8Array::new, Int8Array::wrap), //
            new Type("FP8Array", 1, FP8Array::new, FP8Array::wrap), //
            new Type("CharArray", 2, CharArray::new, CharArray::wrap), //
            new Type("ShortArray", 2, ShortArray::new, ShortArray::wrap), //
            new Type("HalfFloatArray", 2, HalfFloatArray::new, HalfFloatArray::wrap), //
            new Type("BFloat16Array", 2, BFloat16Array::new, BFloat16Array::wrap), //
            new Type("IntArray", 4, IntArray::new, IntArray::wrap), //
            new Type("FloatArray", 4, FloatArray::new, FloatArray::wrap), //
            new Type("LongArray", 8, LongArray::new, LongArray::wrap), //
            new Type("DoubleArray", 8, DoubleArray::new, DoubleArray::wrap));

    public static void primitiveLengths(ByteArray b, ShortArray s, CharArray c, IntArray i, LongArray l, FloatArray f, DoubleArray d, LongArray out) {
        out.set(0, b.getSize());
        out.set(1, s.getSize());
        out.set(2, c.getSize());
        out.set(3, i.getSize());
        out.set(4, l.getSizeLong());
        out.set(5, f.getSize());
        out.set(6, d.getSizeLong());
        out.set(7, b.get(b.getSize() - 1));
        out.set(8, s.get(s.getSize() - 1));
        out.set(9, c.get(c.getSize() - 1));
        out.set(10, i.get(i.getSize() - 1));
        out.set(11, l.get(l.getSize() - 1));
        out.set(12, (long) f.get(f.getSize() - 1));
        out.set(13, (long) d.get(d.getSize() - 1));
    }

    public static void reducedPrecisionLengths(HalfFloatArray h, BFloat16Array bf, Int8Array i8, FP8Array f8, IntArray out) {
        out.set(0, h.getSize());
        out.set(1, bf.getSize());
        out.set(2, i8.getSize());
        out.set(3, f8.getSize());
        out.set(4, (int) h.get(h.getSize() - 1).getFloat32());
        out.set(5, bf.get(bf.getSize() - 1));
        out.set(6, i8.get(i8.getSize() - 1));
    }

    public static void lengthAndFirst(FloatArray a, FloatArray out) {
        out.set(0, a.getSize());
        out.set(1, a.get(0));
    }

    public static void lengthOf(FloatArray a, IntArray out) {
        out.set(0, a.getSize());
    }

    public static void lengthPerElement(FloatArray a, FloatArray out) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            out.set(i, a.getSize());
        }
    }

    public static void plusOne(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, a.get(i) + 1);
        }
    }

    public static void doubleBytes(ByteArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (byte) (a.get(i) * 2));
        }
    }

    public static void doubleShorts(ShortArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, (short) (a.get(i) * 2));
        }
    }

    public static void doubleInts(IntArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, a.get(i) * 2);
        }
    }

    public static void doubleLongs(LongArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, a.get(i) * 2);
        }
    }

    private static void execute(TaskGraph taskGraph) throws TornadoExecutionPlanException {
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
        }
    }

    /** The segment holds n elements, from an aligned address, and the length is not in it. */
    @Test
    public void testHostLayoutOfEveryType() {
        for (Type type : TYPES) {
            for (long n : new long[] { 0, 1, 7, 1025 }) {
                TornadoNativeArray array = type.allocate().apply(n);
                MemorySegment segment = array.getSegment();
                String what = type.name() + "(" + n + ")";
                assertEquals(n, array.getSizeLong(), what);
                assertEquals(type.elementBytes(), array.getElementSize(), what);
                assertEquals(n * type.elementBytes(), segment.byteSize(), what);
                assertEquals(n * type.elementBytes(), array.getNumBytesOfSegment(), what);
                if (n > 0) {
                    assertEquals(0, segment.address() % HOST_ALIGNMENT, what + " address");
                    // A fresh array is all zeros: nothing else shares its first bytes.
                    for (long b = 0; b < segment.byteSize(); b++) {
                        assertEquals(0, segment.get(ValueLayout.JAVA_BYTE, b), what + " byte " + b);
                    }
                }
            }
        }
    }

    /** Element 0 is byte 0 of the segment, element n-1 its last bytes. */
    @Test
    public void testElementZeroIsAtByteZero() {
        FloatArray f = new FloatArray(5);
        f.set(0, 1.5f);
        f.set(4, -2.0f);
        assertEquals(1.5f, f.getSegment().get(ValueLayout.JAVA_FLOAT_UNALIGNED, 0), 0.0f);
        assertEquals(-2.0f, f.getSegment().get(ValueLayout.JAVA_FLOAT_UNALIGNED, 16), 0.0f);

        LongArray l = new LongArray(3);
        l.set(0, 0x0102030405060708L);
        assertEquals(0x0102030405060708L, l.getSegment().get(ValueLayout.JAVA_LONG_UNALIGNED, 0));

        ByteArray b = new ByteArray(2);
        b.set(0, (byte) 7);
        assertEquals(7, b.getSegment().get(ValueLayout.JAVA_BYTE, 0));

        HalfFloatArray h = new HalfFloatArray(2);
        h.set(1, new HalfFloat(2.0f));
        assertEquals(h.get(1).getHalfFloatValue(), h.getSegment().get(ValueLayout.JAVA_SHORT_UNALIGNED, 2));
    }

    /** wrap() reads and writes the caller's memory in place, and writes nothing on its own. */
    @Test
    public void testWrapSharesStorageAndWritesNothing() {
        for (Type type : TYPES) {
            try (Arena arena = Arena.ofConfined()) {
                long bytes = 12L * type.elementBytes();
                MemorySegment memory = arena.allocate(bytes, type.elementBytes());
                for (long b = 0; b < bytes; b++) {
                    memory.set(ValueLayout.JAVA_BYTE, b, (byte) (b + 1));
                }
                TornadoNativeArray array = type.wrap().apply(memory);
                for (long b = 0; b < bytes; b++) {
                    assertEquals((byte) (b + 1), memory.get(ValueLayout.JAVA_BYTE, b), type.name() + " byte " + b + " changed by wrap");
                }
                assertEquals(12, array.getSize(), type.name());
                assertEquals(memory.address(), array.getSegment().address(), type.name());
                assertEquals(bytes, array.getSegment().byteSize(), type.name());

                array.getSegment().set(ValueLayout.JAVA_BYTE, 0, (byte) 99);
                assertEquals(99, memory.get(ValueLayout.JAVA_BYTE, 0), type.name() + " does not share storage");
            }
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment memory = arena.allocate(4L * Float.BYTES, Float.BYTES);
            memory.setAtIndex(ValueLayout.JAVA_FLOAT, 2, 3.25f);
            FloatArray array = FloatArray.wrap(memory);
            assertEquals(3.25f, array.get(2), 0.0f);
            array.set(3, 8.0f);
            assertEquals(8.0f, memory.getAtIndex(ValueLayout.JAVA_FLOAT, 3), 0.0f);
        }
    }

    @Test
    public void testWrapRejectsWhatItCannotUse() {
        assertThrows(NullPointerException.class, () -> FloatArray.wrap(null));
        // A heap segment has no address a device transfer can use.
        assertThrows(IllegalArgumentException.class, () -> FloatArray.wrap(MemorySegment.ofArray(new float[4])));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment memory = arena.allocate(64, 16);
            // Not a whole number of elements.
            assertThrows(IllegalArgumentException.class, () -> FloatArray.wrap(memory.asSlice(0, 10)));
            assertThrows(IllegalArgumentException.class, () -> LongArray.wrap(memory.asSlice(0, 12)));
            assertThrows(IllegalArgumentException.class, () -> ShortArray.wrap(memory.asSlice(0, 3)));
            // Not aligned to the element size.
            assertThrows(IllegalArgumentException.class, () -> FloatArray.wrap(memory.asSlice(2, 8)));
            assertThrows(IllegalArgumentException.class, () -> DoubleArray.wrap(memory.asSlice(4, 16)));
            assertThrows(IllegalArgumentException.class, () -> HalfFloatArray.wrap(memory.asSlice(1, 4)));
            // A byte array may start anywhere and have any length.
            assertEquals(5, ByteArray.wrap(memory.asSlice(1, 5)).getSize());
            // Empty is a valid array.
            assertEquals(0, IntArray.wrap(memory.asSlice(0, 0)).getSize());
        }
    }

    public static void addOne(FloatArray in, FloatArray out) {
        for (@Parallel int i = 0; i < in.getSize(); i++) {
            out.set(i, in.get(i) + 1.0f);
        }
    }

    public static void addOneInPlace(FloatArray a) {
        for (@Parallel int i = 0; i < a.getSize(); i++) {
            a.set(i, a.get(i) + 1.0f);
        }
    }

    private static MemorySegment readOnlyMapping(float value) throws IOException {
        Path file = Files.createTempFile("tornado-read-only", ".bin");
        try {
            ByteBuffer bytes = ByteBuffer.allocate(256 * Float.BYTES).order(ByteOrder.nativeOrder());
            while (bytes.hasRemaining()) {
                bytes.putFloat(value);
            }
            Files.write(file, bytes.array());
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
                return channel.map(FileChannel.MapMode.READ_ONLY, 0, 256 * Float.BYTES, Arena.ofAuto());
            }
        } finally {
            Files.delete(file);
        }
    }

    /** A kernel reads an array over a file mapped read-only. */
    @Test
    public void testReadOnlySegmentAsInput() throws Exception {
        FloatArray in = FloatArray.wrap(readOnlyMapping(2.0f));
        FloatArray out = new FloatArray(256);
        execute(new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", TestArrayLayout::addOne, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out));
        assertEquals(3.0f, out.get(0), 0.0f);
        assertEquals(3.0f, out.get(255), 0.0f);
    }

    /** A graph that would copy into a read-only array is refused when it is declared, in every mode. */
    @Test
    public void testReadOnlySegmentIsNotCopiedBack() throws Exception {
        MemorySegment memory = Arena.ofAuto().allocate(256L * Float.BYTES, 16);
        for (MemorySegment segment : List.of(readOnlyMapping(0.0f), memory.asReadOnly())) {
            FloatArray array = FloatArray.wrap(segment);
            for (int mode : new int[] { DataTransferMode.FIRST_EXECUTION, DataTransferMode.EVERY_EXECUTION, DataTransferMode.UNDER_DEMAND }) {
                TaskGraph graph = new TaskGraph("s0") //
                        .transferToDevice(DataTransferMode.EVERY_EXECUTION, array) //
                        .task("t0", TestArrayLayout::addOneInPlace, array);
                assertThrows(TornadoRuntimeException.class, () -> graph.transferToHost(mode, array));
                assertThrows(TornadoRuntimeException.class, () -> graph.transferToHost(mode, new VectorFloat(array)));
            }
        }
        assertEquals(0.0f, memory.getAtIndex(ValueLayout.JAVA_FLOAT, 0), 0.0f);
    }

    /**
     * An input can be copied back through the execution result, though the graph does not declare it
     * as an output: for a read-only array the copy itself is refused, whole or in part.
     */
    @Test
    public void testReadOnlyInputIsNotCopiedBackOnDemand() throws Exception {
        MemorySegment memory = Arena.ofAuto().allocate(256L * Float.BYTES, 16);
        for (MemorySegment segment : List.of(readOnlyMapping(0.0f), memory.asReadOnly())) {
            FloatArray array = FloatArray.wrap(segment);
            TaskGraph graph = new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.FIRST_EXECUTION, array) //
                    .task("t0", TestArrayLayout::addOneInPlace, array);
            try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
                TornadoExecutionResult result = plan.execute();
                assertThrows(TornadoRuntimeException.class, () -> result.transferToHost(array));
                assertThrows(TornadoRuntimeException.class, () -> result.transferToHost(new DataRange(array).withSize(16)));
            }
            assertEquals(0.0f, array.get(0), 0.0f);
        }
    }

    /** Every type, at lengths around powers of two: the kernel sees each length and the last element. */
    @Test
    public void testLengthsOnTheDevice() throws TornadoExecutionPlanException {
        for (int n : SIZES) {
            byte last = (byte) (n % 100 + 1);
            ByteArray b = new ByteArray(n);
            ShortArray s = new ShortArray(n + 1);
            CharArray c = new CharArray(n + 2);
            IntArray i = new IntArray(n + 3);
            LongArray l = new LongArray(n + 4);
            FloatArray f = new FloatArray(n + 5);
            DoubleArray d = new DoubleArray(n + 6);
            b.set(b.getSize() - 1, last);
            s.set(s.getSize() - 1, (short) (last + 1));
            c.set(c.getSize() - 1, (char) (last + 2));
            i.set(i.getSize() - 1, last + 3);
            l.set(l.getSize() - 1, last + 4);
            f.set(f.getSize() - 1, last + 5);
            d.set(d.getSize() - 1, last + 6);
            LongArray out = new LongArray(14);

            execute(new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, b, s, c, i, l, f, d) //
                    .task("t0", TestArrayLayout::primitiveLengths, b, s, c, i, l, f, d, out) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, out));

            for (int k = 0; k < 7; k++) {
                assertEquals(n + k, out.get(k), "length " + k + " for n=" + n);
                assertEquals(last + k, out.get(7 + k), "last element " + k + " for n=" + n);
            }
        }
    }

    @Test
    public void testReducedPrecisionLengthsOnTheDevice() throws TornadoExecutionPlanException {
        for (int n : SIZES) {
            HalfFloatArray h = new HalfFloatArray(n);
            BFloat16Array bf = new BFloat16Array(n + 1);
            Int8Array i8 = new Int8Array(n + 2);
            FP8Array f8 = new FP8Array(n + 3);
            h.set(h.getSize() - 1, new HalfFloat(12.0f));
            bf.set(bf.getSize() - 1, (short) 0x3f80);
            i8.set(i8.getSize() - 1, (byte) -5);
            IntArray out = new IntArray(7);

            execute(new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, h, bf, i8, f8) //
                    .task("t0", TestArrayLayout::reducedPrecisionLengths, h, bf, i8, f8, out) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, out));

            assertArrayEquals(new int[] { n, n + 1, n + 2, n + 3, 12, 0x3f80, -5 }, out.toHeapArray(), "n=" + n);
        }
    }

    /** An empty array is allocated, transferred and measured like any other. */
    @Test
    public void testZeroLengthArray() throws TornadoExecutionPlanException {
        FloatArray empty = new FloatArray(0);
        assertEquals(0, empty.getSize());
        assertEquals(0, empty.getSegment().byteSize());
        IntArray out = new IntArray(1);
        out.set(0, -1);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, empty) //
                .task("t0", TestArrayLayout::lengthOf, empty, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out, empty);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.execute();
            assertEquals(0, out.get(0));
            out.set(0, -1);
            executionPlan.execute();
        }
        assertEquals(0, out.get(0));
    }

    /** A wrapped array goes to the device and back through the caller's memory. */
    @Test
    public void testWrappedArrayOnTheDevice() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            final int n = 300;
            MemorySegment memory = arena.allocate((long) n * Float.BYTES, Float.BYTES);
            for (int k = 0; k < n; k++) {
                memory.setAtIndex(ValueLayout.JAVA_FLOAT, k, k);
            }
            FloatArray a = FloatArray.wrap(memory);
            FloatArray out = new FloatArray(n);

            TaskGraph taskGraph = new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a) //
                    .task("t0", TestArrayLayout::plusOne, a) //
                    .task("t1", TestArrayLayout::lengthPerElement, a, out) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, a, out);
            execute(taskGraph);

            for (int k = 0; k < n; k++) {
                assertEquals(k + 1, memory.getAtIndex(ValueLayout.JAVA_FLOAT, k), 0.0f, "element " + k);
                assertEquals(n, out.get(k), 0.0f, "length seen at " + k);
            }
        }
    }

    /** A slice is an array of its own: its length and its first element. */
    @Test
    public void testSliceOnTheDevice() throws TornadoExecutionPlanException {
        FloatArray whole = new FloatArray(100);
        for (int k = 0; k < whole.getSize(); k++) {
            whole.set(k, k);
        }
        FloatArray slice = whole.slice(10, 25);
        FloatArray sliceOfSlice = slice.slice(5, 3);
        FloatArray out = new FloatArray(2);
        FloatArray out2 = new FloatArray(2);

        execute(new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, slice, sliceOfSlice) //
                .task("t0", TestArrayLayout::lengthAndFirst, slice, out) //
                .task("t1", TestArrayLayout::lengthAndFirst, sliceOfSlice, out2) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out, out2));

        assertArrayEquals(new float[] { 25, 10 }, out.toHeapArray(), 0.0f);
        assertArrayEquals(new float[] { 3, 15 }, out2.toHeapArray(), 0.0f);
    }

    /**
     * Partial copies back at a zero and a non-zero offset, for element sizes 1, 2, 4 and 8: the range
     * is counted in elements from element 0, so the elements outside it keep their host values.
     */
    @Test
    public void testPartialTransfersForEachElementSize() throws TornadoExecutionPlanException {
        final int n = 64;
        ByteArray b = new ByteArray(n);
        ShortArray s = new ShortArray(n);
        IntArray i = new IntArray(n);
        LongArray l = new LongArray(n);
        for (int k = 0; k < n; k++) {
            b.set(k, (byte) k);
            s.set(k, (short) k);
            i.set(k, k);
            l.set(k, k);
        }
        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, b, s, i, l) //
                .task("b", TestArrayLayout::doubleBytes, b) //
                .task("s", TestArrayLayout::doubleShorts, s) //
                .task("i", TestArrayLayout::doubleInts, i) //
                .task("l", TestArrayLayout::doubleLongs, l) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, b, s, i, l);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            TornadoExecutionResult result = executionPlan.execute();
            for (TornadoNativeArray array : new TornadoNativeArray[] { b, s, i, l }) {
                result.transferToHost(new DataRange(array).withOffset(0).withSize(4));
                result.transferToHost(new DataRange(array).withOffset(37).withSize(5));
            }
        }
        for (int k = 0; k < n; k++) {
            boolean copied = k < 4 || (k >= 37 && k < 42);
            long expected = copied ? 2L * k : k;
            assertEquals((byte) expected, b.get(k), "byte " + k);
            assertEquals((short) expected, s.get(k), "short " + k);
            assertEquals(expected, i.get(k), "int " + k);
            assertEquals(expected, l.get(k), "long " + k);
        }
    }

    /** In a batch, each chunk is the array the kernel sees: its length is the chunk's, the last one shorter. */
    @Test
    public void testBatchChunkLength() throws TornadoExecutionPlanException {
        final int n = 1 << 20; // 4 MiB of floats
        final int chunk = 1_000_000 / Float.BYTES; // batches of "1MB", which is 10^6 bytes
        FloatArray a = new FloatArray(n);
        FloatArray out = new FloatArray(n);

        TaskGraph taskGraph = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestArrayLayout::lengthPerElement, a, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
            executionPlan.withBatch("1MB").execute();
        }
        for (int k = 0; k < n; k++) {
            int start = k / chunk * chunk;
            assertEquals(Math.min(chunk, n - start), out.get(k), 0.0f, "element " + k);
        }
    }

    /** A buffer one graph leaves on the device and another consumes keeps its length and data. */
    @Test
    public void testPersistedBufferLength() throws TornadoExecutionPlanException {
        final int n = 777;
        FloatArray a = new FloatArray(n);
        for (int k = 0; k < n; k++) {
            a.set(k, k);
        }
        FloatArray out = new FloatArray(n);

        TaskGraph producer = new TaskGraph("producer") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, a) //
                .task("t0", TestArrayLayout::plusOne, a) //
                .persistOnDevice(a);
        TaskGraph consumer = new TaskGraph("consumer") //
                .consumeFromDevice("producer", a) //
                .task("t0", TestArrayLayout::lengthPerElement, a, out) //
                .task("t1", TestArrayLayout::plusOne, a) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, a, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(producer.snapshot(), consumer.snapshot())) {
            executionPlan.withGraph(0).execute();
            executionPlan.withGraph(1).execute();
        }
        for (int k = 0; k < n; k++) {
            assertEquals(n, out.get(k), 0.0f, "length seen at " + k);
            assertEquals(k + 2, a.get(k), 0.0f, "element " + k);
        }
    }
}
