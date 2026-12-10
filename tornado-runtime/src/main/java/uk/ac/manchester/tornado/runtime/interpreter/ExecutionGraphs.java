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

import java.util.HashMap;
import java.util.Map;

import uk.ac.manchester.tornado.api.exceptions.TornadoBailoutRuntimeException;
import uk.ac.manchester.tornado.runtime.common.TornadoOptions;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.graph.TornadoExecutionContext;

/**
 * The execution graphs (CUDA or HIP graphs) of one interpreter: the region being captured, if any, and
 * the instantiated graphs by id. The first execution captures the bytecodes between
 * CUDA_GRAPH_BEGIN_CAPTURE and CUDA_GRAPH_END_CAPTURE; later executions skip the region and
 * relaunch the graph.
 */
final class ExecutionGraphs {

    private final TornadoXPUDevice device;
    private final TornadoExecutionContext context;
    private final Map<Integer, Long> handles = new HashMap<>();
    private boolean capturing;

    ExecutionGraphs(TornadoXPUDevice device, TornadoExecutionContext context) {
        this.device = device;
        this.context = context;
    }

    /**
     * Whether a capture is open. Nothing may wait on an event or synchronise while it is: that
     * would invalidate the capture.
     */
    boolean isCapturing() {
        return capturing;
    }

    /** Whether any graph has been instantiated; while one has, ALLOC and DEALLOC are skipped. */
    boolean hasGraphs() {
        return !handles.isEmpty();
    }

    boolean isCaptured(int graphId) {
        return handles.containsKey(graphId);
    }

    /** One tab per log line issued inside a capture, so the captured region stands out. */
    String logIndent() {
        return capturing ? "\t" : "";
    }

    void beginCapture(StringBuilder log, int graphId) {
        if (!device.supportsExecutionGraphs()) {
            throw new TornadoBailoutRuntimeException("EXECUTION_GRAPH_BEGIN_CAPTURE bytecode reached a device that does not support execution graphs: " + device.getDeviceName());
        }
        logBytecode(log, "EXECUTION_GRAPH_BEGIN_CAPTURE", graphId);
        device.beginExecutionGraphCapture(context.getExecutionPlanId());
        capturing = true;
    }

    /**
     * Ends the capture and instantiates the graph. The capture stays open until the graph is
     * instantiated: if that fails, {@link #abortAfterFailure} abandons it.
     */
    void endCapture(StringBuilder log, int graphId) {
        logBytecode(log, "EXECUTION_GRAPH_END_CAPTURE", graphId);
        handles.put(graphId, device.endExecutionGraphCaptureAndInstantiate(context.getExecutionPlanId()));
        capturing = false;
    }

    int launch(StringBuilder log, int graphId) {
        logBytecode(log, "EXECUTION_GRAPH_LAUNCH", graphId);
        if (context.isDeviceWaitDeferred()) {
            return device.launchExecutionGraph(context.getExecutionPlanId(), handles.get(graphId), false);
        }
        return device.launchExecutionGraph(context.getExecutionPlanId(), handles.get(graphId));
    }

    void destroy(StringBuilder log, int graphId) {
        final Long handle = handles.remove(graphId);
        if (handle != null) {
            device.destroyExecutionGraph(handle);
            logBytecode(log, "EXECUTION_GRAPH_DESTROY", graphId);
        }
    }

    void destroyAll() {
        for (long handle : handles.values()) {
            device.destroyExecutionGraph(handle);
        }
        handles.clear();
    }

    /**
     * Called when an execution fails inside a capture. The capture is abandoned, so the device
     * stream is not left capturing and nothing from it is flushed into the next capture on the
     * same device. A failure of the clean-up is attached to the execution's failure as a
     * suppressed exception, so the execution's failure is the one reported.
     */
    void abortAfterFailure(Throwable failure) {
        if (!capturing) {
            return;
        }
        capturing = false;
        try {
            device.abortExecutionGraphCapture(context.getExecutionPlanId());
        } catch (RuntimeException | Error cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private static void logBytecode(StringBuilder log, String bytecode, int graphId) {
        if (TornadoOptions.LOG_BYTECODES()) {
            log.append("bc: ").append(InterpreterUtilities.debugHighLightBC(bytecode)).append(" graphId=").append(graphId).append("\n");
        }
    }
}
