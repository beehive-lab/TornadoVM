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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;

public class PlanLeakDetectorTest {

    private final List<String> reports = new CopyOnWriteArrayList<>();

    @Test
    public void testOnlyThePlanThatWasNotClosedIsReported() throws InterruptedException {
        createPlan("closed", true);
        createPlan("forgotten", false);
        for (int i = 0; i < 100 && reports.isEmpty(); i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertEquals(1, reports.size());
        assertTrue(reports.getFirst().contains("forgotten was not closed"), reports.getFirst());
        assertTrue(reports.getFirst().contains("PlanLeakDetectorTest.createPlan"), reports.getFirst());
    }

    private void createPlan(String name, boolean close) {
        var watch = PlanLeakDetector.watch(new Object(), name, reports::add);
        if (close) {
            watch.closed();
        }
    }
}
