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
package uk.ac.manchester.tornado.runtime.interpreter;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.api.common.SchedulableTask;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;

/**
 * What one execution of the bytecode did, recorded as rows, one per bytecode logged, while
 * {@code tornado.print.bytecodes} or {@code tornado.dump.bytecodes.dir} is set. The interpreter
 * records facts here, and a renderer turns them into text afterwards: {@link PrettyBytecodeRenderer}
 * (a table, the default) or {@link LegacyBytecodeRenderer} (the {@code bc:} lines).
 *
 * <p>
 * The trace also follows the dependency slots: an ADD_DEPENDENCY puts the event of the bytecode
 * before it into a slot, and the next bytecode that names the slot waits on it. Each row records the
 * program counters it waited on, so the table can show what waits for what instead of slot numbers.
 */
final class BytecodeTrace {

    enum Op {
        ALLOC, DEALLOC, DEALLOC_SKIPPED, ON_DEVICE, PERSIST, //
        COPY_IN_ONCE, COPY_IN_ALWAYS, COPY_OUT, COPY_OUT_BLOCKING, STREAM_IN_ATOMIC, //
        LAUNCH, DEVICE_LAUNCH, ADD_DEPENDENCY, BARRIER, //
        GRAPH_BEGIN_CAPTURE, GRAPH_END_CAPTURE, GRAPH_LAUNCH, GRAPH_DESTROY, END
    }

    enum Status {
        NONE, TRANSFERRED, PRESENT, FREED, KEPT
    }

    /**
     * One logged bytecode.
     *
     * @param pc
     *     the index of the instruction in the decoded program
     * @param inCapture
     *     whether it was issued inside an execution-graph capture
     * @param value
     *     the event of an ADD_DEPENDENCY, the graph id of a graph bytecode, or the depth of a
     *     DEVICE_LAUNCH
     * @param text
     *     the device-launch tree line of a DEVICE_LAUNCH
     * @param waitsOn
     *     the program counters of the bytecodes whose events this one waited on
     */
    record Row(int pc, Op op, boolean inCapture, Object object, long size, long batchSize, long offset, int slot, Status status, SchedulableTask task, int value, String text,
            int[] waitsOn) {
    }

    private static final int[] NONE = new int[0];

    private final TornadoXPUDevice device;
    private final String thread;
    private final long planId;
    private final List<Object> objects;
    private final List<SchedulableTask> tasks;
    private final Map<Object, Integer> objectIndexes = new IdentityHashMap<>();
    private final List<Row> rows = new ArrayList<>();
    /** The program counters whose events sit in each dependency slot, until a bytecode waits on them. */
    private final Map<Integer, List<Integer>> pending = new HashMap<>();

    private int pc = -1;
    private int lastIssuedPc = -1;
    /** Whether the instruction at {@link #pc} is an ADD_DEPENDENCY, which issues no event of its own. */
    private boolean atDependency;
    private boolean capturing;

    BytecodeTrace(TornadoXPUDevice device, String thread, long planId, List<Object> objects) {
        this(device, thread, planId, objects, List.of());
    }

    /**
     * @param tasks
     *     the tasks the program launches, whether or not this execution runs their LAUNCH: an
     *     execution-graph replay runs only the GRAPH_LAUNCH
     */
    BytecodeTrace(TornadoXPUDevice device, String thread, long planId, List<Object> objects, List<SchedulableTask> tasks) {
        this.device = device;
        this.thread = thread;
        this.planId = planId;
        this.objects = objects;
        this.tasks = tasks;
    }

    TornadoXPUDevice device() {
        return device;
    }

    String thread() {
        return thread;
    }

    long planId() {
        return planId;
    }

    List<Row> rows() {
        return rows;
    }

    List<SchedulableTask> tasks() {
        return tasks;
    }

    /**
     * The program counter of the instruction about to run. The instruction before it counts as the
     * last one issued even when it logged nothing (the copy of an atomics object, for example), so an
     * ADD_DEPENDENCY after it names the right producer.
     */
    void at(int pc) {
        if (this.pc >= 0 && !atDependency) {
            lastIssuedPc = this.pc;
        }
        atDependency = false;
        this.pc = pc;
    }

    /** Called when an execution-graph capture opens and closes: the bytecodes in between are captured. */
    void capturing(boolean capturing) {
        this.capturing = capturing;
    }

    void alloc(Object object, long size, long batchSize) {
        add(Op.ALLOC, object, size, batchSize, 0, -1, Status.NONE, null, 0, null, false);
    }

    void dealloc(Object object, boolean freed) {
        add(Op.DEALLOC, object, 0, 0, 0, -1, freed ? Status.FREED : Status.KEPT, null, 0, null, false);
    }

    /** A DEALLOC skipped because an execution graph holds the buffers. */
    void deallocSkipped(Object object) {
        add(Op.DEALLOC_SKIPPED, object, 0, 0, 0, -1, Status.KEPT, null, 0, null, false);
    }

    void onDevice(Object object, int slot) {
        add(Op.ON_DEVICE, object, 0, 0, 0, slot, Status.NONE, null, 0, null, true);
    }

    void persist(Object object, int slot) {
        add(Op.PERSIST, object, 0, 0, 0, slot, Status.NONE, null, 0, null, true);
    }

    void copyInOnce(Object object, long size, long batchSize, long offset, int slot, boolean transferred) {
        add(Op.COPY_IN_ONCE, object, size, batchSize, offset, slot, transferred ? Status.TRANSFERRED : Status.PRESENT, null, 0, null, true);
    }

    void copyInAlways(Object object, long size, long batchSize, long offset, int slot) {
        add(Op.COPY_IN_ALWAYS, object, size, batchSize, offset, slot, Status.TRANSFERRED, null, 0, null, true);
    }

    void copyOut(Object object, long size, long batchSize, long offset, int slot) {
        add(Op.COPY_OUT, object, size, batchSize, offset, slot, Status.TRANSFERRED, null, 0, null, true);
    }

    void copyOutBlocking(Object object, long size, long batchSize, long offset, int slot) {
        add(Op.COPY_OUT_BLOCKING, object, size, batchSize, offset, slot, Status.TRANSFERRED, null, 0, null, true);
    }

    /** The upload of a task's atomics buffer, issued with its LAUNCH. */
    void streamInAtomic(Object buffer, int slot) {
        add(Op.STREAM_IN_ATOMIC, buffer, 0, 0, 0, slot, Status.TRANSFERRED, null, 0, null, false);
    }

    void launch(SchedulableTask task, long batchThreads, long offset, int slot) {
        add(Op.LAUNCH, null, 0, batchThreads, offset, slot, Status.NONE, task, 0, null, true);
    }

    /** The kernels a launched task launches from the device (CUDA Dynamic Parallelism), one row each. */
    void deviceLaunches(List<String> tree) {
        for (String line : tree) {
            final String launch = line.stripLeading();
            final int depth = (line.length() - launch.length()) / 2;
            add(Op.DEVICE_LAUNCH, null, 0, 0, 0, -1, Status.NONE, null, depth, launch.replaceFirst("^-> ", ""), false);
        }
    }

    void addDependency(int lastEvent, int slot) {
        pending.computeIfAbsent(slot, s -> new ArrayList<>()).add(lastIssuedPc);
        atDependency = true;
        rows.add(new Row(pc, Op.ADD_DEPENDENCY, capturing, null, 0, 0, 0, slot, Status.NONE, null, lastEvent, null, NONE));
    }

    void barrier(int slot) {
        add(Op.BARRIER, null, 0, 0, 0, slot, Status.NONE, null, 0, null, true);
    }

    void graph(Op op, int graphId) {
        add(op, null, 0, 0, 0, -1, Status.NONE, null, graphId, null, false);
    }

    void end() {
        add(Op.END, null, 0, 0, 0, -1, Status.NONE, null, 0, null, false);
    }

    private void add(Op op, Object object, long size, long batchSize, long offset, int slot, Status status, SchedulableTask task, int value, String text, boolean waits) {
        int[] waitsOn = NONE;
        if (waits) {
            final List<Integer> producers = pending.remove(slot);
            if (producers != null) {
                waitsOn = producers.stream().mapToInt(Integer::intValue).distinct().toArray();
            }
        }
        rows.add(new Row(pc, op, capturing, object, size, batchSize, offset, slot, status, task, value, text, waitsOn));
        if (op != Op.DEVICE_LAUNCH) {
            lastIssuedPc = pc;
        }
    }

    /** The index of an object among the plan's objects, or -1 for an object the plan does not hold (an atomics buffer). */
    int indexOf(Object object) {
        return objectIndexes.computeIfAbsent(object, o -> {
            for (int i = 0; i < objects.size(); i++) {
                if (objects.get(i) == o) {
                    return i;
                }
            }
            return -1;
        });
    }

    /** A short name for an object: its type, its index among the plan's objects and its length, e.g. {@code #2 FloatArray[1024]}. */
    static String describe(Object object, int index) {
        if (object == null) {
            return "";
        }
        final String prefix = index >= 0 ? "#" + index + " " : "";
        final Class<?> type = object.getClass();
        if (object instanceof TornadoNativeArray array) {
            return prefix + type.getSimpleName() + "[" + array.getSizeLong() + "]";
        }
        if (type.isArray()) {
            return prefix + type.getComponentType().getSimpleName() + "[" + Array.getLength(object) + "]";
        }
        return prefix + type.getSimpleName();
    }

    String describe(Object object) {
        return describe(object, indexOf(object));
    }
}
