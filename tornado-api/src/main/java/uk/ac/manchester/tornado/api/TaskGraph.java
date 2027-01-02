/*
 * Copyright (c) 2013-2024, APT Group, Department of Computer Science,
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

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import uk.ac.manchester.tornado.api.common.PrebuiltTaskPackage;
import uk.ac.manchester.tornado.api.common.TaskPackage;
import uk.ac.manchester.tornado.api.common.TornadoDevice;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task1;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.Task10;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask1;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask10;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask11;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask12;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask13;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask14;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask15;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask16;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask17;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask18;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask19;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask20;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask2;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask3;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask4;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask5;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask6;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask7;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask8;
import uk.ac.manchester.tornado.api.common.TornadoFunctions.LibraryTask9;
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
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.enums.ProfilerMode;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoTaskRuntimeException;
import uk.ac.manchester.tornado.api.runtime.ExecutorFrame;
import uk.ac.manchester.tornado.api.runtime.TornadoAPIProvider;

/**
 * Tornado Task Graph API.
 * <p>
 * Task-based parallel API to express methods to be accelerated on any OpenCL,
 * CUDA compatible device.
 * </p>
 *
 * @since v0.15
 */
public class TaskGraph implements TaskGraphInterface {

    private static final String ERROR_TASK_NAME_DUPLICATION = //
            "[TornadoVM ERROR]. There are more than 1 tasks with the same task-name. Use different a different task name for each task within " + "a TaskGraph.";

    private final String taskGraphName;
    protected TornadoTaskGraphInterface taskGraphImpl;
    protected HashSet<String> taskNames;

    public TaskGraph(String name) {
        this.taskGraphName = name;
        taskGraphImpl = TornadoAPIProvider.loadScheduleRuntime(name);
        taskNames = new HashSet<>();
    }

    /**
     * It adds a task by using a {@link TaskPackage}.
     *
     * @param taskPackage
     *     {@link uk.ac.manchester.tornado.api.common.TaskPackage}
     * @return {@link @TaskGraph}
     */
    @Override
    public TaskGraph addTask(TaskPackage taskPackage) {
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds a task whose kernel is named by a {@link Method} rather than by a method reference.
     *
     * <p>Every other {@code task} overload takes a lambda, from which the kernel is recovered
     * through the {@code SerializedLambda} the compiler emits. That works only for a method
     * reference written in source. A kernel generated at run time has no such source, so this
     * overload lets the caller name the method directly.
     *
     * <p>Two requirements, both a consequence of how the method is compiled:
     *
     * <ul>
     * <li>{@code method} must be <b>static</b>. A {@link Method} captures no receiver and no
     * enclosing variables, so every argument is passed here explicitly.
     * <li>the declaring class's bytecode must be readable as a resource from its own class loader,
     * because that is how the kernel's bytecode is obtained. A class written to disk and loaded by
     * a {@code URLClassLoader} satisfies this; a class defined only in memory does not, unless its
     * loader also serves it from {@code getResourceAsStream}.
     * </ul>
     *
     * @param id
     *     Task-id
     * @param method
     *     the kernel
     * @param args
     *     arguments to the kernel, in declaration order
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph task(String id, Method method, Object... args) {
        checkTaskName(id);
        if (method == null) {
            throw new TornadoTaskRuntimeException("The kernel method must not be null");
        }
        if (!Modifier.isStatic(method.getModifiers())) {
            throw new TornadoTaskRuntimeException(
                    "The kernel method must be static, but " + method + " is not. A Method carries "
                            + "no receiver, so an instance method has no object to be invoked on.");
        }
        addAdapted(TaskPackage.createPackage(id, method, args));
        return this;
    }

    /**
     * Adds task with no parameter.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with one argument
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph task(String id, Task code) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with one parameter.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with one argument
     * @param arg
     *     Argument to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1> TaskGraph task(String id, Task1<T1> code, T1 arg) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with two parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with two arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2> TaskGraph task(String id, Task2<T1, T2> code, T1 arg1, T2 arg2) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Add task with three parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with three arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3> TaskGraph task(String id, Task3<T1, T2, T3> code, T1 arg1, T2 arg2, T3 arg3) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with four parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with four arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4> TaskGraph task(String id, Task4<T1, T2, T3, T4> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with five parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with five arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5> TaskGraph task(String id, Task5<T1, T2, T3, T4, T5> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with six parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with six arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6> TaskGraph task(String id, Task6<T1, T2, T3, T4, T5, T6> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with seven parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with seven arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7> TaskGraph task(String id, Task7<T1, T2, T3, T4, T5, T6, T7> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with eight parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with eight arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8> TaskGraph task(String id, Task8<T1, T2, T3, T4, T5, T6, T7, T8> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with nine parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with nine arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9> TaskGraph task(String id, Task9<T1, T2, T3, T4, T5, T6, T7, T8, T9> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8,
            T9 arg9) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * Adds task with 10 parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with 10 arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @param arg10
     *     Argument 10 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10> TaskGraph task(String id, Task10<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7,
            T8 arg8, T9 arg9, T10 arg10) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * It creates a task with 11 parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with 10 arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @param arg10
     *     Argument 10 to the method
     * @param arg11
     *     Argument 11 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11> TaskGraph task(String id, Task11<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6,
            T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * It creates a task with 12 parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with 10 arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @param arg10
     *     Argument 10 to the method
     * @param arg11
     *     Argument 11 to the method
     * @param arg12
     *     Argument 12 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12> TaskGraph task(String id, Task12<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5,
            T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * It creates a task with 13 parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with 10 arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @param arg10
     *     Argument 10 to the method
     * @param arg11
     *     Argument 11 to the method
     * @param arg12
     *     Argument 12 to the method
     * @param arg13
     *     Argument 13 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13> TaskGraph task(String id, Task13<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4,
            T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * It creates a task with 14 parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with 10 arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @param arg10
     *     Argument 10 to the method
     * @param arg11
     *     Argument 11 to the method
     * @param arg12
     *     Argument 12 to the method
     * @param arg13
     *     Argument 13 to the method
     * @param arg14
     *     Argument 14 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14> TaskGraph task(String id, Task14<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14> code, T1 arg1, T2 arg2, T3 arg3,
            T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14);
        addAdapted(taskPackage);
        return this;
    }

    /**
     * It creates a task with 15 parameters.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to an existing Java method with 15 arguments
     * @param arg1
     *     Argument 1 to the method
     * @param arg2
     *     Argument 2 to the method
     * @param arg3
     *     Argument 3 to the method
     * @param arg4
     *     Argument 4 to the method
     * @param arg5
     *     Argument 5 to the method
     * @param arg6
     *     Argument 6 to the method
     * @param arg7
     *     Argument 7 to the method
     * @param arg8
     *     Argument 8 to the method
     * @param arg9
     *     Argument 9 to the method
     * @param arg10
     *     Argument 10 to the method
     * @param arg11
     *     Argument 11 to the method
     * @param arg12
     *     Argument 12 to the method
     * @param arg13
     *     Argument 13 to the method
     * @param arg14
     *     Argument 14 to the method
     * @param arg15
     *     Argument 15 to the method
     * @return {@link TaskGraph}
     */
    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15> TaskGraph task(String id, Task15<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15> code, T1 arg1, T2 arg2,
            T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15);
        addAdapted(taskPackage);
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16> TaskGraph task(String id,
            Task16<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11,
            T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16);
        addAdapted(taskPackage);
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17> TaskGraph task(String id,
            Task17<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10,
            T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17);
        addAdapted(taskPackage);
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18> TaskGraph task(String id,
            Task18<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10,
            T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17, T18 arg18) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17, arg18);
        addAdapted(taskPackage);
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19> TaskGraph task(String id,
            Task19<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9,
            T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17, T18 arg18, T19 arg19) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17, arg18, arg19);
        addAdapted(taskPackage);
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19, T20> TaskGraph task(String id,
            Task20<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19, T20> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9,
            T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17, T18 arg18, T19 arg19, T20 arg20) {
        checkTaskName(id);
        TaskPackage taskPackage = TaskPackage.createPackage(id, code, arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17, arg18, arg19,
                arg20);
        addAdapted(taskPackage);
        return this;
    }

    /**
     *
     * @param id
     *     String that represents the task-id.
     * @param entryPoint
     *     Name of the kernel to be launched on the target device.
     * @param filename
     *     String that represents the path to the native source (e.g., the OpenCL C kernel).
     * @param accessorParameters
     *     {@link AccessorParameters} with the type of accessor for each of the input parameters to the low-level kernel.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph prebuiltTask(String id, String entryPoint, String filename, AccessorParameters accessorParameters) {
        checkTaskName(id);
        TaskPackage prebuiltTask = TaskPackage.createPrebuiltTask(id, entryPoint, filename, accessorParameters);
        taskGraphImpl.addPrebuiltTask(prebuiltTask);
        return this;
    }

    /**
     * Add a pre-built OpenCL task into a task-schedule with atomics region.
     *
     * @param id
     *     Task-id
     * @param entryPoint
     *     Kernel's name of the entry point
     * @param filename
     *     Input OpenCL C Kernel
     * @param accessorParameters
     *     {@link AccessorParameters} with the type of accessor for each of the input parameters to the low-level kernel.
     * @param atomics
     *     Atomics region.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph prebuiltTask(String id, String entryPoint, String filename, AccessorParameters accessorParameters, int[] atomics) {
        checkTaskName(id);
        PrebuiltTaskPackage prebuiltTask = TaskPackage.createPrebuiltTask(id, entryPoint, filename, accessorParameters);
        prebuiltTask.withAtomics(atomics);
        taskGraphImpl.addPrebuiltTask(prebuiltTask);
        return this;
    }

    /**
     * Adds a library task with one parameter. Library tasks invoke functions from
     * external native libraries (e.g., NVIDIA cuBLAS) within a task graph.
     *
     * @param id
     *     Task-id
     * @param code
     *     Reference to a library binding factory method (e.g., {@code CuBlas::cublasSgemv})
     * @return {@link TaskGraph}
     */
    @Override
    public <T1> TaskGraph libraryTask(String id, LibraryTask1<T1> code, T1 arg1) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1));
        return this;
    }

    @Override
    public <T1, T2> TaskGraph libraryTask(String id, LibraryTask2<T1, T2> code, T1 arg1, T2 arg2) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2));
        return this;
    }

    @Override
    public <T1, T2, T3> TaskGraph libraryTask(String id, LibraryTask3<T1, T2, T3> code, T1 arg1, T2 arg2, T3 arg3) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3));
        return this;
    }

    @Override
    public <T1, T2, T3, T4> TaskGraph libraryTask(String id, LibraryTask4<T1, T2, T3, T4> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5> TaskGraph libraryTask(String id, LibraryTask5<T1, T2, T3, T4, T5> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6> TaskGraph libraryTask(String id, LibraryTask6<T1, T2, T3, T4, T5, T6> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7> TaskGraph libraryTask(String id, LibraryTask7<T1, T2, T3, T4, T5, T6, T7> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8> TaskGraph libraryTask(String id, LibraryTask8<T1, T2, T3, T4, T5, T6, T7, T8> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7,
            T8 arg8) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9> TaskGraph libraryTask(String id, LibraryTask9<T1, T2, T3, T4, T5, T6, T7, T8, T9> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7,
            T8 arg8, T9 arg9) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10> TaskGraph libraryTask(String id, LibraryTask10<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5,
            T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11> TaskGraph libraryTask(String id, LibraryTask11<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4,
            T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12> TaskGraph libraryTask(String id, LibraryTask12<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12> code, T1 arg1, T2 arg2, T3 arg3,
            T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13> TaskGraph libraryTask(String id, LibraryTask13<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13> code, T1 arg1, T2 arg2,
            T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14> TaskGraph libraryTask(String id, LibraryTask14<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14> code, T1 arg1,
            T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15> TaskGraph libraryTask(String id, LibraryTask15<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15> code,
            T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16> TaskGraph libraryTask(String id,
            LibraryTask16<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10,
            T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17> TaskGraph libraryTask(String id,
            LibraryTask17<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9, T10 arg10,
            T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18> TaskGraph libraryTask(String id,
            LibraryTask18<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9,
            T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17, T18 arg18) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17, arg18));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19> TaskGraph libraryTask(String id,
            LibraryTask19<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8, T9 arg9,
            T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17, T18 arg18, T19 arg19) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17, arg18, arg19));
        return this;
    }

    @Override
    public <T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19, T20> TaskGraph libraryTask(String id,
            LibraryTask20<T1, T2, T3, T4, T5, T6, T7, T8, T9, T10, T11, T12, T13, T14, T15, T16, T17, T18, T19, T20> code, T1 arg1, T2 arg2, T3 arg3, T4 arg4, T5 arg5, T6 arg6, T7 arg7, T8 arg8,
            T9 arg9, T10 arg10, T11 arg11, T12 arg12, T13 arg13, T14 arg14, T15 arg15, T16 arg16, T17 arg17, T18 arg18, T19 arg19, T20 arg20) {
        checkTaskName(id);
        taskGraphImpl.addLibraryTask(id, code.apply(arg1, arg2, arg3, arg4, arg5, arg6, arg7, arg8, arg9, arg10, arg11, arg12, arg13, arg14, arg15, arg16, arg17, arg18, arg19, arg20));
        return this;
    }

    /**
     * Obtains the task-schedule name that was assigned.
     *
     * @return {@link String}
     */
    @Override
    public String getTaskGraphName() {
        return taskGraphName;
    }

    /**
     * Tag a set of objects (Java objects) to be transferred to the device. There
     * are three modes:
     *
     * <p>
     * {@link uk.ac.manchester.tornado.api.enums.DataTransferMode#FIRST_EXECUTION}:
     * it transfers data only the first execution of the task-graph (READ ONLY)
     * </p>
     *
     * </p>
     * {@link uk.ac.manchester.tornado.api.enums.DataTransferMode#EVERY_EXECUTION}:
     * it transfers data for every execution of the task-graph (READ/WRITE)
     * </p>
     *
     * @param mode
     *     A mode from
     *     {@link uk.ac.manchester.tornado.api.enums.DataTransferMode}
     * @param objects
     *     List of Java objects (usually arrays) to be transferred to the
     *     device.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph transferToDevice(final int mode, Object... objects) {
        taskGraphImpl.transferToDevice(mode, ObjectAdapters.adapt(objects));
        return this;
    }

    /**
     * Tag a set of objects to be used directly from the device. It requires
     * objects to be tagged as persisted objects from a previous taskgraph.
     * This method ensures that the specified objects are consumed from the device
     * and are not copied from the host.
     *
     * @param uniqueTaskGraphName
     *     A unique identifier for the task graph.
     * @param objects
     *     List of Java objects (usually arrays) to be consumed from the device.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph consumeFromDevice(String uniqueTaskGraphName, Object... objects) {
        taskGraphImpl.consumeFromDevice(uniqueTaskGraphName, ObjectAdapters.adapt(objects));
        return this;
    }

    @Override
    public TaskGraph consumeFromDevice(Object... objects) {
        taskGraphImpl.consumeFromDevice(this.taskGraphName, ObjectAdapters.adapt(objects));
        return this;
    }

    /**
     * Uses objects directly from the device buffers of a task-graph of another execution plan, which
     * persisted them ({@link #persistOnDevice(Object...)}) and has executed at least once: nothing is
     * copied through the host. The objects are the same Java objects the producer uses. Both plans
     * run on the same device.
     *
     * <p>
     * Every execution of this graph reads what the producer's latest execution left in those
     * buffers. The producer owns them: closing this plan leaves them allocated, and the producer's
     * plan must stay open while this one runs.
     * </p>
     *
     * @param producer
     *     The task-graph, of another plan, that persisted the objects.
     * @param objects
     *     List of Java objects (usually arrays) to be consumed from the producer's device buffers.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph consumeFromDevice(ImmutableTaskGraph producer, Object... objects) {
        taskGraphImpl.consumeFromDevice(producer.getTaskGraphImplementation(), ObjectAdapters.adapt(objects));
        return this;
    }

    /**
     * Consumes existing native-array storage in place on a device that shares memory with the host,
     * without allocating a device buffer or copying the contents. Unlike
     * {@link #consumeFromDevice(Object...)}, no producing task graph is required. Use
     * {@link TornadoDevice#isUnifiedMemorySupported()} to choose between this declaration and an
     * ordinary transfer, and {@link TornadoDevice#isOnUnifiedMemory(Object)} to check a single array.
     *
     * <p>Use this declaration for eligible host-backed arrays. Device views of foreign buffers use
     * {@link TornadoExecutionPlan#bindDeviceBuffer(uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray, long, long)}
     * instead, including shared Metal buffers that the CPU can access. Device views are excluded
     * from consumption by this API contract, not by the physical location of their buffers.
     *
     * <p>Storage requirements, checked when the plan compiles:
     * <ul>
     * <li>each object is a {@code TornadoNativeArray} that every task only reads;</li>
     * <li>its memory is owned by {@code Arena.ofAuto()}, so it cannot be freed while a device uses it;
     * closeable arenas and foreign or global segments are refused;</li>
     * <li>on Metal, the memory is a mapped file, or it starts on a page boundary and contains whole
     * pages.</li>
     * </ul>
     *
     * <p>The storage must stay unchanged until every consuming plan is
     * closed. CPU reads are allowed; the caller must prevent writes through other aliases. Plan
     * closure releases the device binding, never the storage.
     *
     * <p>Within a plan, transfers, device writes and overlapping ordinary buffers conflict with this
     * declaration. The overlap check only covers host storage: a device view exposes no host
     * {@code MemorySegment} to compare, so the caller must ensure that the device buffer bound to a
     * view does not overlap consumed storage, including when it uses shared Metal storage.
     * Memory chunking, reductions, execution-graph capture, intra-plan concurrency and
     * per-task device selection are not supported. Every failure raises an error; TornadoVM never
     * falls back to copying or to sequential Java. A device or storage that cannot be consumed raises
     * {@code TornadoUnifiedMemoryNotSupported}, naming the requirement that is not met.
     *
     * @param objects
     *     native arrays whose existing storage is consumed
     * @return this task graph
     */
    @Override
    public TaskGraph consumeFromUnifiedMemory(Object... objects) {
        taskGraphImpl.consumeFromUnifiedMemory(ObjectAdapters.adapt(objects));
        return this;
    }

    /**
     * Tag a set of objects (Java objects) to be transferred from the device to the
     * host after the execution completes. There are two modes:
     *
     * <p>
     * {@link uk.ac.manchester.tornado.api.enums.DataTransferMode#EVERY_EXECUTION}:
     * transfers data for every execution of the task-graph (WRITE only)
     * </p>
     *
     * </p>
     * {@link uk.ac.manchester.tornado.api.enums.DataTransferMode#UNDER_DEMAND}: it
     * transfers data only under demand. Data are not transferred unless the
     * execution-plan, an {@link TornadoExecutionPlan} object, invokes the
     * `transferToHost` function. This is used for optimization of data transfers.
     * </p>
     *
     * @param mode
     *     A mode from
     *     {@link uk.ac.manchester.tornado.api.enums.DataTransferMode}
     * @param objects
     *     List of Java objects (usually arrays) to be transferred to the
     *     device.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph transferToHost(final int mode, Object... objects) {
        taskGraphImpl.transferToHost(mode, ObjectAdapters.adapt(objects));
        return this;
    }

    /**
     * Tags a set of objects to persist on the device without transferring them
     * back to the host after execution.
     *
     * <p>
     * This method marks the objects as available on the device for future taskGraph
     * executions without redundant data transfers. Data is not transferred to
     * the host unless explicitly requested via the execution plan.
     * </p>
     *
     * @param objects
     *     List of Java objects (usually arrays) to persist on the device.
     * @return {@link TaskGraph}
     */
    @Override
    public TaskGraph persistOnDevice(Object... objects) {
        taskGraphImpl.transferToHost(DataTransferMode.UNDER_DEMAND, ObjectAdapters.adapt(objects));
        return this;
    }

    /**
     * Function that closes a task-graph definition and creates an immutable
     * task-graph ready for execution.
     *
     * @return {@link ImmutableTaskGraph}
     */
    @Override
    public ImmutableTaskGraph snapshot() {
        TaskGraph cloneTaskGraph = new TaskGraph(this.getTaskGraphName());
        cloneTaskGraph.taskGraphImpl = this.taskGraphImpl.createImmutableTaskGraph();
        cloneTaskGraph.taskNames = this.taskNames;
        return new ImmutableTaskGraph(cloneTaskGraph);
    }

    void withoutMemoryLimit() {
        taskGraphImpl.withoutMemoryLimit();
    }

    private void checkTaskName(String id) {
        if (taskNames.contains(id)) {
            throw new TornadoTaskRuntimeException(ERROR_TASK_NAME_DUPLICATION);
        }
        taskNames.add(id);
    }

    void withDevice(TornadoDevice device) {
        taskGraphImpl.setDevice(device);
    }

    void withDevice(String taskName, TornadoDevice device) {
        taskGraphImpl.setDevice(taskName, device);
    }

    void batch(String batchSize) {
        taskGraphImpl.withBatch(batchSize);
    }

    void withMemoryLimit(String memoryLimit) {
        taskGraphImpl.withMemoryLimit(memoryLimit);
    }

    void execute(ExecutorFrame executionPackage) {
        taskGraphImpl.execute(executionPackage).waitOn();
    }

    /**
     * Runs the graph, possibly without waiting for the device; the caller waits with
     * {@link TornadoTaskGraphInterface#waitOn()} on the returned graph.
     */
    TornadoTaskGraphInterface executeWithoutWaiting(ExecutorFrame executionPackage) {
        return taskGraphImpl.executeDeferringWait(executionPackage);
    }

    /** Waits for the device work of this graph's last execution. */
    void waitOn() {
        taskGraphImpl.waitOn();
    }

    void withPreCompilation(ExecutorFrame executionPackage) {
        taskGraphImpl.withPreCompilation(executionPackage);
    }

    void withCUDAGraph() {
        taskGraphImpl.withCUDAGraph();
    }

    void withCUDAPendingLaunchCount(int count) {
        taskGraphImpl.withCUDAPendingLaunchCount(count);
    }

    void withIntraPlanConcurrency() {
        taskGraphImpl.withIntraPlanConcurrency();
    }

    void withoutIntraPlanConcurrency() {
        taskGraphImpl.withoutIntraPlanConcurrency();
    }

    void withStagedTransfers() {
        taskGraphImpl.withStagedTransfers();
    }

    void withoutStagedTransfers() {
        taskGraphImpl.withoutStagedTransfers();
    }

    void dumpProfiles() {
        taskGraphImpl.dumpProfiles();
    }

    void clearProfiles() {
        taskGraphImpl.clearProfiles();
    }

    void freeDeviceMemory() {
        taskGraphImpl.freeDeviceMemory();
    }

    void resetDevice(long executionPlanId) {
        taskGraphImpl.resetDevice(executionPlanId);
    }

    void syncRuntimeTransferToHost(Object... objects) {
        taskGraphImpl.syncRuntimeTransferToHost(objects);
    }

    void syncRuntimeTransferToHost(Object object, long offset, long partialCopySize) {
        taskGraphImpl.syncRuntimeTransferToHost(object, offset, partialCopySize);
    }

    TornadoDevice getDevice() {
        return taskGraphImpl.getDevice();
    }

    void useDefaultThreadScheduler(boolean use) {
        taskGraphImpl.useDefaultThreadScheduler(use);
    }

    boolean isFinished() {
        return taskGraphImpl.isFinished();
    }

    void transferDataToDevice(ExecutorFrame executionPackage) {
        taskGraphImpl.transferDataToDevice(executionPackage);
    }

    void transferDataToDevice(ExecutorFrame executionPackage, Object... objects) {
        taskGraphImpl.transferDataToDevice(executionPackage, objects);
    }

    public Set<Object> getArgumentsLookup() {
        return taskGraphImpl.getArgumentsLookup();
    }

    // *************************************************
    // Profiler Interface
    // *************************************************
    long getTotalTime() {
        return taskGraphImpl.getTotalTime();
    }

    long getCompileTime() {
        return taskGraphImpl.getCompileTime();
    }

    long getTornadoCompilerTime() {
        return taskGraphImpl.getTornadoCompilerTime();
    }

    long getDriverInstallTime() {
        return taskGraphImpl.getDriverInstallTime();
    }

    long getDataTransfersTime() {
        return taskGraphImpl.getDataTransfersTime();
    }

    long getWriteTime() {
        return taskGraphImpl.getDeviceWriteTime();
    }

    long getReadTime() {
        return taskGraphImpl.getDeviceReadTime();
    }

    long getDataTransferDispatchTime() {
        return taskGraphImpl.getDataTransferDispatchTime();
    }

    long getKernelDispatchTime() {
        return taskGraphImpl.getKernelDispatchTime();
    }

    long getDeviceKernelTime() {
        return taskGraphImpl.getDeviceKernelTime();
    }

    long getTotalBytesCopyIn() {
        return taskGraphImpl.getTotalBytesCopyIn();
    }

    long getTotalBytesCopyOut() {
        return taskGraphImpl.getTotalBytesCopyOut();
    }

    protected String getProfileLog() {
        return taskGraphImpl.getProfileLog();
    }

    void enableProfiler(ProfilerMode profilerMode) {
        taskGraphImpl.enableProfiler(profilerMode);
    }

    void withConcurrentDevices() {
        taskGraphImpl.withConcurrentDevices();
    }

    void withoutConcurrentDevices() {
        taskGraphImpl.withoutConcurrentDevices();
    }

    void withThreadInfo() {
        taskGraphImpl.withThreadInfo();
    }

    void withoutThreadInfo() {
        taskGraphImpl.withoutThreadInfo();
    }

    void withPrintKernel() {
        taskGraphImpl.withPrintKernel();
    }

    void withoutPrintKernel() {
        taskGraphImpl.withoutPrintKernel();
    }

    void withCompilerFlags(TornadoVMBackendType backendType, String compilerFlags) {
        taskGraphImpl.withCompilerFlags(backendType, compilerFlags);
    }

    void withStrictFloatingPoint() {
        taskGraphImpl.withStrictFloatingPoint();
    }

    void withDynamicShapes() {
        taskGraphImpl.withDynamicShapes();
    }

    void withGridScheduler(GridScheduler gridScheduler) {
        taskGraphImpl.withGridScheduler(gridScheduler);
    }

    long getTotalBytesTransferred() {
        return taskGraphImpl.getTotalBytesTransferred();
    }

    long getTotalDeviceMemoryUsage() {
        return taskGraphImpl.getTotalDeviceMemoryUsage();
    }

    long getCurrentDeviceMemoryUsage() {
        return taskGraphImpl.getCurrentDeviceMemoryUsage();
    }

    void mapOnDeviceMemoryRegion(Object destArray, Object srcArray, long offset, TornadoTaskGraphInterface taskGraphSrc) {
        taskGraphImpl.mapOnDeviceMemoryRegion(destArray, srcArray, offset, taskGraphSrc);
    }

    void setPlanTaskGraphs(java.util.List<TornadoTaskGraphInterface> planTaskGraphs) {
        taskGraphImpl.setPlanTaskGraphs(planTaskGraphs);
    }

    TornadoTaskGraphInterface getTaskGraphImplementation() {
        return taskGraphImpl;
    }

    void setLastExecutedTaskGraph(TornadoTaskGraphInterface lastExecutedTaskGraph) {
        taskGraphImpl.setLastExecutedTaskGraph(lastExecutedTaskGraph);
    }

    public Collection<?> getOutputs() {
        return taskGraphImpl.getOutputs();
    }

    TornadoTaskGraphInterface getTaskGraphImpl() {
        return taskGraphImpl;
    }

    public boolean isGridRegistered() {
        return taskGraphImpl.isGridRegistered();
    }

    /**
     * @deprecated Use {@link TornadoExecutionPlan#withIntraPlanConcurrency()} instead.
     */
    @Deprecated
    public TaskGraph withCUDAStreams() {
        taskGraphImpl.withIntraPlanConcurrency();
        return this;
    }

    /**
     * @deprecated Use {@link TornadoExecutionPlan#withoutIntraPlanConcurrency()} instead.
     */
    @Deprecated
    public TaskGraph withoutCUDAStreams() {
        taskGraphImpl.withoutIntraPlanConcurrency();
        return this;
    }


    /** Adds a task, its arguments adapted by the installed {@link ObjectAdapter}s. */
    private void addAdapted(TaskPackage taskPackage) {
        ObjectAdapters.adaptTask(taskPackage);
        taskGraphImpl.addTask(taskPackage);
    }
}
