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
package uk.ac.manchester.tornado.runtime.tasks;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

import uk.ac.manchester.tornado.api.common.TaskPackage;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task1;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task10;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task11;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task12;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task13;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task14;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task15;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task16;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task17;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task18;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task19;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task2;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task20;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task3;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task4;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task5;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task6;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task7;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task8;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task9;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;

/**
 * Runs the tasks of a task-graph as plain Java, one after the other, when they cannot run on a device.
 */
final class SequentialTaskRunner {

    private SequentialTaskRunner() {
    }

    static void run(List<TaskPackage> taskPackages) {
        for (TaskPackage taskPackage : taskPackages) {
            if (taskPackage.isMethodTask()) {
                runMethod(taskPackage);
            } else {
                runLambda(taskPackage);
            }
        }
    }

    /**
     * A method task carries no lambda, so there is no TaskN to apply and {@link #runLambda} cannot dispatch it.
     * Without this a bailout -- which is how a kernel that fails to launch is reported -- turns into "Sequential
     * Runner not supported yet. Number of parameters: -1" instead of running the kernel on the host.
     */
    private static void runMethod(TaskPackage taskPackage) {
        Method method = taskPackage.getMethod();
        try {
            method.invoke(null, taskPackage.getTaskParameters());
        } catch (IllegalAccessException e) {
            TornadoRuntimeException failure = new TornadoRuntimeException("Method task " + method + " is not accessible");
            failure.initCause(e);
            throw failure;
        } catch (InvocationTargetException e) {
            // The kernel itself threw. Unwrap so the message names the real fault rather than
            // the reflection wrapper; TornadoRuntimeException takes no cause, hence initCause.
            Throwable cause = e.getCause() == null ? e : e.getCause();
            TornadoRuntimeException failure = new TornadoRuntimeException("Method task " + method + " threw " + cause);
            failure.initCause(cause);
            throw failure;
        }
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private static void runLambda(TaskPackage taskPackage) {
        Object[] p = taskPackage.getTaskParameters();
        switch (taskPackage.getTaskType()) {
            case 0 -> ((Task) p[0]).apply();
            case 1 -> ((Task1) p[0]).apply(p[1]);
            case 2 -> ((Task2) p[0]).apply(p[1], p[2]);
            case 3 -> ((Task3) p[0]).apply(p[1], p[2], p[3]);
            case 4 -> ((Task4) p[0]).apply(p[1], p[2], p[3], p[4]);
            case 5 -> ((Task5) p[0]).apply(p[1], p[2], p[3], p[4], p[5]);
            case 6 -> ((Task6) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6]);
            case 7 -> ((Task7) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7]);
            case 8 -> ((Task8) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8]);
            case 9 -> ((Task9) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9]);
            case 10 -> ((Task10) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10]);
            case 11 -> ((Task11) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11]);
            case 12 -> ((Task12) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12]);
            case 13 -> ((Task13) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13]);
            case 14 -> ((Task14) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14]);
            case 15 -> ((Task15) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15]);
            case 16 -> ((Task16) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15], p[16]);
            case 17 -> ((Task17) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15], p[16], p[17]);
            case 18 -> ((Task18) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15], p[16], p[17], p[18]);
            case 19 -> ((Task19) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15], p[16], p[17], p[18], p[19]);
            case 20 -> ((Task20) p[0]).apply(p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15], p[16], p[17], p[18], p[19], p[20]);
            default -> throw new TornadoRuntimeException("Sequential Runner not supported yet. Number of parameters: " + taskPackage.getTaskType());
        }
    }
}
