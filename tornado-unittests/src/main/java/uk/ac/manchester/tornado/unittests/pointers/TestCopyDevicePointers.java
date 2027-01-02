/*
 * Copyright (c) 2025, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.unittests.pointers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.annotations.Parallel;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.api.types.arrays.ShortArray;
import uk.ac.manchester.tornado.unittests.common.TornadoTestBase;

/**
 * How to run?
 * <p>
 * <code>
 * tornado-test -pbc --threadInfo -V uk.ac.manchester.tornado.unittests.pointers.TestCopyDevicePointers
 * </code>
 * </p>
 */
public class TestCopyDevicePointers extends TornadoTestBase {

    public static void iterativeUpdate(FloatArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) + 1.0f);
        }
    }

    public static void iterativeUpdate2D(FloatArray array, int m, int n) {
        for (@Parallel int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                array.set(i * n + j, i);
            }
        }
    }

    public static void compute(FloatArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) * 2);
        }
    }

    public static void computeRow(FloatArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) + 0.1f);
        }
    }

    public static void iterativeUpdate2DDouble(DoubleArray array, int m, int n) {
        for (@Parallel int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                array.set(i * n + j, i * n + j);
            }
        }
    }

    public static void computeRowDouble(DoubleArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) + 0.5);
        }
    }

    public static void iterativeUpdate2DByte(ByteArray array, int m, int n) {
        for (@Parallel int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                array.set(i * n + j, (byte) ((i * n + j) % 100));
            }
        }
    }

    public static void computeRowByte(ByteArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, (byte) (array.get(i) + 1));
        }
    }

    public static void iterativeUpdate2DShort(ShortArray array, int m, int n) {
        for (@Parallel int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                array.set(i * n + j, (short) (i * n + j));
            }
        }
    }

    public static void computeRowShort(ShortArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, (short) (array.get(i) + 1));
        }
    }

    public static void iterativeUpdate2DLong(LongArray array, int m, int n) {
        for (@Parallel int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                array.set(i * n + j, (i * n + j) * 1000000007L);
            }
        }
    }

    public static void computeRowLong(LongArray array) {
        for (@Parallel int i = 0; i < array.getSize(); i++) {
            array.set(i, array.get(i) + 1);
        }
    }

    @Test
    public void testCopyDevicePointers() throws TornadoExecutionPlanException {
        final int size = 32;

        FloatArray srcArray = new FloatArray(size);
        srcArray.init(0.5f);

        // We will have a task graph which needs to be executed multiple times on the
        // hardware accelerator
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, srcArray) //
                .task("s0", TestCopyDevicePointers::iterativeUpdate, srcArray) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, srcArray);

        FloatArray destArray = new FloatArray(size);

        // Then we will have a second task-graph for which we will need to pass data from
        // another task-graph. The idea is to copy device pointers to avoid sync with the host
        // back and forth.
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, destArray)  //
                .task("s1", TestCopyDevicePointers::compute, destArray)  //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, destArray);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {

            // run for a few iterations the first task-graph within the execution plan
            for (int i = 0; i < 3; i++) {
                executionPlan.withGraph(0).execute();
            }

            // perform a copy using offset 0
            final int offset = 0;
            final int fromGraphIndex = 0;
            final int toGraphIndex = 1;

            /* Map the srcArray to the dstArray from offset 0. The srcArray is mapped from taskGraph 0 to
             * destArray in graph 1. The TornadoVM runtime maps destArray to srcArray directly on-device,
             * avoiding data transfers between host and device. This is a technique to implement double-buffer
             * across task-graphs. 
             */
            executionPlan.mapOnDeviceMemoryRegion(destArray, srcArray, offset, fromGraphIndex, toGraphIndex);

            // Execute the second graph with updated pointers
            executionPlan.withGraph(1).execute();

            // Check result
            IntStream.range(0, destArray.getSize()).forEach(i -> assertEquals(7.0f, destArray.get(i), 0.01f));
        }
    }

    @Test
    public void testCopyDevicePointersMatrix() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WebGPU needs a region of an array to start at a multiple of minStorageBufferOffsetAlignment");
        final int size = 32;

        FloatArray matrix = new FloatArray(size * size);

        // We will have a task graph which needs to be executed multiple times on the
        // hardware accelerator
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .task("s0", TestCopyDevicePointers::iterativeUpdate2D, matrix, size, size) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, matrix);

        FloatArray row = new FloatArray(size);

        // Then we will have a second task-graph for which we will need to pass data from
        // another task-graph. The idea is to copy device pointers to avoid sync with the host
        // back and forth.
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, row)   // Copy-In should be under demand
                .task("s1", TestCopyDevicePointers::computeRow, row) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {

            executionPlan.withGraph(0).execute();

            // Select the row to map
            int offset = 15 * size;

            // Select the origin task-graph
            int fromGraphIndex = 0;

            // Select the dest task-graph
            int toGraphIndex = 1;

            // Map a row from a matrix from Task Graph 0 to Task Graph 1 
            executionPlan.mapOnDeviceMemoryRegion(row, matrix, offset, fromGraphIndex, toGraphIndex);

            // Execute the second graph with updated pointers
            executionPlan.withGraph(1).execute();

            IntStream.range(0, row.getSize()).forEach(i -> assertEquals(15.1f, row.get(i), 0.01f));
        }
    }

    /**
     * Maps a row of a DoubleArray (8-byte elements): the row starts {@code offset * 8} bytes into the
     * source, and nothing before it is copied.
     */
    @Test
    public void testCopyDevicePointersMatrixDouble() throws TornadoExecutionPlanException {
        final int size = 32;

        DoubleArray matrix = new DoubleArray(size * size);
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .task("s0", TestCopyDevicePointers::iterativeUpdate2DDouble, matrix, size, size) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, matrix);

        DoubleArray row = new DoubleArray(size);
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, row) //
                .task("s1", TestCopyDevicePointers::computeRowDouble, row) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {
            executionPlan.withGraph(0).execute();
            final int offset = 15 * size;
            executionPlan.mapOnDeviceMemoryRegion(row, matrix, offset, 0, 1);
            executionPlan.withGraph(1).execute();

            for (int i = 0; i < size; i++) {
                assertEquals(offset + i + 0.5, row.get(i), 0.0, "element " + i);
            }
        }
    }

    /**
     * Maps a row of a ByteArray (1-byte elements).
     */
    @Test
    public void testCopyDevicePointersMatrixByte() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WebGPU needs a region of an array to start at a multiple of minStorageBufferOffsetAlignment");
        final int size = 32;

        ByteArray matrix = new ByteArray(size * size);
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .task("s0", TestCopyDevicePointers::iterativeUpdate2DByte, matrix, size, size) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, matrix);

        ByteArray row = new ByteArray(size);
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, row) //
                .task("s1", TestCopyDevicePointers::computeRowByte, row) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {
            executionPlan.withGraph(0).execute();
            final int offset = 15 * size;
            executionPlan.mapOnDeviceMemoryRegion(row, matrix, offset, 0, 1);
            executionPlan.withGraph(1).execute();

            for (int i = 0; i < size; i++) {
                assertEquals((byte) ((offset + i) % 100 + 1), row.get(i), "element " + i);
            }
        }
    }

    /**
     * Maps a row of a ShortArray (2-byte elements).
     */
    @Test
    public void testCopyDevicePointersMatrixShort() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.WEBGPU, "WebGPU needs a region of an array to start at a multiple of minStorageBufferOffsetAlignment");
        final int size = 32;

        ShortArray matrix = new ShortArray(size * size);
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .task("s0", TestCopyDevicePointers::iterativeUpdate2DShort, matrix, size, size) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, matrix);

        ShortArray row = new ShortArray(size);
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, row) //
                .task("s1", TestCopyDevicePointers::computeRowShort, row) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {
            executionPlan.withGraph(0).execute();
            final int offset = 15 * size;
            executionPlan.mapOnDeviceMemoryRegion(row, matrix, offset, 0, 1);
            executionPlan.withGraph(1).execute();

            for (int i = 0; i < size; i++) {
                assertEquals((short) (offset + i + 1), row.get(i), "element " + i);
            }
        }
    }

    /**
     * Maps a row of a LongArray (8-byte elements), the integer counterpart of the DoubleArray case.
     */
    @Test
    public void testCopyDevicePointersMatrixLong() throws TornadoExecutionPlanException {
        final int size = 32;

        LongArray matrix = new LongArray(size * size);
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .task("s0", TestCopyDevicePointers::iterativeUpdate2DLong, matrix, size, size) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, matrix);

        LongArray row = new LongArray(size);
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, row) //
                .task("s1", TestCopyDevicePointers::computeRowLong, row) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, row);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {
            executionPlan.withGraph(0).execute();
            final int offset = 15 * size;
            executionPlan.mapOnDeviceMemoryRegion(row, matrix, offset, 0, 1);
            executionPlan.withGraph(1).execute();

            for (int i = 0; i < size; i++) {
                assertEquals((offset + i) * 1000000007L + 1, row.get(i), "element " + i);
            }
        }
    }

    /**
     * Maps a multi-megabyte block of rows between two task-graphs and checks every element the kernel
     * saw. Without ordering the copy against the destination launch this failed on a Radeon 8060S under
     * Windows. On Linux it passes either way, because compiling the destination kernel in its first
     * execution leaves the copy time to finish, so there it checks the mapped data only.
     */
    @Test
    public void testCopyDevicePointersLargeRegion() throws TornadoExecutionPlanException {
        assertNotBackend(TornadoVMBackendType.OPENCL);
        assertNotBackend(TornadoVMBackendType.METAL);
        assertNotBackend(TornadoVMBackendType.CUDA);
        final int rows = 1024;
        final int columns = 4096;
        final int firstRow = 256;
        final int mappedRows = 512;

        FloatArray matrix = new FloatArray(rows * columns);
        TaskGraph taskGraph1 = new TaskGraph("s0") //
                .task("s0", TestCopyDevicePointers::iterativeUpdate2D, matrix, rows, columns) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, matrix);

        FloatArray block = new FloatArray(mappedRows * columns);
        TaskGraph taskGraph2 = new TaskGraph("s1") //
                .transferToDevice(DataTransferMode.UNDER_DEMAND, block) //
                .task("s1", TestCopyDevicePointers::computeRow, block) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, block);

        try (TornadoExecutionPlan executionPlan = new TornadoExecutionPlan(taskGraph1.snapshot(), taskGraph2.snapshot())) {
            executionPlan.withGraph(0).execute();
            executionPlan.mapOnDeviceMemoryRegion(block, matrix, firstRow * columns, 0, 1);
            executionPlan.withGraph(1).execute();

            for (int i = 0; i < block.getSize(); i++) {
                assertEquals(firstRow + i / columns + 0.1f, block.get(i), 0.01f, "element " + i);
            }
        }
    }
}
