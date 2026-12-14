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
package uk.ac.manchester.tornado.portable;

import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;
import uk.ac.manchester.tornado.portable.kernels.PortableVectorKernels;

/**
 * Portable versions of the {@code tornado.cuvs} tasks (brute-force kNN and friends), for devices
 * without cuVS or hipVS. Outputs have the cuVS layout: {@code rows x k} int64 ids, nearest first,
 * and float32 distances in the metric's own units.
 */
public final class PortableCuVS {

    private PortableCuVS() {
    }

    /** Exact k nearest dataset rows of every query; the {@code CuVS.bruteForceKnn} task. */
    public static void bruteForceKnn(PortableGraph pg, FloatArray dataset, int nRows, int dim, FloatArray queries, int nQueries, int k, int metric, LongArray neighbors,
            FloatArray distances) {
        int length = PortableGraph.padded(nQueries);
        pg.graph().task(pg.nextTask(length), PortableVectorKernels::bruteForceKnn, pg.context(), dataset, queries, neighbors, distances, nRows, dim, nQueries, k, metric);
    }

    /**
     * The k-NN graph of the dataset, each row's own id included as cuVS returns it; the
     * {@code CuVS.allNeighbors} task. Every algorithm is answered exactly: an exact graph is a valid
     * NN-Descent result, with recall 1.
     */
    public static void allNeighbors(PortableGraph pg, FloatArray dataset, int nRows, int dim, int k, int metric, LongArray neighbors, FloatArray distances) {
        bruteForceKnn(pg, dataset, nRows, dim, dataset, nRows, k, metric, neighbors, distances);
    }
}
