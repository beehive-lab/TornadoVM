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
package uk.ac.manchester.tornado.matrix;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.matrix.SparseMatrixUtils.CSRMatrix;

public class SparseMatrixUtilsTest {

    private static final String GENERAL = "%%MatrixMarket matrix coordinate real general\n";

    private static CSRMatrix<FloatArray> load(String text) {
        return SparseMatrixUtils.loadMatrixF(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void testEmptyRows() {
        // Rows 0, 2, 3 and 4 have no elements.
        var matrix = load(GENERAL + "% a comment\n5 5 2\n2 3 1.5\n2 1 2.5\n");
        assertArrayEquals(new int[] { 0, 0, 2, 2, 2, 2 }, matrix.rows.toHeapArray());
        assertArrayEquals(new int[] { 0, 2 }, matrix.cols.toHeapArray());
        assertArrayEquals(new float[] { 2.5f, 1.5f }, matrix.vals.toHeapArray());
    }

    @Test
    public void testSymmetric() {
        var matrix = load("%%MatrixMarket matrix coordinate real symmetric\n2 2 2\n1 1 1\n2 1 7\n");
        assertEquals(3, matrix.n);
        assertArrayEquals(new int[] { 0, 2, 3 }, matrix.rows.toHeapArray());
        assertArrayEquals(new int[] { 0, 1, 0 }, matrix.cols.toHeapArray());
        assertArrayEquals(new float[] { 1, 7, 7 }, matrix.vals.toHeapArray());
    }

    @Test
    public void testPaddedColumns() {
        assertEquals(1, load(GENERAL + "  2   2  1\n  1   2   4.0\n").n);
    }

    @Test
    public void testDoubleKeepsItsPrecision(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("matrix.mtx");
        Files.writeString(file, GENERAL + "1 1 1\n1 1 0.1\n");
        assertEquals(0.1, SparseMatrixUtils.loadMatrixD(file.toString()).vals.get(0));
    }

    @Test
    public void testMalformedFilesSayWhatIsWrong() {
        assertMalformed("", "header");
        assertMalformed(GENERAL + "% only comments\n", "sizes");
        assertMalformed(GENERAL + "2 2 2\n1 1 1\n", "element 2 of 2");
        assertMalformed(GENERAL + "2 2 1\n3 1 1\n", "outside");
        assertMalformed("%%MatrixMarket matrix coordinate real skew-symmetric\n1 1 0\n", "skew-symmetric");
    }

    private static void assertMalformed(String text, String reason) {
        var e = assertThrows(TornadoRuntimeException.class, () -> load(text));
        assertTrue(e.getMessage().contains(reason), e.getMessage());
    }
}
