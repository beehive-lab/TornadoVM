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
package uk.ac.manchester.tornado.portable.parquet;

import java.io.IOException;
import java.util.List;

import uk.ac.manchester.tornado.portable.parquet.HostColumns.Column;

/**
 * Where the host tier reads Parquet from: footers, row-group sizes, schema names and the values of
 * columns, as {@link HostColumns} takes them. {@link HostReaders} picks the implementation.
 */
public interface HostReader {

    /** Total rows, row groups and top-level columns, as {@code Cudf.parquetMetadata}. */
    long[] metadata(String path) throws IOException;

    /** The rows of each row group, as {@code Cudf.parquetRowGroupRows}. */
    long[] rowGroupRows(String path, int capacity) throws IOException;

    /** The top-level column names of a file's schema, by index. */
    List<String> schemaNames(String path) throws IOException;

    /**
     * The named columns of the row groups {@code rowGroupStart..} ({@code rowGroupCount} of them, 0
     * for all) of one file, classified into cuDF types; an unreadable column's type is
     * {@code UNSUPPORTED}.
     *
     * @param what the operation, for refusals' messages
     */
    Column[] readFile(String path, int rowGroupStart, int rowGroupCount, List<String> names, String what) throws IOException;
}
