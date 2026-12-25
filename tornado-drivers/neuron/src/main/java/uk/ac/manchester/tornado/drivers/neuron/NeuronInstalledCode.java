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
package uk.ac.manchester.tornado.drivers.neuron;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.memory.XPUBuffer;
import uk.ac.manchester.tornado.drivers.common.KernelProfiling;
import uk.ac.manchester.tornado.drivers.common.tc.TcHook;
import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;
import uk.ac.manchester.tornado.runtime.common.ProfilerActivation;
import uk.ac.manchester.tornado.runtime.common.TornadoInstalledCode;
import uk.ac.manchester.tornado.runtime.domain.DomainTree;
import uk.ac.manchester.tornado.runtime.tasks.meta.TaskDataContext;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloEmitter;
import uk.ac.manchester.tornado.tc.codegen.hlo.HloKernel;

/**
 * A kernel for a NeuronCore. The launch grid is part of the program, so there is one program per grid,
 * compiled when the kernel is first installed or launched with it.
 */
public final class NeuronInstalledCode implements TornadoInstalledCode {

    private static final int DIMENSIONS = 3;

    private record Grid(List<Long> global, List<Long> local) {
    }

    private final NeuronDeviceContext deviceContext;
    private final TcHook.TensorKernel kernel;
    private final Map<Grid, NeuronProgram> programs = new HashMap<>();
    private boolean valid = true;

    public NeuronInstalledCode(NeuronDeviceContext deviceContext, TcHook.TensorKernel kernel) {
        this.deviceContext = deviceContext;
        this.kernel = kernel;
    }

    /** Compiles and loads the program for the grid {@code meta} holds, unless it is there already. */
    public synchronized void prepare(TaskDataContext meta) {
        program(meta);
    }

    private NeuronProgram program(TaskDataContext meta) {
        var grid = grid(meta);
        var program = programs.get(grid);
        if (program == null) {
            var hlo = emit(grid);
            if (meta.isPrintKernelEnabled()) {
                System.out.println(hlo.text());
            }
            program = new NeuronProgram(hlo, NeuronCompiler.compile(hlo, meta.getCompilerFlags(TornadoVMBackendType.NEURON)), deviceContext.getDevice().core());
            programs.put(grid, program);
        }
        return program;
    }

    private HloKernel emit(Grid grid) {
        try {
            return kernel.code().tensorProgram(array(grid.global()), array(grid.local()));
        } catch (HloEmitter.UnsupportedException e) {
            throw new TornadoBailoutRuntimeException("[TC] cannot compile " + kernel.code().entryName() + " for a tensor accelerator: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new TornadoBailoutRuntimeException("[TC] cannot compile " + kernel.code().entryName() + ": internal compiler error: " + e, e);
        }
    }

    private static long[] array(List<Long> values) {
        return values.stream().mapToLong(Long::longValue).toArray();
    }

    /** The user's worker grid, or the ranges of the kernel's parallel loops; one work-item without either. */
    private Grid grid(TaskDataContext meta) {
        if (!meta.isWorkerGridAvailable()) {
            var global = new long[DIMENSIONS];
            Arrays.fill(global, 1);
            kernel.domain().ifPresent(domain -> fill(global, domain));
            return new Grid(list(global), list(global));
        }
        var worker = meta.getWorkerGrid(meta.getId());
        var offset = worker.getGlobalOffset();
        if (offset != null && Arrays.stream(offset).anyMatch(o -> o != 0)) {
            throw new TornadoRuntimeException("[ERROR] Task " + meta.getId() + ": a global offset is not supported on the Neuron backend");
        }
        var global = extend(worker.getGlobalWork());
        // Without a local size the whole grid is one group, as nothing limits a group's size.
        var local = worker.getLocalWork() == null ? global : extend(worker.getLocalWork());
        for (int d = 0; d < DIMENSIONS; d++) {
            if (local[d] <= 0 || global[d] % local[d] != 0) {
                throw new TornadoRuntimeException("[ERROR] Task " + meta.getId() + ": the global work size " + Arrays.toString(global) + " is not a multiple of the local work size "
                        + Arrays.toString(local));
            }
        }
        return new Grid(list(global), list(local));
    }

    private static void fill(long[] global, DomainTree domain) {
        for (int d = 0; d < domain.getDepth(); d++) {
            global[d] = domain.get(d).cardinality();
        }
    }

    private static long[] extend(long[] sizes) {
        var all = new long[DIMENSIONS];
        Arrays.fill(all, 1);
        System.arraycopy(sizes, 0, all, 0, Math.min(sizes.length, DIMENSIONS));
        return all;
    }

    private static List<Long> list(long[] values) {
        return Arrays.stream(values).boxed().toList();
    }

    @Override
    public int launchWithDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads, int[] waitEvents) {
        // every earlier command has finished
        return launchWithoutDependencies(executionPlanId, callWrapper, atomicSpace, meta, batchThreads);
    }

    @Override
    public synchronized int launchWithoutDependencies(long executionPlanId, KernelStackFrame callWrapper, XPUBuffer atomicSpace, TaskDataContext meta, long batchThreads) {
        if (!valid) {
            throw new TornadoRuntimeException("[ERROR] The code of task " + meta.getId() + " has been released");
        }
        if (batchThreads > 0) {
            throw new TornadoRuntimeException("[ERROR] Batch processing is not supported on the Neuron backend");
        }
        if (meta.isThreadInfoEnabled()) {
            meta.printThreadDims();
        }
        var program = program(meta);
        int event = deviceContext.run(kernel.code().entryName(), () -> program.run(callWrapper.getCallArguments()));
        if (ProfilerActivation.isEnabled()) {
            KernelProfiling.recordKernel(executionPlanId, meta, deviceContext.event(event));
        }
        return event;
    }

    @Override
    public boolean isValid() {
        return valid;
    }

    @Override
    public synchronized void invalidate() {
        if (valid) {
            valid = false;
            programs.values().forEach(NeuronProgram::close);
            programs.clear();
        }
    }
}
