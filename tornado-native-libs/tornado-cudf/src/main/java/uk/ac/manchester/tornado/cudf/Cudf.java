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
package uk.ac.manchester.tornado.cudf;

import java.util.Arrays;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.cudf.enums.CudfAggregation;
import uk.ac.manchester.tornado.cudf.enums.CudfType;
import uk.ac.manchester.tornado.cudf.enums.ParquetColumnType;
import uk.ac.manchester.tornado.cudf.provider.CudfNativeLib;

/**
 * RAPIDS cuDF relational primitives as TornadoVM library tasks.
 *
 * <p>
 * The primitives here are the ones a generated kernel cannot express. A projection or a filter is
 * per-row work and TornadoVM compiles it well; a sort, a grouped aggregation and a join all need
 * cross-row cooperation -- multi-pass compare-exchange, atomics into a shared table, a hash build
 * side -- which no {@code @Parallel} loop states. Binding a library is not a shortcut around code
 * generation, it is the other half of it, and composing the two in one task graph is the point:
 * the intermediate between a generated projection and a cuDF group-by never leaves the device.
 *
 * <h2>Why this one needs a shim, when cuBLAS and cuSPARSE do not</h2>
 *
 * <p>
 * Every other library bound here exposes a C ABI, so {@code java.lang.foreign} can call it
 * directly and the binding is pure Java. cuDF is C++: it returns {@code std::unique_ptr<column>}
 * by value, takes {@code table_view} by value, and its symbols are mangled. None of that is
 * callable from FFM. So this module binds {@code libtornado-cudf.so}, a small {@code extern "C"}
 * shim over cuDF whose source ships in {@code src/main/native}.
 *
 * <p>
 * The shim is built by {@code tornado-native-libs/cudf-jni} under the {@code cuda-backend} profile,
 * as the CUTLASS and cuDNN shims are. Building it needs libcudf, which almost nobody has, so the
 * build skips it with a warning rather than failing when it is absent -- and without it this
 * module loads, reports itself unavailable, and costs nothing, the same thing cuSPARSE does on a
 * machine with no CUDA toolkit. See the module README for how to install libcudf.
 *
 * <h2>What is bound, and what is not</h2>
 *
 * <p>
 * Eight entry points over five relational shapes -- ordering, grouping, scanning, joining and
 * filtering -- each one an operator with no other route onto a device. Four of them are the general
 * form of another: {@link #groupAggregate} is {@link #groupSum} over several columns and any
 * aggregation, {@link #sortedOrderMulti} is {@link #sortedOrder} over several keys in either
 * direction, and the narrow pair stay because they are what most callers want to read.
 *
 * <p>
 * Keys are 32-bit and values are FP64, and no column carries a validity mask, so every operand is
 * dense and non-null; widening either is a matter of more shim entry points rather than a
 * different design.
 */
public final class Cudf {

    /** The name a task graph uses to ask for this library. */
    public static final String LIBRARY_NAME = "rapids/cudf";

    private Cudf() {
    }

    /**
     * The permutation that sorts {@code keys} ascending, as row positions rather than sorted data.
     *
     * <p>What a SQL {@code ORDER BY} needs. A sort that reorders the key column with one carried
     * payload column serves only a caller whose rows are exactly that shape; a query's rows have
     * arbitrary columns of arbitrary types, and most of them are of no interest to a device.
     * Handing back the permutation lets the caller reorder whatever it is holding, so nothing but
     * the key crosses the interconnect and no payload column has to be expressible on a device at
     * all.
     *
     * <p>{@code outOrder} holds {@code n} positions. Stable over equal keys, because SQL's
     * {@code ORDER BY} is and a caller that sorts twice on different columns relies on it.
     *
     * <p>No null ordering is offered: columns reaching this binding carry no validity mask, so no
     * key can be absent and a parameter choosing where absent keys go would be one the data can
     * never exercise. It belongs with null support, not before it.
     */
    public static LibraryTaskDescriptor sortedOrder(int n, IntArray keys, IntArray outOrder) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("sortedOrder") //
                .withParameters(new Object[] { n, keys, outOrder }) //
                .withAccess(access);
    }

    /**
     * Sums {@code values} per distinct key, writing one row per group.
     *
     * <p>
     * {@code outKeys} and {@code outSums} must hold at least as many rows as there are distinct
     * keys; sizing them to {@code n} is always safe. The number of groups actually produced is
     * written to element 0 of {@code outGroups}, because the caller cannot know it in advance and
     * a device-side count is the only honest answer.
     */
    public static LibraryTaskDescriptor groupSum(int n, IntArray keys, DoubleArray values, IntArray outKeys, DoubleArray outSums, IntArray outGroups) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("groupSum") //
                .withParameters(new Object[] { n, keys, values, outKeys, outSums, outGroups }) //
                .withAccess(access);
    }

    /**
     * Running total of {@code values}, inclusive -- the shape of {@code SUM(x) OVER (ORDER BY ...
     * ROWS UNBOUNDED PRECEDING)}.
     */
    public static LibraryTaskDescriptor runningSum(int n, DoubleArray values, DoubleArray out) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("runningSum") //
                .withParameters(new Object[] { n, values, out }) //
                .withAccess(access);
    }

    /**
     * Inner-joins two key columns, writing the matched row positions as index pairs.
     *
     * <p>
     * Indices rather than joined rows: the caller already has both sides on the device, and
     * gathering the payload columns is a per-row map that a generated kernel does well. Splitting
     * it that way keeps the shim small and lets the two halves share one task graph.
     *
     * <p>
     * {@code capacity} bounds the output. A join whose result exceeds it fails rather than
     * truncating, because a silently short join is a wrong answer; element 0 of {@code outCount}
     * receives the number of pairs written.
     */
    public static LibraryTaskDescriptor innerJoin(int leftCount, IntArray leftKeys, int rightCount, IntArray rightKeys, int capacity, IntArray outLeft, IntArray outRight, IntArray outCount) {
        Access[] access = new Access[8];
        Arrays.fill(access, Access.READ_ONLY);
        access[5] = Access.WRITE_ONLY; // outLeft
        access[6] = Access.WRITE_ONLY; // outRight
        access[7] = Access.WRITE_ONLY; // outCount
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("innerJoin") //
                .withParameters(new Object[] { leftCount, leftKeys, rightCount, rightKeys, capacity, outLeft, outRight, outCount }) //
                .withAccess(access);
    }

    /**
     * {@link #groupSum} generalised: one aggregation over several value columns, in one pass.
     *
     * <p>
     * Doing it column by column re-hashes the same keys once per column, which for a k-means
     * iteration summing <em>d</em> coordinates per cluster is <em>d</em> times the grouping work for
     * no reason. cuDF takes a vector of aggregation requests and this hands it one per column.
     *
     * <p>
     * Columns are packed with a stride of {@code n}: column <em>c</em> of {@code values} starts at
     * element {@code c * n}, and its results at {@code outResults[c * n]}, of which the first
     * {@code outGroups[0]} entries are live. The stride is {@code n} and not the group count because
     * the caller has to size the buffer before the device can say how many groups there are.
     *
     * <p>
     * {@code outKeys} holds one key per group. {@link CudfAggregation#COUNT} arrives as a
     * {@code double} like the rest, so one output buffer serves every aggregation.
     *
     * @param n
     *     rows in each column.
     * @param columns
     *     how many value columns {@code values} holds.
     * @param aggregation
     *     the code from {@link CudfAggregation#code()}.
     */
    public static LibraryTaskDescriptor groupAggregate(int n, int columns, int aggregation, IntArray keys, DoubleArray values, IntArray outKeys, DoubleArray outResults,
            IntArray outGroups) {
        Access[] access = new Access[8];
        Arrays.fill(access, Access.READ_ONLY);
        access[5] = Access.WRITE_ONLY; // outKeys
        access[6] = Access.WRITE_ONLY; // outResults
        access[7] = Access.WRITE_ONLY; // outGroups
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("groupAggregate") //
                .withParameters(new Object[] { n, columns, aggregation, keys, values, outKeys, outResults, outGroups }) //
                .withAccess(access);
    }

    /**
     * One aggregation over a whole column, written to {@code out[0]}.
     *
     * <p>
     * The shape that is not a group-by and cannot be faked as one without inventing a key: scaling
     * a feature needs the column's own minimum and maximum, and "has any centroid moved further
     * than epsilon" is a maximum over a column of deltas.
     *
     * <p>
     * {@link CudfAggregation#COUNT} is refused, because ungrouped it is {@code n} and the caller
     * already has that. An empty column is refused too, rather than reporting a value it does not
     * have.
     *
     * @param operation
     *     the code from {@link CudfAggregation#code()}, excluding {@code COUNT}.
     */
    public static LibraryTaskDescriptor reduce(int n, int operation, DoubleArray values, DoubleArray out) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("reduce") //
                .withParameters(new Object[] { n, operation, values, out }) //
                .withAccess(access);
    }

    /**
     * The positions where {@code mask} is non-zero, in order -- a stream compaction.
     *
     * <p>
     * The filter, and the one operation here that a generated kernel genuinely cannot do. Computing
     * a predicate per row is a map and TornadoVM compiles it well; moving the survivors together is
     * cross-row, and no {@code @Parallel} loop states it.
     *
     * <p>
     * Positions rather than compacted rows, for the same reason {@link #sortedOrder} returns a
     * permutation: the caller gathers whatever columns it holds, and none of them has to be
     * expressible on a device. {@code outCount[0]} receives how many survived, and a result larger
     * than {@code capacity} fails rather than truncating -- a short filter is a wrong answer that no
     * row count catches, because the caller reads the count the filter wrote.
     *
     * @param mask
     *     one byte a row, zero to drop and non-zero to keep.
     * @param capacity
     *     rows {@code outIndices} can hold; sizing it to {@code n} is always safe.
     */
    public static LibraryTaskDescriptor selectedIndices(int n, int capacity, ByteArray mask, IntArray outIndices, IntArray outCount) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("selectedIndices") //
                .withParameters(new Object[] { n, capacity, mask, outIndices, outCount }) //
                .withAccess(access);
    }

    /**
     * {@link #sortedOrder} generalised: several key columns, each ascending or descending.
     *
     * <p>
     * Key columns are packed with a stride of {@code n}, so column <em>c</em> starts at element
     * {@code c * n}, and bit <em>c</em> of {@code descendingMask} makes that column descending.
     * Still stable, so a caller can rely on ties keeping the order they arrived in.
     *
     * @param keyColumns
     *     1 to 31, since the mask carries one bit each.
     * @param descendingMask
     *     bit <em>c</em> set means column <em>c</em> sorts descending; 0 is all ascending and is
     *     what {@link #sortedOrder} does.
     */
    public static LibraryTaskDescriptor sortedOrderMulti(int n, int keyColumns, int descendingMask, IntArray keys, IntArray outOrder) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("sortedOrderMulti") //
                .withParameters(new Object[] { n, keyColumns, descendingMask, keys, outOrder }) //
                .withAccess(access);
    }

    /**
     * {@link #readParquet} with the path in a mutable holder, so one plan can read many files.
     *
     * <p>The reason this overload exists is the dominant cost of a device read, and it is not the
     * read. Building a {@code TornadoExecutionPlan} allocates and frees the column buffers: on 4M
     * rows of 6 columns that is ~90 ms against ~28 ms for the same read from a plan that already
     * exists -- the read itself runs at ~7.4 GB/s, which is the PCIe ceiling. A plan is worth
     * keeping, and a plan is only worth keeping if it is not welded to one file.
     *
     * <p>{@code LibraryInvocation.getArg} hands back the original Java reference, so the holder's
     * contents are read when the task runs rather than when the graph is built. Replace the holder's contents with
     * the next path and execute again. A StringBuilder rather than a String[] because TornadoVM
     * marshals arrays to the device and refuses one of String. The same trick the row count uses, for the same
     * reason: a value captured at build time cannot change between executions.
     */
    public static LibraryTaskDescriptor readParquet(StringBuilder pathHolder, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, IntArray outKeys,
            DoubleArray outValues) {
        return readParquet(pathHolder, rowGroupStart, rowGroupCount, intColumn, doubleColumns, rows, outKeys, outValues, Double.BYTES);
    }

    /**
     * The same read into a {@link FloatArray}, for FP32 columns.
     *
     * <p>The file's columns must already be FP32. A FP64 column is refused rather than narrowed:
     * narrowing changes the value, and which side of that a query lands on is the planner's
     * decision, made when it typed the query, not the reader's.
     */
    public static LibraryTaskDescriptor readParquet(StringBuilder pathHolder, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, IntArray outKeys,
            FloatArray outValues) {
        return readParquet(pathHolder, rowGroupStart, rowGroupCount, intColumn, doubleColumns, rows, outKeys, outValues, Float.BYTES);
    }

    private static LibraryTaskDescriptor readParquet(Object pathOrHolder, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, IntArray outKeys,
            Object outValues, int valueWidth) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY,
                Access.WRITE_ONLY, Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("readParquet") //
                .withParameters(new Object[] { pathOrHolder, rowGroupStart, rowGroupCount, intColumn, doubleColumns, rows, outKeys, outValues, valueWidth }) //
                .withAccess(access);
    }

    /**
     * What a Parquet file's footer says, without reading a column of it.
     *
     * <p>Sizing has to precede allocation. Every other entry point here writes into a buffer the
     * caller already owns, and a caller cannot own a buffer for a file whose row count it does not
     * know -- so a device read of a file begins here, on the host, with a seek and a footer parse.
     *
     * <p>Not a {@link LibraryTaskDescriptor}: there is no task graph, no stream and no device
     * memory involved. Presenting it as one would suggest it can be scheduled alongside a kernel,
     * and it cannot -- its answer is needed before the graph that reads the file can be built.
     *
     * @return total rows, row-group count, column count, in that order
     */
    /**
     * Reads a STRING column of a Parquet file into a TornadoVM offsets array and byte blob.
     *
     * <p>The two buffers are a cuDF strings column as libcudf lays one out, and they are
     * TornadoVM's: a generated kernel can read the bytes, and {@link #containsRe} rebuilds a
     * column over them without copying. That is the point -- the strings are read once and every
     * pattern after that matches the same device memory.
     *
     * <p>{@code charsCapacity} is what the caller sized the blob for. A Parquet footer gives the
     * row count but not the decoded byte count, so a caller sizes from the file and is told, rather
     * than left to overrun, when it sized too small.
     */
    public static LibraryTaskDescriptor readParquetStrings(StringBuilder pathHolder, int rowGroupStart, int rowGroupCount, int column, long rows, IntArray outOffsets,
            ByteArray outChars, long charsCapacity) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY,
                Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("readParquetStrings") //
                .withParameters(new Object[] { pathHolder, rowGroupStart, rowGroupCount, column, rows, outOffsets, outChars, charsCapacity }) //
                .withAccess(access);
    }

    /**
     * One regular expression against a strings column, one byte of answer a row.
     *
     * <p>Nothing is copied. The column is rebuilt over {@code offsets} and {@code chars} for the
     * call, so matching reads the same device memory {@link #readParquetStrings} wrote, and a
     * second pattern over the same data is a second task on the same buffers rather than a second
     * read. The compiled program is cached by pattern in the shim.
     *
     * <p>The pattern is a {@link StringBuilder} for the reason the path is: TornadoVM marshals
     * array parameters to the device and refuses an array of String, and a value captured when the
     * graph is built cannot change between executions.
     */
    public static LibraryTaskDescriptor containsRe(long rows, IntArray offsets, ByteArray chars, long charsBytes, StringBuilder pattern, ByteArray outMask) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("containsRe") //
                .withParameters(new Object[] { rows, offsets, chars, charsBytes, pattern, outMask }) //
                .withAccess(access);
    }

    /**
     * Reads columns of mixed physical types from a Parquet file, with their validity if asked.
     *
     * <p>{@link #readParquet} takes one INT32 key and FP64 values, all non-null, which is the shape
     * of a group-by rather than of a table. A lakehouse table keys rows on 64-bit ids, stores dates
     * and timestamps as integers and declares most columns optional, and a reader that refuses all
     * three cannot read it. This one reads any mix of {@link CudfType}s: the k-th requested column
     * of a type lands at element {@code k * stride} of that type's array.
     *
     * <p>{@code stride} is the capacity the arrays were sized for, not this read's row count, so
     * one set of arrays serves every file a plan reads. The row count travels in
     * {@code rowsHolder[0]}, read when the task runs, for the reason the path travels in a
     * {@link StringBuilder}: a value captured when the graph is built cannot change between
     * executions. A read of more rows than {@code stride} is refused.
     *
     * <p>With {@code nullable}, {@code outValid} receives one byte a row a column -- 1 for a value,
     * 0 for a null -- at {@code c * stride} for the c-th requested column, and the payload under a
     * null is unspecified. Without it a null is refused, as {@link #readParquet} refuses one.
     *
     * <p>The holder may name several files, one a line; they are read in one call as one table,
     * their rows concatenated in order, and must share a schema. One call over several small files
     * keeps the device far busier than one call each: a read of a single 1M-row file is mostly
     * latency. A row-group range applies only to a single file. An empty holder with a row count of
     * 0 reads nothing and succeeds, so a plan can keep a read in its graph for the executions that
     * have no file for it.
     *
     * <p>An array for a type the read does not use still has to be an array; a one-element one
     * does. Columns are refused, not cast, when the file's type is not the one requested, except
     * for the exact widenings a table's schema evolution allows: an INT32 column read as
     * {@link CudfType#INT64} and a FLOAT column read as {@link CudfType#FLOAT64}.
     *
     * <p>A column index of -1 is a column the file does not have (one a table added later): it reads
     * as all nulls, so validity must be requested.
     *
     * @param columns schema indices of the columns to read, in the order the outputs are packed, -1
     *     for a column the file does not have
     * @param types the type each column is read as
     * @param rowsHolder {@code rowsHolder[0]} is the number of rows the range holds
     */
    public static LibraryTaskDescriptor readParquetColumns(StringBuilder pathHolder, int rowGroupStart, int rowGroupCount, int[] columns, CudfType[] types, long[] rowsHolder,
            int stride, IntArray outInt32, LongArray outInt64, DoubleArray outFloat64, ByteArray outValid, boolean nullable) {
        return readParquetColumnsTask(pathHolder, rowGroupStart, rowGroupCount, columns, types, rowsHolder, stride, outInt32, outInt64, outFloat64, outValid, nullable);
    }

    /** A {@code readParquetColumns} task whose range arguments are two ints, or the same holder twice. */
    private static LibraryTaskDescriptor readParquetColumnsTask(StringBuilder pathHolder, Object rowGroupStart, Object rowGroupCount, int[] columns, CudfType[] types,
            long[] rowsHolder, int stride, IntArray outInt32, LongArray outInt64, DoubleArray outFloat64, ByteArray outValid, boolean nullable) {
        if (columns.length != types.length) {
            throw new IllegalArgumentException("readParquetColumns: " + columns.length + " columns but " + types.length + " types");
        }
        int[] kinds = Arrays.stream(types).mapToInt(CudfType::code).toArray();
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY,
                Access.WRITE_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY, Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("readParquetColumns") //
                .withParameters(new Object[] { pathHolder, rowGroupStart, rowGroupCount, columns, kinds, rowsHolder, (long) stride, outInt32, outInt64, outFloat64, outValid,
                        nullable }) //
                .withAccess(access);
    }

    /**
     * {@link #readParquetColumns(StringBuilder, int, int, int[], CudfType[], long[], int, IntArray, LongArray, DoubleArray, ByteArray, boolean)}
     * of the row groups {@code rowGroupHolder[0]} on, {@code rowGroupHolder[1]} of them (0 for all
     * from the first), read when the task runs, as the path and the row count are. One plan then
     * reads any range of any file: the row groups a reader's statistics keep, or one window of a
     * large file at a time into arrays sized for the window.
     *
     * @param rowGroupHolder {@code [start, count]} of the range the task reads when it runs
     */
    public static LibraryTaskDescriptor readParquetColumns(StringBuilder pathHolder, int[] rowGroupHolder, int[] columns, CudfType[] types, long[] rowsHolder, int stride,
            IntArray outInt32, LongArray outInt64, DoubleArray outFloat64, ByteArray outValid, boolean nullable) {
        if (rowGroupHolder.length != 2) {
            throw new IllegalArgumentException("readParquetColumns: the row-group holder is [start, count], not " + rowGroupHolder.length + " ints");
        }
        // both range arguments are the holder: providers read the range through ParquetReadArgs
        return readParquetColumnsTask(pathHolder, rowGroupHolder, rowGroupHolder, columns, types, rowsHolder, stride, outInt32, outInt64, outFloat64, outValid, nullable);
    }

    /**
     * For each key, whether it occurs in a set: one byte a key, 1 when it does.
     *
     * <p>The half of a semi- or anti-join that yields a mask rather than index pairs. A lakehouse
     * equality delete is exactly this -- a row is gone when its key is in the delete set -- and a
     * mask is what the rest of a filter combines with, where {@link #innerJoin}'s pairs would first
     * have to be scattered back into one. cuDF hashes the set and probes it with the keys.
     *
     * <p>{@code sizes[0]} is the number of keys and {@code sizes[1]} the number of set entries, both
     * read when the task runs, so one plan probes a different set every execution. An empty set
     * answers 0 for every key.
     */
    public static LibraryTaskDescriptor containedIn(int[] sizes, IntArray keys, IntArray set, ByteArray outMask) {
        return containedIn(sizes, keys, set, outMask, CudfType.INT32);
    }

    /** {@link #containedIn(int[], IntArray, IntArray, ByteArray)} over 64-bit keys. */
    public static LibraryTaskDescriptor containedIn(int[] sizes, LongArray keys, LongArray set, ByteArray outMask) {
        return containedIn(sizes, keys, set, outMask, CudfType.INT64);
    }

    private static LibraryTaskDescriptor containedIn(int[] sizes, Object keys, Object set, ByteArray outMask, CudfType type) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("containedIn") //
                .withParameters(new Object[] { sizes, keys, set, outMask, type.code() }) //
                .withAccess(access);
    }

    /**
     * Writes columns from TornadoVM's typed device buffers to a Parquet file, without copying them
     * to the host: libcudf encodes and compresses on the device.
     *
     * <p>The buffers are laid out as {@link #readParquetColumns} lays them out: the k-th column of a
     * buffer type at element {@code k * stride}, validity bytes (1 for a value) at {@code c * stride}
     * for the c-th column. Each column has a {@link ParquetColumnType}, a Parquet field id (-1 for
     * none) -- which is what a table format such as Iceberg resolves columns by when it reads the
     * file back -- and an optional flag: an optional column is written nullable, with its validity
     * bytes as the null mask, a required one as required. Footer statistics are written per row
     * group.
     *
     * <p>The row count is {@code rowsHolder[0]}, read when the task runs, or, when that is negative,
     * the value in {@code deviceRows[0]}: the count {@link #selectedIndices} wrote on the device, so
     * that a compaction can write its survivors in the same plan that found them.
     *
     * @param names column names, one a line
     * @param compression 0 none, 1 Snappy, 2 ZSTD
     * @param rowGroupRows rows a row group, or 0 for libcudf's default
     */
    public static LibraryTaskDescriptor writeParquetColumns(StringBuilder pathHolder, String names, int[] fieldIds, ParquetColumnType[] types, boolean[] optional,
            long[] rowsHolder, IntArray deviceRows, int stride, IntArray inInt32, LongArray inInt64, DoubleArray inFloat64, ByteArray inValid, int compression,
            int rowGroupRows) {
        return writeParquetColumns(pathHolder, names, fieldIds, types, optional, null, null, rowsHolder, deviceRows, stride, inInt32, inInt64, inFloat64, inValid,
                compression, rowGroupRows);
    }

    /**
     * {@link #writeParquetColumns(StringBuilder, String, int[], ParquetColumnType[], boolean[], long[], IntArray, int, IntArray, LongArray, DoubleArray, ByteArray, int,
     * int)} with the precision (1 to 18) and scale (0 to precision) of each {@link ParquetColumnType#DECIMAL64} column, at its index; other columns' entries are
     * ignored.
     */
    public static LibraryTaskDescriptor writeParquetColumns(StringBuilder pathHolder, String names, int[] fieldIds, ParquetColumnType[] types, boolean[] optional,
            int[] decimalPrecision, int[] decimalScale, long[] rowsHolder, IntArray deviceRows, int stride, IntArray inInt32, LongArray inInt64, DoubleArray inFloat64,
            ByteArray inValid, int compression, int rowGroupRows) {
        if (fieldIds.length != types.length || types.length != optional.length) {
            throw new IllegalArgumentException("writeParquetColumns: field ids, types and optional flags must be the same length");
        }
        int[] codes = new int[types.length];
        for (int i = 0; i < types.length; i++) {
            codes[i] = types[i].code();
            if (types[i] == ParquetColumnType.DECIMAL64) {
                // The shim reads a decimal's precision and scale from the code's upper bytes.
                if (decimalPrecision == null || decimalScale == null || decimalPrecision.length != types.length || decimalScale.length != types.length) {
                    throw new IllegalArgumentException("writeParquetColumns: a DECIMAL64 column needs a precision and a scale");
                }
                int precision = decimalPrecision[i];
                int scale = decimalScale[i];
                if (precision < 1 || precision > 18 || scale < 0 || scale > precision) {
                    throw new IllegalArgumentException("writeParquetColumns: DECIMAL(" + precision + ", " + scale + ") is not a decimal of up to 18 digits");
                }
                codes[i] |= (precision << 8) | (scale << 16);
            }
        }
        int[] nullable = new int[optional.length];
        for (int i = 0; i < optional.length; i++) {
            nullable[i] = optional[i] ? 1 : 0;
        }
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY,
                Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("writeParquetColumns") //
                .withParameters(new Object[] { pathHolder, names, fieldIds, codes, nullable, rowsHolder, deviceRows, (long) stride, inInt32, inInt64, inFloat64, inValid,
                        compression, rowGroupRows }) //
                .withAccess(access);
    }

    /**
     * {@link #writeParquetColumns} with {@link ParquetColumnType#STRING} columns too: a compaction's
     * live rows, numeric and string, written in the plan that found them.
     *
     * <p>The numeric columns are laid out as for {@link #writeParquetColumns}, already in the rows to
     * write. The string columns are as {@link #readParquetStringColumns} read them -- per string
     * column k, {@code readRows + 1} offsets at {@code k * (stride + 1)} and its bytes at
     * {@code k * charsStride} -- with one validity byte a read row in {@code stringValid}, and
     * {@code gatherMap} holds for each written row the read row it takes (what
     * {@link #selectedIndices} writes): cuDF gathers the strings inside the write.
     *
     * @param columnDetail per column: a {@link ParquetColumnType#DECIMAL64}'s precision * 256 +
     *     scale; a {@link ParquetColumnType#STRING}'s validity slot in {@code stringValid}, at
     *     {@code slot * stride}; ignored otherwise
     * @param settings read when the task runs: {compression (0 none, 1 Snappy, 2 ZSTD), rows a row
     *     group (0 for libcudf's default), {@code charsStride}, the rows the string columns were read
     *     for}
     */
    public static LibraryTaskDescriptor writeParquetColumnsWithStrings(StringBuilder pathHolder, String names, int[] fieldIds, ParquetColumnType[] types,
            boolean[] optional, int[] columnDetail, long[] rowsHolder, IntArray deviceRows, int stride, IntArray inInt32, LongArray inInt64, DoubleArray inFloat64,
            ByteArray inValid, IntArray stringOffsets, ByteArray stringChars, ByteArray stringValid, IntArray gatherMap, long[] settings) {
        if (fieldIds.length != types.length || types.length != optional.length || columnDetail.length != types.length) {
            throw new IllegalArgumentException("writeParquetColumnsWithStrings: field ids, types, optional flags and details must be the same length");
        }
        if (settings.length != 4) {
            throw new IllegalArgumentException("writeParquetColumnsWithStrings: settings are {compression, rowGroupRows, charsStride, readRows}");
        }
        int[] codes = new int[types.length];
        int[] nullable = new int[optional.length];
        for (int i = 0; i < types.length; i++) {
            codes[i] = types[i].code();
            nullable[i] = optional[i] ? 1 : 0;
            if (types[i] == ParquetColumnType.DECIMAL64) {
                int precision = columnDetail[i] >>> 8;
                int scale = columnDetail[i] & 0xff;
                if (precision < 1 || precision > 18 || scale > precision) {
                    throw new IllegalArgumentException("writeParquetColumnsWithStrings: DECIMAL(" + precision + ", " + scale + ") is not a decimal of up to 18 digits");
                }
                codes[i] |= (precision << 8) | (scale << 16);
            } else if (types[i] == ParquetColumnType.STRING) {
                if (columnDetail[i] < 0 || columnDetail[i] > 0xffff) {
                    throw new IllegalArgumentException("writeParquetColumnsWithStrings: validity slot " + columnDetail[i] + " out of range");
                }
                codes[i] |= columnDetail[i] << 8;
            }
        }
        Access[] access = new Access[18];
        Arrays.fill(access, Access.READ_ONLY);
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("writeParquetColumnsWithStrings") //
                .withParameters(new Object[] { pathHolder, names, fieldIds, codes, nullable, rowsHolder, deviceRows, (long) stride, inInt32, inInt64, inFloat64, inValid,
                        stringOffsets, stringChars, stringValid, gatherMap, settings }) //
                .withAccess(access);
    }

    /** Whether the shim on this machine exports {@link #writeParquetColumns}. */
    public static boolean isWriterAvailable() {
        return CudfNativeLib.isWriterAvailable();
    }

    /**
     * Sorts keys ascending into {@code out}: the values, not a permutation ({@link #sortedOrder}
     * returns that).
     *
     * <p>A set sorted once can be binary-searched by every key of every batch after it, from a
     * generated kernel, where {@link #containedIn} builds its hash table again on each call. The
     * count is {@code size[0]}, read when the task runs; 0 sorts nothing, so a plan can keep the
     * sort in its graph for the executions whose set has not changed.
     */
    public static LibraryTaskDescriptor sortKeys(int[] size, IntArray keys, IntArray out) {
        return sortKeys(size, keys, out, CudfType.INT32);
    }

    /** {@link #sortKeys(int[], IntArray, IntArray)} over 64-bit keys. */
    public static LibraryTaskDescriptor sortKeys(int[] size, LongArray keys, LongArray out) {
        return sortKeys(size, keys, out, CudfType.INT64);
    }

    private static LibraryTaskDescriptor sortKeys(int[] size, Object keys, Object out, CudfType type) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("sortKeys") //
                .withParameters(new Object[] { size, keys, out, type.code() }) //
                .withAccess(access);
    }

    /**
     * The stable ascending order of rows keyed by several INT64 columns, compared lexicographically:
     * {@code outOrder[i]} is the row that sorts i-th. Column c of the keys starts at element {@code
     * c * stride}. The row count is {@code size[0]} and the column count {@code size[1]}, read when
     * the task runs, so one plan sorts batches of any size up to {@code stride}.
     *
     * <p>Wide keys -- a Z-order value of several 64-bit words, say, which a generated kernel can
     * compute -- sort here without a host round trip; the order then drives a gather.
     */
    public static LibraryTaskDescriptor sortedOrderLongs(int[] size, LongArray keys, int stride, IntArray outOrder) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("sortedOrderLongs") //
                .withParameters(new Object[] { size, keys, stride, outOrder }) //
                .withAccess(access);
    }

    /**
     * Reads STRING columns of one or more Parquet files -- paths one a line, their rows concatenated
     * -- into a cuDF-layout offsets array and byte blob per column, which generated kernels then
     * read: column c's {@code rows + 1} offsets start at {@code c * (stride + 1)}, its bytes at
     * {@code c * charsStride}, and its validity bytes at {@code (validBase + c) * stride} of {@code
     * outValid}, so they can sit beside the validity {@link #readParquetColumns} writes.
     *
     * <p>The row count is {@code rowsHolder[0]} and the path the holder's contents, both read when
     * the task runs. A column whose bytes exceed {@code charsStride} is refused, not truncated.
     */
    public static LibraryTaskDescriptor readParquetStringColumns(StringBuilder pathHolder, int[] columns, long[] rowsHolder, int stride, IntArray outOffsets,
            ByteArray outChars, long charsStride, ByteArray outValid, int validBase) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY, Access.READ_ONLY,
                Access.WRITE_ONLY, Access.READ_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("readParquetStringColumns") //
                .withParameters(new Object[] { pathHolder, columns, rowsHolder, (long) stride, outOffsets, outChars, charsStride, outValid, validBase }) //
                .withAccess(access);
    }

    /**
     * {@link #groupAggregate} over several INT64 key columns: the first {@code size[0]} rows, grouped
     * by {@code size[1]} key columns, aggregating {@code size[2]} FP64 value columns, all at {@code
     * stride}. Writes the groups' keys and aggregates at the same stride and the group count to
     * {@code outGroups[0]}. Strings packed into INT64 by a kernel group here exactly.
     */
    public static LibraryTaskDescriptor groupAggregateLongs(int[] size, int aggregation, LongArray keys, DoubleArray values, int stride, LongArray outKeys,
            DoubleArray outResults, IntArray outGroups) {
        Access[] access = new Access[] { Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.READ_ONLY, Access.WRITE_ONLY, Access.WRITE_ONLY,
                Access.WRITE_ONLY };
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction("groupAggregateLongs") //
                .withParameters(new Object[] { size, aggregation, keys, values, stride, outKeys, outResults, outGroups }) //
                .withAccess(access);
    }

    /** Whether the shim exports {@link #readParquetStringColumns} and {@link #groupAggregateLongs}. */
    public static boolean isStringColumnsAvailable() {
        return CudfNativeLib.isStringColumnsAvailable();
    }

    /** Whether the shim on this machine exports {@link #sortedOrderLongs}. */
    public static boolean isSortedOrderLongsAvailable() {
        return CudfNativeLib.isSortedOrderLongsAvailable();
    }

    /** Whether the shim on this machine exports {@link #sortKeys}. */
    public static boolean isSortKeysAvailable() {
        return CudfNativeLib.isSortKeysAvailable();
    }

    /** Whether the shim on this machine exports {@link #readParquetColumns} and {@link #containedIn}. */
    public static boolean isColumnsAvailable() {
        return CudfNativeLib.isColumnsAvailable();
    }

    public static long[] parquetMetadata(String path) {
        if (!uk.ac.manchester.tornado.cudf.provider.CudfLibraryProvider.isAvailable()) {
            return (long[]) hostParquet("metadata", new Class<?>[] { String.class }, path);
        }
        return CudfNativeLib.parquetMetadata(path);
    }

    /**
     * The number of rows in each row group.
     *
     * <p>What turns a byte range -- which is how Flink hands a reader its share of a file -- into
     * the row-group range a Parquet reader can act on. A reader that guessed would read a row
     * twice or not at all, and a row count of the right total would not show it.
     */
    public static long[] parquetRowGroupRows(String path, int rowGroups) {
        if (!uk.ac.manchester.tornado.cudf.provider.CudfLibraryProvider.isAvailable()) {
            return (long[]) hostParquet("rowGroupRows", new Class<?>[] { String.class, int.class }, path, rowGroups);
        }
        return CudfNativeLib.parquetRowGroupRows(path, rowGroups);
    }

    /**
     * A footer query on the host, through tier C (tornado-portable-parquet), for a machine without
     * the cuDF shim. Reflective because tier C depends on this module, not the other way round.
     */
    private static Object hostParquet(String method, Class<?>[] types, Object... args) {
        try {
            Class<?> host = Class.forName("uk.ac.manchester.tornado.portable.parquet.HostParquet");
            return host.getMethod(method, types).invoke(null, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause() instanceof RuntimeException runtime ? runtime : new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException | LinkageError e) {
            return nativeFallback(method, args);
        }
    }

    private static Object nativeFallback(String method, Object[] args) {
        // no tier C on the module path: the shim's own error, as before
        return method.equals("metadata") ? CudfNativeLib.parquetMetadata((String) args[0]) : CudfNativeLib.parquetRowGroupRows((String) args[0], (Integer) args[1]);
    }

    /** Whether the shim on this machine exports the Parquet reader. */
    public static boolean isParquetAvailable() {
        return CudfNativeLib.isParquetAvailable();
    }

    /**
     * Reads a row-group range of a Parquet file straight into device arrays.
     *
     * <p>The reason the rest of this module exists in the shape it does. Every other primitive
     * here operates on rows that are already resident; this is how they get there without a host
     * round trip. Measured on 8M rows of 31 columns, the route it replaces costs ~17.3 ns a field
     * to decode on the CPU and ~17.0 ns a field to stage into a TornadoVM array, against ~57 ms of
     * device execution for the work itself.
     *
     * <p>Columns are named by index into the file's schema, because the caller is a planner that
     * decided positionally which columns the query needs. The operand contract is the module's
     * usual one and is <em>checked</em>: the key column is INT32, value columns are FP64, and a
     * null anywhere is refused rather than read as dense.
     *
     * <p>{@code outValues} is packed with a stride of {@code rows} -- column <em>c</em> starts at
     * element {@code c * rows} -- the same convention {@link #sortedOrderMulti} uses for its keys.
     *
     * @param rowGroupCount 0 reads the whole file; otherwise the range beginning at
     *     {@code rowGroupStart}, which is how a Flink split becomes a read
     * @param intColumn the key column's schema index, or -1 for none
     * @param rows how many rows the range holds, from {@link #parquetRowGroupRows}; the read is
     *     refused if the file disagrees, because a buffer sized for one row count and filled from
     *     another is a corruption no row count catches
     */
    public static LibraryTaskDescriptor readParquet(String path, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, IntArray outKeys,
            DoubleArray outValues) {
        return readParquet(path, rowGroupStart, rowGroupCount, intColumn, doubleColumns, rows, outKeys, outValues, Double.BYTES);
    }

    /** The same read into a {@link FloatArray}, for FP32 columns. */
    public static LibraryTaskDescriptor readParquet(String path, int rowGroupStart, int rowGroupCount, int intColumn, int[] doubleColumns, long rows, IntArray outKeys,
            FloatArray outValues) {
        return readParquet(path, rowGroupStart, rowGroupCount, intColumn, doubleColumns, rows, outKeys, outValues, Float.BYTES);
    }
}
