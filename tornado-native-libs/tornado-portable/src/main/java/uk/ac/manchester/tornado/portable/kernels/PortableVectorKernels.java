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
package uk.ac.manchester.tornado.portable.kernels;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.LongArray;

/**
 * Vector-search kernels behind {@code PortableCuVS}. Metric codes are cuVS's: L2_EXPANDED 0
 * (squared L2), L2_SQRT_EXPANDED 1, COSINE_EXPANDED 2 ({@code 1 - cos}), L1 3, INNER_PRODUCT 6
 * (larger first).
 */
public final class PortableVectorKernels {

    private PortableVectorKernels() {
    }

    /**
     * Exact k nearest dataset rows of each query, one thread a query. The running top-k is kept
     * sorted in the query's own slice of the outputs; every thread of a work-group reads the same
     * dataset row at the same time, so the loads are broadcasts.
     */
    public static void bruteForceKnn(KernelContext ctx, FloatArray dataset, FloatArray queries, LongArray neighbors, FloatArray distances, int nRows, int dim, int nQueries, int k,
            int metric) {
        int q = ctx.globalIdx;
        if (q < nQueries) {
            int out = q * k;
            for (int s = 0; s < k; s++) {
                neighbors.set(out + s, -1L);
                distances.set(out + s, Float.POSITIVE_INFINITY);
            }
            int qBase = q * dim;
            float qNorm = 0.0f;
            if (metric == 2) {
                for (int c = 0; c < dim; c++) {
                    float x = queries.get(qBase + c);
                    qNorm += x * x;
                }
                qNorm = (float) Math.sqrt(qNorm);
            }
            for (int r = 0; r < nRows; r++) {
                int rBase = r * dim;
                float acc = 0.0f;
                float rNorm = 0.0f;
                for (int c = 0; c < dim; c++) {
                    float a = queries.get(qBase + c);
                    float b = dataset.get(rBase + c);
                    if (metric == 3) {
                        acc += Math.abs(a - b);
                    } else if (metric == 2 || metric == 6) {
                        acc += a * b;
                        rNorm += b * b;
                    } else {
                        float d = a - b;
                        acc += d * d;
                    }
                }
                // a key that sorts ascending for every metric
                float key = acc;
                if (metric == 6) {
                    key = -acc;
                } else if (metric == 2) {
                    float denom = qNorm * (float) Math.sqrt(rNorm);
                    key = denom > 0.0f ? 1.0f - acc / denom : 1.0f;
                }
                if (key < distances.get(out + k - 1)) {
                    int s = k - 1;
                    while (s > 0 && distances.get(out + s - 1) > key) {
                        distances.set(out + s, distances.get(out + s - 1));
                        neighbors.set(out + s, neighbors.get(out + s - 1));
                        s--;
                    }
                    distances.set(out + s, key);
                    neighbors.set(out + s, r);
                }
            }
            if (metric == 6 || metric == 1) {
                for (int s = 0; s < k; s++) {
                    float v = distances.get(out + s);
                    distances.set(out + s, metric == 6 ? -v : (float) Math.sqrt(v));
                }
            }
        }
    }
}
