/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.runtime.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.lang.reflect.Method;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.profiler.EmptyProfiler;
import uk.ac.manchester.tornado.runtime.profiler.TimeProfiler;
import uk.ac.manchester.tornado.runtime.tasks.meta.ScheduleContext;

/**
 * Probes the per-execute profiler setup of {@link TornadoTaskGraph} without a device, through its package-private
 * test hooks. While profiling is off the graph reuses one {@link EmptyProfiler} and skips the task-name
 * registration; while it is on, every execute gets a fresh {@link TimeProfiler} with the task's method name.
 */
public class TornadoTaskGraphProfilerTest {

    /** Simple name and method name give the profiler entry {@code TestHello.add}. */
    static final class TestHello {
        static void add(int[] a, int[] b, int[] c) {
            for (int i = 0; i < c.length; i++) {
                c[i] = a[i] + b[i];
            }
        }
    }

    /** Counts the task-name lookups the profiler setup makes. */
    static final class CountingTask extends CompilableTask {
        int taskNameLookups;

        CountingTask(ScheduleContext meta, String id, Method method, Object... args) {
            super(meta, id, method, args);
        }

        @Override
        public String getTaskName() {
            taskNameLookups++;
            return super.getTaskName();
        }
    }

    private static boolean profilerAtStart;
    private static boolean profilerLogAtStart;
    private boolean savedProfiler;
    private boolean savedProfilerLog;

    @BeforeAll
    public static void recordGlobalProfilerFlags() {
        profilerAtStart = ProfilerActivation.isEnabledFromApi();
        profilerLogAtStart = ProfilerActivation.keepsReportFromApi();
    }

    /**
     * {@code enableProfiler} and {@code disableProfiler} set global options: save them here and restore them after
     * each test, so one test cannot leak into the next or into other test classes. The probes need profiling to start
     * off, which {@code -Dtornado.profiler=true} prevents, so they are skipped under that property.
     */
    @BeforeEach
    public void saveGlobalProfilerFlags() {
        savedProfiler = ProfilerActivation.isEnabledFromApi();
        savedProfilerLog = ProfilerActivation.keepsReportFromApi();
        assumeFalse(ProfilerActivation.isEnabled(), "profiling is on at start (-Dtornado.profiler=true): the probes need it off");
    }

    @AfterEach
    public void restoreGlobalProfilerFlags() {
        ProfilerActivation.disableFromApi();
        if (savedProfiler) {
            ProfilerActivation.enableFromApi(savedProfilerLog);
        }
    }

    @AfterAll
    public static void globalProfilerFlagsAreUnchanged() {
        assertEquals(profilerAtStart, ProfilerActivation.isEnabledFromApi(), "the API profiler switch should be restored");
        assertEquals(profilerLogAtStart, ProfilerActivation.keepsReportFromApi(), "the API keep-report switch should be restored");
    }

    private static CountingTask addTask(TornadoTaskGraph graph) throws NoSuchMethodException {
        Method add = TestHello.class.getDeclaredMethod("add", int[].class, int[].class, int[].class);
        CountingTask task = new CountingTask(new ScheduleContext("s0"), "t0", add, new int[4], new int[4], new int[4]);
        graph.addTaskForTest(task);
        return task;
    }

    /** The METHOD entry the profiler holds for {@code task}, read back through its JSON dump. */
    private static String methodEntry(TornadoProfiler profiler, CountingTask task) {
        profiler.registerBackend(task.getId(), "probe");
        profiler.registerDeviceID(task.getId(), "0");
        profiler.registerDeviceName(task.getId(), "probe");
        profiler.setTaskTimer(ProfilerType.TASK_KERNEL_TIME, task.getId(), 1);
        return profiler.createJson(new StringBuilder(), "s0");
    }

    @Test
    public void profilingOffReusesOneProfiler() throws NoSuchMethodException {
        TornadoTaskGraph graph = new TornadoTaskGraph("s0");
        addTask(graph);
        TornadoProfiler first = graph.setupProfilerForTest();
        TornadoProfiler second = graph.setupProfilerForTest();
        assertTrue(first instanceof EmptyProfiler, "profiling off should install an EmptyProfiler");
        assertSame(first, second, "profiling off should reuse one EmptyProfiler across executes");
    }

    @Test
    public void profilingOffSkipsTaskNameLookups() throws NoSuchMethodException {
        TornadoTaskGraph graph = new TornadoTaskGraph("s0");
        CountingTask task = addTask(graph);
        graph.setupProfilerForTest();
        graph.setupProfilerForTest();
        assertEquals(0, task.taskNameLookups, "profiling off should not register task names");
    }

    @Test
    public void offOnOffOnGivesAFreshProfilerWithTheMethodName() throws NoSuchMethodException {
        TornadoTaskGraph graph = new TornadoTaskGraph("s0");
        CountingTask task = addTask(graph);

        TornadoProfiler off1 = graph.setupProfilerForTest();
        graph.enableProfiler(ProfilerMode.SILENT);
        TornadoProfiler on1 = graph.setupProfilerForTest();
        int lookupsAfterOn1 = task.taskNameLookups;
        graph.disableProfiler();
        TornadoProfiler off2 = graph.setupProfilerForTest();
        int lookupsAfterOff2 = task.taskNameLookups;
        graph.enableProfiler(ProfilerMode.SILENT);
        TornadoProfiler on2 = graph.setupProfilerForTest();

        assertSame(off1, off2, "profiling off should reuse one EmptyProfiler");
        assertTrue(on1 instanceof TimeProfiler, "profiling on should install a TimeProfiler");
        assertTrue(on2 instanceof TimeProfiler, "profiling on should install a TimeProfiler");
        assertNotSame(on1, on2, "every execute with profiling on should get a fresh TimeProfiler");
        assertTrue(lookupsAfterOn1 > 0, "profiling on should register task names");
        assertEquals(lookupsAfterOn1, lookupsAfterOff2, "profiling off should not register task names");
        assertTrue(task.taskNameLookups > lookupsAfterOff2, "the second on should register task names again");
        String json = methodEntry(on2, task);
        assertTrue(json.contains("\"METHOD\": \"TestHello.add\""), "the second on should name the task's method: " + json);
    }
}
