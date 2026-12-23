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
package uk.ac.manchester.tornado.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class ExecutionPlanNodesTest {

    @Test
    public void testAnActionOnAPlanIsNotANewPlan() {
        var plan = new TornadoExecutionPlan();
        long plans = plan.getGlobalExecutionPlansCounter();
        TornadoExecutionPlan node = plan.withConcurrentDevices().withPlanResultsHistory();
        assertEquals(plans, plan.getGlobalExecutionPlansCounter());
        assertEquals(plan.getId(), node.getId());
    }
}
