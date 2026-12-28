/*
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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

import java.io.BufferedReader;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/**
 * Reads sparse matrices in the Matrix Market coordinate format, general or symmetric. The elements of a
 * matrix of type {@code pattern}, which has no values, get random values, the same ones in every run.
 */
public class SparseMatrixUtils {

    private record Element(int row, int column, double value) {
    }

    private record Coordinates(int rows, List<Element> elements) {
    }

    /** The matrix in the file, an empty one if the file cannot be read, or null if it is not a sparse matrix. */
    public static CSRMatrix<DoubleArray> loadMatrixD(final String path) {
        final CSRMatrix<DoubleArray> matrix = new CSRMatrix<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            Coordinates coordinates = read(reader);
            if (coordinates == null) {
                return null;
            }
            setStructure(matrix, coordinates);
            matrix.vals = new DoubleArray(matrix.n);
            for (int i = 0; i < matrix.n; i++) {
                matrix.vals.set(i, coordinates.elements.get(i).value);
            }
        } catch (final FileNotFoundException e) {
            System.out.printf("Unable to open matrix %s\n", path);
        } catch (final IOException e) {
            e.printStackTrace();
        }
        return matrix;
    }

    /** The matrix in the stream, or null if it cannot be read or is not a sparse matrix. Closes the stream. */
    public static CSRMatrix<FloatArray> loadMatrixF(InputStream inStream) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inStream))) {
            return loadMatrixF(reader);
        } catch (IOException e) {
            System.err.printf("unable to read matrix from input stream: %s\n", e.getMessage());
            e.printStackTrace();
        }
        return null;
    }

    /** The matrix in the file, or null if it cannot be read or is not a sparse matrix. */
    public static CSRMatrix<FloatArray> loadMatrixF(final String path) {
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            return loadMatrixF(reader);
        } catch (IOException e) {
            System.err.printf("unable to read matrix from file: %s (%s)\n", path, e.getMessage());
            e.printStackTrace();
        }
        return null;
    }

    private static CSRMatrix<FloatArray> loadMatrixF(BufferedReader reader) throws IOException {
        Coordinates coordinates = read(reader);
        if (coordinates == null) {
            return null;
        }
        final CSRMatrix<FloatArray> matrix = new CSRMatrix<>();
        setStructure(matrix, coordinates);
        matrix.vals = new FloatArray(matrix.n);
        for (int i = 0; i < matrix.n; i++) {
            matrix.vals.set(i, (float) coordinates.elements.get(i).value);
        }
        return matrix;
    }

    private static void setStructure(CSRMatrix<?> matrix, Coordinates coordinates) {
        matrix.n = coordinates.elements.size();
        matrix.size = coordinates.rows;
        matrix.cols = new IntArray(matrix.n);
        matrix.rows = new IntArray(matrix.size + 1);
        int element = 0;
        for (int row = 0; row < matrix.size; row++) {
            matrix.rows.set(row, element);
            while (element < matrix.n && coordinates.elements.get(element).row == row) {
                matrix.cols.set(element, coordinates.elements.get(element).column);
                element++;
            }
        }
        matrix.rows.set(matrix.size, element);
    }

    /** The elements in the order of their rows, then columns, or null if this is not a sparse matrix. */
    private static Coordinates read(BufferedReader reader) throws IOException {
        // %%MatrixMarket object format field symmetry
        String[] header = fields(reader.readLine());
        if (header.length < 5) {
            throw malformed("the header is missing");
        }
        if (!header[1].equalsIgnoreCase("matrix")) {
            System.out.println("Matrix file does not contain a matrix");
            return null;
        }
        if (!header[2].equalsIgnoreCase("coordinate")) {
            System.out.println("Matrix representation is dense");
            return null;
        }
        if (header[3].equalsIgnoreCase("complex")) {
            throw malformed("complex matrices are not supported");
        }
        boolean symmetric = header[4].equalsIgnoreCase("symmetric");
        if (!symmetric && !header[4].equalsIgnoreCase("general")) {
            throw malformed(header[4] + " matrices are not supported");
        }
        Random random = header[3].equalsIgnoreCase("pattern") ? new Random(7) : null;

        String[] sizes = nextFields(reader);
        if (sizes == null || sizes.length < 3) {
            throw malformed("the line with the sizes is missing");
        }
        try {
            int rows = Integer.parseInt(sizes[0]);
            int columns = Integer.parseInt(sizes[1]);
            int stored = Integer.parseInt(sizes[2]);
            var elements = new ArrayList<Element>(stored);
            for (int i = 0; i < stored; i++) {
                String[] element = nextFields(reader);
                if (element == null || element.length < (random == null ? 3 : 2)) {
                    throw malformed("element " + (i + 1) + " of " + stored + " is missing or incomplete");
                }
                int row = Integer.parseInt(element[0]) - 1;
                int column = Integer.parseInt(element[1]) - 1;
                if (row < 0 || row >= rows || column < 0 || column >= columns) {
                    throw malformed("element " + (i + 1) + " is outside the matrix");
                }
                double value = random == null ? Double.parseDouble(element[2]) : random.nextFloat() * 256.0f;
                elements.add(new Element(row, column, value));
                if (symmetric && row != column) {
                    elements.add(new Element(column, row, value));
                }
            }
            elements.sort(Comparator.comparingInt(Element::row).thenComparingInt(Element::column));
            return new Coordinates(rows, elements);
        } catch (NumberFormatException e) {
            throw malformed(e.getMessage());
        }
    }

    /** The fields of the next line that is neither empty nor a comment, or null at the end. */
    private static String[] nextFields(BufferedReader reader) throws IOException {
        String line = reader.readLine();
        while (line != null && (line.isBlank() || line.startsWith("%"))) {
            line = reader.readLine();
        }
        return line == null ? null : fields(line);
    }

    private static String[] fields(String line) {
        return line == null ? new String[0] : line.trim().split("\\s+");
    }

    private static TornadoRuntimeException malformed(String reason) {
        return new TornadoRuntimeException("[ERROR] Cannot read the Matrix Market file: " + reason);
    }

    public static class CSRMatrix<T> {

        public int n;
        public int size;
        public T vals;
        public IntArray rows;
        public IntArray cols;
    }
}
