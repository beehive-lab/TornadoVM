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
package uk.ac.manchester.tornado.api.tile;

/**
 * The results of a MathDx tile routine that returns several tiles, in the order the routine
 * documents (the C++ API's structured binding, the tuple of {@code nvmath.tile}):
 *
 * <pre>
 * TileResults solved = tc.solver().choleskySolve(a, b, FillMode.LOWER);
 * Tile x = solved.get(0);
 * Tile info = solved.get(1);
 * </pre>
 *
 * <p>
 * In a compiled kernel the routine runs once and each {@code get} reads one of its results, so the
 * index must be a compile-time constant.
 * </p>
 */
public final class TileResults {

    private final Tile[] results;

    TileResults(Tile... results) {
        this.results = results;
    }

    /**
     * @param index
     *     position of the result, from 0
     * @return that result
     */
    public Tile get(int index) {
        if (index < 0 || index >= results.length) {
            throw new IndexOutOfBoundsException("this routine has " + results.length + " results, not " + (index + 1));
        }
        return results[index];
    }

    /**
     * @return the number of results
     */
    public int size() {
        return results.length;
    }
}
