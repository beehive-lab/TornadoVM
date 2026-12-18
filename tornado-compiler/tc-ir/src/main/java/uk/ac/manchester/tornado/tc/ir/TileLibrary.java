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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The MathDx Tile routines a TileContext kernel can call: library functions that CUDA Tile links into
 * the kernel ({@code tileiras} inlines a SIMT implementation from a {@code .tilelib}). One table serves
 * the frontend (which Java method is which routine), tile typing (the result shapes) and code
 * generation (the C++ spelling and the library to link).
 *
 * <p>
 * A routine is the intrinsic {@code tile.lib.<name>}. Its operands are tiles followed by mode
 * constants (enum ordinals: fill, side, transpose, ...). A routine with one result is a tile; one
 * with several is a {@code TileResults} value read by {@code tile.lib.get(results, index)}.
 * </p>
 */
public final class TileLibrary {

    /** The prefix of every routine intrinsic. */
    public static final String PREFIX = "tile.lib.";

    /** A projection of one result of a several-result routine: {@code tile.lib.get(results, index)}. */
    public static final String GET = "tile.lib.get";

    /**
     * The first line of a kernel that calls MathDx Tile routines, followed by the library ids
     * ({@code cusolverdx cufftdx}). Code generation writes it; the CUDA runtime reads it to link the
     * libraries' tilelibs.
     */
    public static final String MARKER = "// tornado-mathdx-tilelibs: ";

    /** The Java package of the TileContext API. */
    private static final String TILE_API = "uk/ac/manchester/tornado/api/tile/";

    /** A MathDx library: its header, its {@code .tilelib} and the TileContext class exposing it. */
    public enum Library {
        CUSOLVERDX("cusolverdx", "cusolverdx_tile.hpp", "TileSolver"), //
        CUBLASDX("cublasdx", "cublasdx_tile.hpp", "TileBlas"), //
        CUFFTDX("cufftdx", "cufftdx_tile.hpp", "TileFft");

        private final String id;
        private final String header;
        private final String javaClass;

        Library(String id, String header, String javaClass) {
            this.id = id;
            this.header = header;
            this.javaClass = javaClass;
        }

        /** The namespace prefix, the tilelib base name and the marker word: {@code cusolverdx}. */
        public String id() {
            return id;
        }

        public String header() {
            return header;
        }

        /** JVM internal name of the Java class whose methods are this library's routines. */
        public String javaClass() {
            return TILE_API + javaClass;
        }
    }

    /**
     * A mode argument after the tile operands: how it is written in Java (an enum class, or an int)
     * and in C++ (a tag in the routine's library namespace, chosen by the enum ordinal or the int).
     */
    public enum Mode {
        FILL("FillMode", "lower", "upper"), //
        SIDE("SideMode", "left", "right"), //
        TRANSPOSE("TransposeMode", "no_trans", "trans"), //
        DIAGONAL("DiagMode", "non_unit", "unit"), //
        PIVOT("PivotMode", "partial_pivot", "no_pivot"), //
        VECTORS("EigVectors", "no_vectors", "all_vectors"), //
        /** Singular vectors to compute: none, thin ({@code some_vectors}) or all. */
        SVD_VECTORS("SvdVectors", "no_vectors", "some_vectors", "all_vectors"), //
        /** The spectrum layout of a real transform (cuFFTDx {@code full}, the only one so far). */
        LAYOUT("FftLayout", "full"), //
        /** A transform axis, a Java int: {@code axis<N>} for an axis of up to three complex dimensions. */
        AXIS(null, 3, n -> "axis<" + n + ">"), //
        /** A generalized eigenproblem type (LAPACK itype 1, 2 or 3), a Java int: {@code eig_type<K>}. */
        EIG_TYPE(null, 4, k -> "eig_type<" + k + ">");

        private final String javaEnum;
        private final int count;
        private final java.util.function.IntFunction<String> tag;

        Mode(String javaEnum, String... tags) {
            this(javaEnum, tags.length, List.of(tags)::get);
        }

        Mode(String javaEnum, int count, java.util.function.IntFunction<String> tag) {
            this.javaEnum = javaEnum;
            this.count = count;
            this.tag = tag;
        }

        /** The C++ tag (unqualified) for enum ordinal or int {@code value}. */
        public String tag(int value) {
            return tag.apply(value);
        }

        /** How many values are valid, from 0. */
        public int count() {
            return count;
        }

        /** The parameter's JVM descriptor: the Java enum, or {@code I}. */
        public String descriptor() {
            return javaEnum == null ? "I" : "L" + TILE_API + javaEnum + ";";
        }
    }

    /** One result: element type ({@code DType} name) and shape. */
    public record Result(String dtype, List<Integer> shape) {
        public Result {
            shape = List.copyOf(shape);
        }
    }

    /** Computes a routine's results from its tile operands and mode ordinals, or throws {@link IllegalArgumentException}. */
    @FunctionalInterface
    public interface Results {
        List<Result> of(List<Type.TileType> tiles, List<Integer> modes);
    }

    /**
     * A routine: its intrinsic name, Java method, library, C++ function, operands and results.
     *
     * @param name
     *     intrinsic suffix (unique, also distinguishes overloads)
     * @param java
     *     the method of the library's Java class
     * @param several
     *     whether the Java method returns {@code TileResults} (several results) rather than a {@code Tile}
     * @param cpp
     *     the C++ function in {@code <library>::tiles}
     * @param tiles
     *     number of tile operands (they come first)
     * @param modes
     *     the mode operands after the tiles
     * @param results
     *     the result rule
     */
    public record Routine(String name, String java, boolean several, Library library, String cpp, int tiles, List<Mode> modes, Results results) {
        public String intrinsic() {
            return PREFIX + name;
        }

        /** The Java method this routine binds, as {@code owner.name(descriptor)return}: the frontend's method key. */
        public String javaMethod() {
            var tile = "L" + TILE_API + "Tile;";
            var parameters = new StringBuilder(tile.repeat(tiles));
            modes.forEach(m -> parameters.append(m.descriptor()));
            return library.javaClass() + "." + java + "(" + parameters + ")" + (several ? "L" + TILE_API + "TileResults;" : tile);
        }
    }

    private static final Map<String, Routine> ROUTINES = new LinkedHashMap<>();

    static {
        var solver = Library.CUSOLVERDX;
        var blas = Library.CUBLASDX;
        // cuSolverDx: dense factorizations and solves (cusolverdx_tile.hpp).
        add("cholesky_factor", "choleskyFactor", true, solver, "cholesky_factor", 1, List.of(Mode.FILL), (t, m) -> List.of(same(t.get(0)), info(t.get(0))));
        add("cholesky_solve", "choleskySolve", true, solver, "cholesky_solve", 2, List.of(Mode.FILL), (t, m) -> {
            requireSystem(t.get(0), t.get(1));
            return List.of(same(t.get(1)), info(t.get(0)));
        });
        add("cholesky_solve_using_factor", "choleskySolveUsingFactor", false, solver, "cholesky_solve_using_factor", 2, List.of(Mode.FILL), (t, m) -> {
            requireSystem(t.get(0), t.get(1));
            return List.of(same(t.get(1)));
        });
        add("lu_factor", "luFactor", true, solver, "lu_factor", 1, List.of(Mode.PIVOT), (t, m) -> {
            var a = t.get(0);
            requireMatrix(a);
            if (m.get(0) == 0) {
                return List.of(same(a), vector(a, "S32", Math.min(rows(a), columns(a))), info(a));
            }
            return List.of(same(a), info(a));
        });
        add("lu_solve", "luSolve", true, solver, "lu_solve", 2, List.of(Mode.PIVOT), (t, m) -> {
            requireSystem(t.get(0), t.get(1));
            return List.of(same(t.get(1)), info(t.get(0)));
        });
        add("lu_solve_using_factor", "luSolveUsingFactor", false, solver, "lu_solve_using_factor", 3, List.of(), (t, m) -> {
            requireSystem(t.get(0), t.get(2));
            return List.of(same(t.get(2)));
        });
        add("lu_solve_using_factor_no_pivot", "luSolveUsingFactor", false, solver, "lu_solve_using_factor", 2, List.of(), (t, m) -> {
            requireSystem(t.get(0), t.get(1));
            return List.of(same(t.get(1)));
        });
        add("qr_factor", "qrFactor", true, solver, "qr_factor", 1, List.of(), (t, m) -> {
            var a = t.get(0);
            requireMatrix(a);
            if (rows(a) < columns(a)) {
                throw new IllegalArgumentException("qr_factor needs M >= N, got " + a.text());
            }
            return List.of(same(a), vector(a, a.dtype(), columns(a)));
        });
        add("qr_generate_q", "qrGenerateQ", false, solver, "qr_generate_q", 2, List.of(), (t, m) -> {
            requireMatrix(t.get(0));
            return List.of(same(t.get(0)));
        });
        add("qr_multiply_by_q", "qrMultiplyByQ", false, solver, "qr_multiply_by_q", 3, List.of(Mode.SIDE, Mode.TRANSPOSE), (t, m) -> {
            requireMatrix(t.get(0));
            return List.of(same(t.get(2)));
        });
        add("least_squares_solve", "leastSquaresSolve", true, solver, "least_squares_solve", 2, List.of(Mode.TRANSPOSE), (t, m) -> {
            var a = t.get(0);
            var b = t.get(1);
            requireMatrix(a);
            requireMatrix(b);
            int m0 = rows(a);
            int n0 = columns(a);
            int k = columns(b);
            boolean transposed = m.get(0) == 1;
            if (rows(b) != (transposed ? n0 : m0)) {
                throw new IllegalArgumentException("least_squares_solve: B has " + rows(b) + " rows, expected " + (transposed ? n0 : m0));
            }
            return List.of(same(a), vector(a, a.dtype(), Math.min(m0, n0)), matrix(a, a.dtype(), transposed ? m0 : n0, k));
        });
        add("eig_hermitian", "eigHermitian", true, solver, "eig_hermitian", 1, List.of(Mode.FILL, Mode.VECTORS), (t, m) -> {
            var a = t.get(0);
            requireSquare(a);
            var w = vector(a, a.dtype(), rows(a));
            return m.get(1) == 1 ? List.of(w, same(a), info(a)) : List.of(w, info(a));
        });
        add("lq_factor", "lqFactor", true, solver, "lq_factor", 1, List.of(), (t, m) -> {
            var a = t.get(0);
            requireMatrix(a);
            if (rows(a) > columns(a)) {
                throw new IllegalArgumentException("lq_factor needs M <= N, got " + a.text());
            }
            return List.of(same(a), vector(a, a.dtype(), rows(a)));
        });
        add("lq_generate_q", "lqGenerateQ", false, solver, "lq_generate_q", 2, List.of(), (t, m) -> {
            requireMatrix(t.get(0));
            return List.of(same(t.get(0)));
        });
        add("lq_multiply_by_q", "lqMultiplyByQ", false, solver, "lq_multiply_by_q", 3, List.of(Mode.SIDE, Mode.TRANSPOSE), (t, m) -> {
            requireMatrix(t.get(0));
            return List.of(same(t.get(2)));
        });
        add("modified_lu_factor", "modifiedLuFactor", true, solver, "modified_lu_factor", 1, List.of(), (t, m) -> {
            var a = t.get(0);
            requireMatrix(a);
            if (rows(a) < columns(a)) {
                throw new IllegalArgumentException("modified_lu_factor needs M >= N, got " + a.text());
            }
            return List.of(same(a), vector(a, a.dtype(), columns(a)));
        });
        add("tridiagonal_solve", "tridiagonalSolve", true, solver, "tridiagonal_solve", 4, List.of(), (t, m) -> {
            int n = requireDiagonals(t.subList(0, 3));
            var b = t.get(3);
            if (b.shape().isEmpty() || b.shape().size() > 2 || b.shape().get(0) != n) {
                throw new IllegalArgumentException("tridiagonal_solve: B must be (" + n + ") or (" + n + ", K), got " + b.text());
            }
            return List.of(same(b), new Result("S32", List.of()));
        });
        add("eig_hermitian_tridiagonal", "eigHermitianTridiagonal", true, solver, "eig_hermitian_tridiagonal", 2, List.of(Mode.VECTORS), (t, m) -> {
            int n = requireDiagonals(t);
            var w = new Result(t.get(0).dtype(), List.of(n));
            var status = new Result("S32", List.of());
            return m.get(0) == 1 ? List.of(w, new Result(t.get(0).dtype(), List.of(n, n)), status) : List.of(w, status);
        });
        add("generalized_to_standard_eig_hermitian", "generalizedToStandardEigHermitian", false, solver, "generalized_to_standard_eig_hermitian", 2,
                List.of(Mode.EIG_TYPE, Mode.FILL), (t, m) -> {
                    requireEigType(m.get(0));
                    requirePair(t.get(0), t.get(1));
                    return List.of(same(t.get(0)));
                });
        add("generalized_eig_hermitian", "generalizedEigHermitian", true, solver, "generalized_eig_hermitian", 2, List.of(Mode.EIG_TYPE, Mode.FILL, Mode.VECTORS),
                (t, m) -> {
                    requireEigType(m.get(0));
                    var a = t.get(0);
                    requirePair(a, t.get(1));
                    var w = vector(a, a.dtype(), rows(a));
                    return m.get(2) == 1 ? List.of(w, same(a), info(a)) : List.of(w, info(a));
                });
        add("svd", "svd", true, solver, "svd", 1, List.of(Mode.SVD_VECTORS, Mode.SVD_VECTORS), (t, m) -> {
            var a = t.get(0);
            requireMatrix(a);
            int r = Math.min(rows(a), columns(a));
            var s = vector(a, a.dtype(), r);
            boolean noU = m.get(0) == 0;
            boolean noVt = m.get(1) == 0;
            if (noU && noVt) {
                return List.of(s, info(a));
            }
            if (noU || noVt) {
                throw new IllegalArgumentException("svd: the jobs must both be NONE, or each THIN or ALL");
            }
            var u = matrix(a, a.dtype(), rows(a), m.get(0) == 2 ? rows(a) : r);
            var vt = matrix(a, a.dtype(), m.get(1) == 2 ? columns(a) : r, columns(a));
            return List.of(u, s, vt, info(a));
        });
        add("svd_bidiagonal", "svdBidiagonal", true, solver, "svd_bidiagonal", 2, List.of(Mode.SVD_VECTORS, Mode.SVD_VECTORS), (t, m) -> {
            int n = requireDiagonals(t);
            var s = new Result(t.get(0).dtype(), List.of(n));
            var status = new Result("S32", List.of());
            boolean noU = m.get(0) == 0;
            boolean noVt = m.get(1) == 0;
            if (noU && noVt) {
                return List.of(s, status);
            }
            if (noU || noVt) {
                throw new IllegalArgumentException("svd_bidiagonal: the jobs must both be NONE, or each THIN or ALL");
            }
            var square = new Result(t.get(0).dtype(), List.of(n, n));
            return List.of(square, s, square, status);
        });
        // cuBLASDx: triangular solve and the triangle selectors (cublasdx_tile.hpp).
        add("triangular_solve", "triangularSolve", false, blas, "triangular_solve", 2, List.of(Mode.FILL, Mode.DIAGONAL, Mode.SIDE, Mode.TRANSPOSE), (t, m) -> {
            var a = t.get(0);
            var b = t.get(1);
            requireSquare(a);
            requireMatrix(b);
            boolean left = m.get(2) == 0;
            int matched = left ? rows(b) : columns(b);
            if (matched != rows(a)) {
                throw new IllegalArgumentException("triangular_solve: A is " + rows(a) + " x " + rows(a) + " but B has " + matched + (left ? " rows" : " columns"));
            }
            return List.of(same(b));
        });
        add("tril", "tril", false, blas, "tril", 1, List.of(), (t, m) -> {
            requireMatrix(t.get(0));
            return List.of(same(t.get(0)));
        });
        add("triu", "triu", false, blas, "triu", 1, List.of(), (t, m) -> {
            requireMatrix(t.get(0));
            return List.of(same(t.get(0)));
        });
        // cuFFTDx (cufftdx_tile.hpp): complex values are a trailing axis of extent 2 (real, imaginary).
        var fft = Library.CUFFTDX;
        for (var name : List.of("fft", "ifft")) {
            add(name, name, false, fft, name, 1, List.of(Mode.AXIS), (t, m) -> {
                requireComplex(t.get(0), m.get(0));
                return List.of(same(t.get(0)));
            });
        }
        add("rfft", "rfft", false, fft, "rfft", 1, List.of(Mode.AXIS, Mode.LAYOUT), (t, m) -> {
            var real = t.get(0);
            requireAxis(real, real.shape().size(), m.get(0));
            var shape = new ArrayList<>(real.shape());
            shape.add(2);
            return List.of(new Result(real.dtype(), shape));
        });
        add("irfft", "irfft", false, fft, "irfft", 1, List.of(Mode.AXIS, Mode.LAYOUT), (t, m) -> {
            var spectrum = t.get(0);
            requireComplex(spectrum, m.get(0));
            return List.of(new Result(spectrum.dtype(), spectrum.shape().subList(0, spectrum.shape().size() - 1)));
        });
    }

    private TileLibrary() {
    }

    private static void add(String name, String java, boolean several, Library library, String cpp, int tiles, List<Mode> modes, Results results) {
        ROUTINES.put(name, new Routine(name, java, several, library, cpp, tiles, modes, results));
    }

    /** The routine of intrinsic {@code intrinsic} ({@code tile.lib.<name>}), if it is one. */
    public static Optional<Routine> routine(String intrinsic) {
        return intrinsic.startsWith(PREFIX) ? Optional.ofNullable(ROUTINES.get(intrinsic.substring(PREFIX.length()))) : Optional.empty();
    }

    /** Every routine, in declaration order. */
    public static List<Routine> routines() {
        return List.copyOf(ROUTINES.values());
    }

    /**
     * The results of {@code routine} on these operand types, after checking the constraints every
     * MathDx tile routine shares: F32 or F64 operands (pivots and info excepted) and power-of-two
     * extents.
     */
    public static List<Result> results(Routine routine, List<Type.TileType> tiles, List<Integer> modes) {
        for (var tile : tiles) {
            for (int extent : tile.shape()) {
                if (extent <= 0 || Integer.bitCount(extent) != 1) {
                    throw new IllegalArgumentException(routine.cpp() + ": MathDx tile extents must be powers of two, got " + tile.text());
                }
            }
        }
        var element = tiles.get(0).dtype();
        if (!element.equals("F32") && !element.equals("F64")) {
            throw new IllegalArgumentException(routine.cpp() + ": MathDx tile routines take F32 or F64 tiles, got " + element);
        }
        for (int i = 0; i < modes.size(); i++) {
            int ordinal = modes.get(i);
            if (ordinal < 0 || ordinal >= routine.modes().get(i).count()) {
                throw new IllegalArgumentException(routine.cpp() + ": mode " + routine.modes().get(i) + " ordinal " + ordinal + " out of range");
            }
        }
        return routine.results().of(tiles, modes);
    }

    // ---------------------------------------------------------------- shape helpers

    private static boolean batched(Type.TileType t) {
        return t.shape().size() == 3;
    }

    private static int rows(Type.TileType t) {
        return t.shape().get(t.shape().size() - 2);
    }

    private static int columns(Type.TileType t) {
        return t.shape().get(t.shape().size() - 1);
    }

    private static List<Integer> batch(Type.TileType t) {
        return batched(t) ? List.of(t.shape().get(0)) : List.of();
    }

    private static Result same(Type.TileType t) {
        return new Result(t.dtype(), t.shape());
    }

    /** One status per problem: scalar, or {@code (Batch)}. */
    private static Result info(Type.TileType t) {
        return new Result("S32", batch(t));
    }

    private static Result vector(Type.TileType t, String dtype, int extent) {
        var shape = new ArrayList<>(batch(t));
        shape.add(extent);
        return new Result(dtype, shape);
    }

    private static Result matrix(Type.TileType t, String dtype, int rows, int columns) {
        var shape = new ArrayList<>(batch(t));
        shape.add(rows);
        shape.add(columns);
        return new Result(dtype, shape);
    }

    private static void requireMatrix(Type.TileType t) {
        if (t.shape().size() != 2 && t.shape().size() != 3) {
            throw new IllegalArgumentException("expected a matrix (M, N) or a batch of matrices (Batch, M, N), got " + t.text());
        }
    }

    private static void requireSquare(Type.TileType t) {
        requireMatrix(t);
        if (rows(t) != columns(t)) {
            throw new IllegalArgumentException("expected a square matrix, got " + t.text());
        }
    }

    /** A complex tile {@code (d0, ..., 2)} of complex rank 1 to 3, transformed along complex axis {@code axis}. */
    private static void requireComplex(Type.TileType t, int axis) {
        int rank = t.shape().size() - 1;
        if (rank < 1 || t.shape().get(rank) != 2) {
            throw new IllegalArgumentException("expected a complex tile with a trailing (real, imaginary) axis of extent 2, got " + t.text());
        }
        requireAxis(t, rank, axis);
    }

    private static void requireAxis(Type.TileType t, int rank, int axis) {
        if (rank < 1 || rank > 3) {
            throw new IllegalArgumentException("FFTs take one to three transform dimensions, got " + t.text());
        }
        if (axis >= rank) {
            throw new IllegalArgumentException("axis " + axis + " is out of range for " + t.text());
        }
    }

    /** Diagonals of one length {@code (N)}, padded to it where shorter; returns {@code N}. */
    private static int requireDiagonals(List<Type.TileType> diagonals) {
        int n = -1;
        for (var d : diagonals) {
            if (d.shape().size() != 1 || (n >= 0 && d.shape().get(0) != n)) {
                throw new IllegalArgumentException("diagonals must be vectors (N) of one length, got " + d.text());
            }
            n = d.shape().get(0);
        }
        return n;
    }

    private static void requireEigType(int type) {
        if (type < 1 || type > 3) {
            throw new IllegalArgumentException("the generalized eigenproblem type must be 1, 2 or 3, got " + type);
        }
    }

    /** Two square matrices of one shape and element type. */
    private static void requirePair(Type.TileType a, Type.TileType b) {
        requireSquare(a);
        if (!a.shape().equals(b.shape()) || !a.dtype().equals(b.dtype())) {
            throw new IllegalArgumentException("A and B must have one shape and element type, got " + a.text() + " and " + b.text());
        }
    }

    /** {@code A (M, M)} and {@code B (M, K)}, batched together or not at all. */
    private static void requireSystem(Type.TileType a, Type.TileType b) {
        requireSquare(a);
        requireMatrix(b);
        if (batched(a) != batched(b) || (batched(a) && !a.shape().get(0).equals(b.shape().get(0)))) {
            throw new IllegalArgumentException("A and B must be batched together, got " + a.text() + " and " + b.text());
        }
        if (rows(b) != rows(a)) {
            throw new IllegalArgumentException("B must have " + rows(a) + " rows to match A, got " + b.text());
        }
        if (!a.dtype().equals(b.dtype())) {
            throw new IllegalArgumentException("A and B must have one element type, got " + a.dtype() + " and " + b.dtype());
        }
    }
}
