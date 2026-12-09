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
package uk.ac.manchester.tornado.api.plan.types;

import uk.ac.manchester.tornado.api.ExecutionPlanType;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;

/**
 * The plan type returned by the deprecated {@link TornadoExecutionPlan#withCUDAGraph()}.
 *
 * @deprecated since 8.3.0. Graph capture is not CUDA-only: use {@link TornadoExecutionPlan#withGraphCapture()}, which
 *     returns {@link WithGraphCapture}. Kept so that {@code instanceof WithCUDAGraph} checks keep working.
 */
@Deprecated(since = "8.3.0")
public final class WithCUDAGraph extends ExecutionPlanType {

    public WithCUDAGraph(TornadoExecutionPlan parent) {
        super(parent);
    }

}
