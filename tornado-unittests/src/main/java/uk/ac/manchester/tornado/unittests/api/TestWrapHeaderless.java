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
package uk.ac.manchester.tornado.unittests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.DataRange;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.ImmutableTaskGraph;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task3;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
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
import uk.ac.manchester.tornado.unittests.batches.TestBatches;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * Arrays created by {@code wrap()}: native host memory with no TornadoVM header in front of the elements.
 *
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado-test -V uk.ac.manchester.tornado.unittests.api.TestWrapHeaderless
 * </code>
 */
public class TestWrapHeaderless extends TornadoTestBase {

    private static final int SIZE = 1024;
    private static final int LOCAL_SIZE = 64;

    public static void vectorAdd(KernelContext context, FloatArray a, FloatArray b, FloatArray c) {
        int i = context.globalIdx;
        if (i < c.getSize()) {
            c.set(i, a.get(i) + b.get(i));
        }
    }

    public static void lengthOf(KernelContext context, IntArray in, IntArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, in.getSize());
        }
    }

    public static void copyBytes(KernelContext context, ByteArray in, ByteArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, (byte) (in.get(i) + 1));
        }
    }

    public static void copyChars(KernelContext context, CharArray in, CharArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, (char) (in.get(i) + 1));
        }
    }

    public static void copyShorts(KernelContext context, ShortArray in, ShortArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, (short) (in.get(i) + 1));
        }
    }

    public static void copyInts(KernelContext context, IntArray in, IntArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, in.get(i) + 1);
        }
    }

    public static void copyLongs(KernelContext context, LongArray in, LongArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, in.get(i) + 1L);
        }
    }

    public static void copyFloats(KernelContext context, FloatArray in, FloatArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, in.get(i) + 1.0f);
        }
    }

    public static void copyDoubles(KernelContext context, DoubleArray in, DoubleArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, in.get(i) + 1.0);
        }
    }

    public static void copyHalfFloats(KernelContext context, HalfFloatArray in, HalfFloatArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, HalfFloat.add(in.get(i), new HalfFloat(1.0f)));
        }
    }

    public static void copyInt8s(KernelContext context, Int8Array in, Int8Array out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, (byte) (in.get(i) + 1));
        }
    }

    public static void copyFP8s(KernelContext context, FP8Array in, FP8Array out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, (byte) (in.get(i) + 1));
        }
    }

    public static void copyBFloat16s(KernelContext context, BFloat16Array in, BFloat16Array out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, (short) (in.get(i) + 1));
        }
    }

    public static void addOne(KernelContext context, FloatArray in, FloatArray out) {
        int i = context.globalIdx;
        if (i < out.getSize()) {
            out.set(i, in.get(i) + 1.0f);
        }
    }

    private static MemorySegment floats(Arena arena, int n, float start) {
        MemorySegment segment = arena.allocate(ValueLayout.JAVA_FLOAT, n);
        for (int i = 0; i < n; i++) {
            segment.setAtIndex(ValueLayout.JAVA_FLOAT, i, start + i);
        }
        return segment;
    }

    private static GridScheduler grid(String taskName, int size) {
        WorkerGrid worker = new WorkerGrid1D(size);
        worker.setLocalWork(LOCAL_SIZE, 1, 1);
        return new GridScheduler(taskName, worker);
    }

    @Test
    public void testHostAccessGoesToWrappedMemory() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment data = floats(arena, 16, 1.0f);
            FloatArray array = FloatArray.wrap(data);

            assertTrue(array.isHostHeaderless());
            assertEquals(16, array.getSize());
            assertEquals(16L * Float.BYTES, array.getNumBytesOfSegment());
            assertEquals(16L * Float.BYTES + TornadoNativeArray.ARRAY_HEADER, array.getNumBytesOfSegmentWithHeader());
            assertEquals(data.address(), array.getSegment().address());
            assertEquals(3.0f, array.get(2), 0.0f);

            array.set(5, 42.0f);
            assertEquals(42.0f, data.getAtIndex(ValueLayout.JAVA_FLOAT, 5), 0.0f);

            // The wrapped memory starts with data, not a header: the first element is untouched.
            assertEquals(1.0f, data.getAtIndex(ValueLayout.JAVA_FLOAT, 0), 0.0f);
            assertEquals(16L, array.getHostHeader().get(ValueLayout.JAVA_LONG, 0));
            assertEquals(TornadoNativeArray.ARRAY_HEADER, array.getHostHeader().byteSize());

            assertThrows(UnsupportedOperationException.class, array::getSegmentWithHeader);
        }
    }

    @Test
    public void testOrdinaryArraysAreNotHeaderless() {
        FloatArray array = new FloatArray(8);
        assertFalse(array.isHostHeaderless());
        assertThrows(IllegalStateException.class, array::getHostHeader);
    }

    @Test
    public void testSliceOfWrappedArray() {
        try (Arena arena = Arena.ofConfined()) {
            FloatArray array = FloatArray.wrap(floats(arena, 16, 0.0f));
            FloatArray slice = array.slice(4, 3);
            assertFalse(slice.isHostHeaderless());
            assertEquals(3, slice.getSize());
            assertEquals(4.0f, slice.get(0), 0.0f);
            assertEquals(6.0f, slice.get(2), 0.0f);
        }
    }

    @Test
    public void testRejectsMemoryThatCannotBeWrapped() {
        assertThrows(IllegalArgumentException.class, () -> FloatArray.wrap(MemorySegment.ofArray(new float[4])));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment bytes = arena.allocate(4 * Float.BYTES + 1, Float.BYTES);
            assertThrows(IllegalArgumentException.class, () -> FloatArray.wrap(bytes));
            assertThrows(IllegalArgumentException.class, () -> FloatArray.wrap(bytes.asSlice(1, 4 * Float.BYTES)));
            assertThrows(IllegalArgumentException.class, () -> DoubleArray.wrap(arena.allocate(12, 8)));
        }
    }

    @Test
    public void testKernelOnWrappedArrays() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment aData = floats(arena, SIZE, 0.0f);
            MemorySegment bData = floats(arena, SIZE, 100.0f);
            MemorySegment cData = arena.allocate(ValueLayout.JAVA_FLOAT, SIZE);
            FloatArray a = FloatArray.wrap(aData);
            FloatArray b = FloatArray.wrap(bData);
            FloatArray c = FloatArray.wrap(cData);

            TaskGraph taskGraph = new TaskGraph("s0") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                    .task("t0", TestWrapHeaderless::vectorAdd, new KernelContext(), a, b, c) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

            ImmutableTaskGraph immutableTaskGraph = taskGraph.snapshot();
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(immutableTaskGraph)) {
                executionPlan.withGridScheduler(grid("s0.t0", SIZE)).execute();
                for (int i = 0; i < SIZE; i++) {
                    assertEquals(100.0f + 2 * i, cData.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.001f);
                }

                // A second execution sends the updated host data again.
                for (int i = 0; i < SIZE; i++) {
                    aData.setAtIndex(ValueLayout.JAVA_FLOAT, i, 1.0f);
                }
                executionPlan.withGridScheduler(grid("s0.t0", SIZE)).execute();
                for (int i = 0; i < SIZE; i++) {
                    assertEquals(101.0f + i, cData.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.001f);
                }
            }
        }
    }

    @Test
    public void testWrappedAndOrdinaryArraysTogether() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            FloatArray a = FloatArray.wrap(floats(arena, SIZE, 0.0f));
            FloatArray b = new FloatArray(SIZE);
            b.init(5.0f);
            FloatArray c = new FloatArray(SIZE);

            TaskGraph taskGraph = new TaskGraph("s1") //
                    .transferToDevice(DataTransferMode.EVERY_EXECUTION, a, b) //
                    .task("t0", TestWrapHeaderless::vectorAdd, new KernelContext(), a, b, c) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                executionPlan.withGridScheduler(grid("s1.t0", SIZE)).execute();
            }
            for (int i = 0; i < SIZE; i++) {
                assertEquals(5.0f + i, c.get(i), 0.001f);
            }
        }
    }

    @Test
    public void testReadOnlyWrappedInput() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            FloatArray a = FloatArray.wrap(floats(arena, SIZE, 0.0f).asReadOnly());
            FloatArray b = FloatArray.wrap(floats(arena, SIZE, 0.0f).asReadOnly());
            FloatArray c = new FloatArray(SIZE);

            TaskGraph taskGraph = new TaskGraph("s2") //
                    .transferToDevice(DataTransferMode.FIRST_EXECUTION, a, b) //
                    .task("t0", TestWrapHeaderless::vectorAdd, new KernelContext(), a, b, c) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, c);

            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                executionPlan.withGridScheduler(grid("s2.t0", SIZE)).execute();
            }
            for (int i = 0; i < SIZE; i++) {
                assertEquals(2.0f * i, c.get(i), 0.001f);
            }
        }
    }

    @Test
    public void testKernelReadsLengthOfWrappedArray() throws TornadoExecutionPlanException {
        final int inputLength = 777;
        try (Arena arena = Arena.ofConfined()) {
            IntArray in = IntArray.wrap(arena.allocate(ValueLayout.JAVA_INT, inputLength));
            IntArray out = new IntArray(SIZE);

            TaskGraph taskGraph = new TaskGraph("s3") //
                    .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                    .task("t0", TestWrapHeaderless::lengthOf, new KernelContext(), in, out) //
                    .transferToHost(DataTransferMode.EVERY_EXECUTION, out);

            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                executionPlan.withGridScheduler(grid("s3.t0", SIZE)).execute();
            }
            for (int i = 0; i < SIZE; i++) {
                assertEquals(inputLength, out.get(i));
            }
        }
    }

    /** Number of elements in the per-type tests: not a multiple of the work-group size, so the bounds check matters. */
    private static final int TYPE_SIZE = 1000;

    /**
     * Fills {@code TYPE_SIZE} elements of {@code layout} with the bytes {@code i % 100}, wraps them as input and a
     * second region as output, runs {@code kernel} and returns the output memory.
     */
    private static <T extends TornadoNativeArray> MemorySegment runCopy(Arena arena, String name, ValueLayout layout, Function<MemorySegment, T> wrap, Task3<KernelContext, T, T> kernel)
            throws TornadoExecutionPlanException {
        MemorySegment inData = arena.allocate(layout.byteSize() * TYPE_SIZE, layout.byteAlignment());
        for (int i = 0; i < TYPE_SIZE; i++) {
            inData.set(ValueLayout.JAVA_BYTE, i * layout.byteSize(), (byte) (i % 100));
        }
        MemorySegment outData = arena.allocate(layout.byteSize() * TYPE_SIZE, layout.byteAlignment());
        T in = wrap.apply(inData);
        T out = wrap.apply(outData);
        assertEquals(TYPE_SIZE, in.getSize());

        TaskGraph taskGraph = new TaskGraph(name) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", kernel, new KernelContext(), in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(grid(name + ".t0", 1024)).execute();
        }
        return outData;
    }

    @Test
    public void testEveryIntegerTypeOnDevice() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment bytes = runCopy(arena, "wByte", ValueLayout.JAVA_BYTE, ByteArray::wrap, TestWrapHeaderless::copyBytes);
            MemorySegment chars = runCopy(arena, "wChar", ValueLayout.JAVA_CHAR, CharArray::wrap, TestWrapHeaderless::copyChars);
            MemorySegment shorts = runCopy(arena, "wShort", ValueLayout.JAVA_SHORT, ShortArray::wrap, TestWrapHeaderless::copyShorts);
            MemorySegment ints = runCopy(arena, "wInt", ValueLayout.JAVA_INT, IntArray::wrap, TestWrapHeaderless::copyInts);
            MemorySegment longs = runCopy(arena, "wLong", ValueLayout.JAVA_LONG, LongArray::wrap, TestWrapHeaderless::copyLongs);
            MemorySegment int8s = runCopy(arena, "wInt8", ValueLayout.JAVA_BYTE, Int8Array::wrap, TestWrapHeaderless::copyInt8s);
            MemorySegment fp8s = runCopy(arena, "wFP8", ValueLayout.JAVA_BYTE, FP8Array::wrap, TestWrapHeaderless::copyFP8s);
            MemorySegment bf16s = runCopy(arena, "wBF16", ValueLayout.JAVA_SHORT, BFloat16Array::wrap, TestWrapHeaderless::copyBFloat16s);
            for (int i = 0; i < TYPE_SIZE; i++) {
                int expected = i % 100 + 1;
                assertEquals(expected, bytes.getAtIndex(ValueLayout.JAVA_BYTE, i), "byte " + i);
                assertEquals(expected, chars.getAtIndex(ValueLayout.JAVA_CHAR, i), "char " + i);
                assertEquals(expected, shorts.getAtIndex(ValueLayout.JAVA_SHORT, i), "short " + i);
                assertEquals(expected, ints.getAtIndex(ValueLayout.JAVA_INT, i), "int " + i);
                assertEquals(expected, longs.getAtIndex(ValueLayout.JAVA_LONG, i), "long " + i);
                assertEquals(expected, int8s.getAtIndex(ValueLayout.JAVA_BYTE, i), "int8 " + i);
                assertEquals(expected, fp8s.getAtIndex(ValueLayout.JAVA_BYTE, i), "fp8 " + i);
                assertEquals(expected, bf16s.getAtIndex(ValueLayout.JAVA_SHORT, i), "bfloat16 " + i);
            }
        }
    }

    @Test
    public void testFloatAndHalfFloatOnDevice() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment floatOut = runCopy(arena, "wFloat", ValueLayout.JAVA_FLOAT, data -> {
                for (int i = 0; i < TYPE_SIZE; i++) {
                    data.setAtIndex(ValueLayout.JAVA_FLOAT, i, i);
                }
                return FloatArray.wrap(data);
            }, TestWrapHeaderless::copyFloats);
            MemorySegment halfOut = runCopy(arena, "wHalf", ValueLayout.JAVA_SHORT, data -> {
                for (int i = 0; i < TYPE_SIZE; i++) {
                    data.setAtIndex(ValueLayout.JAVA_SHORT, i, Float.floatToFloat16(i % 64));
                }
                return HalfFloatArray.wrap(data);
            }, TestWrapHeaderless::copyHalfFloats);
            for (int i = 0; i < TYPE_SIZE; i++) {
                assertEquals(i + 1.0f, floatOut.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.0f, "float " + i);
                assertEquals(i % 64 + 1.0f, Float.float16ToFloat(halfOut.getAtIndex(ValueLayout.JAVA_SHORT, i)), 0.0f, "half " + i);
            }
        }
    }

    @Test
    public void testDoubleOnDevice() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment doubleOut = runCopy(arena, "wDouble", ValueLayout.JAVA_DOUBLE, data -> {
                for (int i = 0; i < TYPE_SIZE; i++) {
                    data.setAtIndex(ValueLayout.JAVA_DOUBLE, i, i * 0.5);
                }
                return DoubleArray.wrap(data);
            }, TestWrapHeaderless::copyDoubles);
            for (int i = 0; i < TYPE_SIZE; i++) {
                assertEquals(i * 0.5 + 1.0, doubleOut.getAtIndex(ValueLayout.JAVA_DOUBLE, i), 0.0, "double " + i);
            }
        }
    }

    @Test
    public void testPartialCopyBackIntoWrappedArray() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outData = arena.allocate(ValueLayout.JAVA_FLOAT, SIZE);
            FloatArray in = FloatArray.wrap(floats(arena, SIZE, 0.0f));
            FloatArray out = FloatArray.wrap(outData);

            TaskGraph taskGraph = new TaskGraph("wPart") //
                    .transferToDevice(DataTransferMode.FIRST_EXECUTION, in) //
                    .task("t0", TestWrapHeaderless::addOne, new KernelContext(), in, out) //
                    .transferToHost(DataTransferMode.UNDER_DEMAND, out);
            try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
                TornadoExecutionResult result = executionPlan.withGridScheduler(grid("wPart.t0", SIZE)).execute();
                DataRange range = new DataRange(out);
                result.transferToHost(range.withOffset(SIZE / 4).withSize(SIZE / 4));
            }
            for (int i = 0; i < SIZE; i++) {
                float expected = (i >= SIZE / 4 && i < SIZE / 2) ? i + 1.0f : 0.0f;
                assertEquals(expected, outData.getAtIndex(ValueLayout.JAVA_FLOAT, i), 0.0f, "element " + i);
            }
        }
    }

    @Test
    public void testBatchedOrdinaryArrays() throws TornadoExecutionPlanException {
        runBatched(new FloatArray(BATCH_ELEMENTS * 4), new FloatArray(BATCH_ELEMENTS * 4), "bOrd");
    }

    @Test
    public void testBatchedWrappedArrays() throws TornadoExecutionPlanException {
        try (Arena arena = Arena.ofConfined()) {
            runBatched(FloatArray.wrap(arena.allocate(ValueLayout.JAVA_FLOAT, BATCH_ELEMENTS * 4)), FloatArray.wrap(arena.allocate(ValueLayout.JAVA_FLOAT, BATCH_ELEMENTS * 4)), "bWrap");
        }
    }

    /** Elements in one 1 MB batch of floats. */
    private static final int BATCH_ELEMENTS = 1024 * 1024 / Float.BYTES;

    /**
     * Four batches of {@link #BATCH_ELEMENTS} elements each. Batching splits the iteration space of the existing
     * {@link TestBatches#compute(FloatArray, FloatArray)} kernel; a {@link GridScheduler} is not supported together
     * with {@code withBatch}, for ordinary arrays too.
     */
    private static void runBatched(FloatArray in, FloatArray out, String name) throws TornadoExecutionPlanException {
        for (int i = 0; i < in.getSize(); i++) {
            in.set(i, i);
        }
        TaskGraph taskGraph = new TaskGraph(name) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", TestBatches::compute, in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withBatch("1MB").execute();
        }
        for (int i = 0; i < out.getSize(); i++) {
            assertEquals(i + 100.0f, out.get(i), 0.0f, "element " + i);
        }
    }

    @Test
    public void testClosedArenaIsRejected() throws TornadoExecutionPlanException {
        Arena arena = Arena.ofShared();
        FloatArray in = FloatArray.wrap(floats(arena, SIZE, 0.0f));
        FloatArray out = new FloatArray(SIZE);
        TaskGraph taskGraph = new TaskGraph("wClosed") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, in) //
                .task("t0", TestWrapHeaderless::addOne, new KernelContext(), in, out) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, out);
        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph.snapshot())) {
            executionPlan.withGridScheduler(grid("wClosed.t0", SIZE)).execute();
            assertEquals(SIZE, out.get(SIZE - 1), 0.0f);
            arena.close();
            assertThrows(RuntimeException.class, executionPlan::execute);
        }
    }

    @Test
    public void testHostHeaderIsReadOnly() {
        try (Arena arena = Arena.ofConfined()) {
            FloatArray array = FloatArray.wrap(floats(arena, 4, 0.0f));
            assertThrows(IllegalArgumentException.class, () -> array.getHostHeader().set(ValueLayout.JAVA_LONG, 0, 1L << 20));
            assertEquals(4L, array.getHostHeader().get(ValueLayout.JAVA_LONG, 0));
        }
    }

    @Test
    public void testHalfFloatInWrappedByteArrayAtOddAddress() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment data = arena.allocate(65, 2).asSlice(1, 64);
            ByteArray bytes = ByteArray.wrap(data);
            bytes.setHalfFloat(2, new HalfFloat(3.5f));
            assertEquals(3.5f, bytes.getHalfFloat(2).getFloat32(), 0.0f);
            assertEquals(Float.floatToFloat16(3.5f), data.get(ValueLayout.JAVA_SHORT_UNALIGNED, 2));
        }
    }
}
