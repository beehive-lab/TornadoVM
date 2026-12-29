/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2020, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.analyzer;

import static uk.ac.manchester.tornado.api.exceptions.TornadoInternalError.unimplemented;

import java.lang.invoke.SerializedLambda;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.api.common.PrebuiltTaskPackage;
import uk.ac.manchester.tornado.api.exceptions.TornadoInternalError;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.common.ValueObjectArguments;
import uk.ac.manchester.tornado.runtime.tasks.CompilableTask;
import uk.ac.manchester.tornado.runtime.tasks.PrebuiltTask;
import uk.ac.manchester.tornado.runtime.tasks.meta.ScheduleContext;

public class TaskUtils {

    public static CompilableTask scalaTask(String id, Object object, Object... args) {
        Class<?> type = object.getClass();
        Method entryPoint = null;
        for (Method m : type.getDeclaredMethods()) {
            if (m.getName().equals("apply") && !m.isSynthetic() && !m.isBridge()) {
                entryPoint = m;
                break;
            }
        }
        unimplemented("scala task");
        return createTask(null, id, entryPoint, object, false, args);
    }

    /**
     * When obtaining the method to be compiled it returns a lambda expression that
     * contains the invocation to the actual code. The actual code is an INVOKE that
     * is inside the apply method of the lambda. This method searches for the nested
     * method with the actual code to be compiled.
     *
     * @param task
     *     Input Tornado task that corresponds to the user code.
     */
    public static Method resolveMethodHandle(Object task) {
        // The kernel entry is a lambda/method-reference whose proxy is a hidden class with no
        // classfile resource, so its bytecode cannot be read reflectively. The compute Task
        // interfaces are Serializable, so resolve the implementation method through the
        // compiler-generated writeReplace() -> SerializedLambda.
        return resolveViaSerializedLambda(task);
    }

    /**
     * JDK-neutral kernel-entry resolution (every JDK from 21). The compute Task
     * interfaces are {@link java.io.Serializable}, so the compiler emits a {@code writeReplace()}
     * on each task lambda that yields a {@link SerializedLambda} describing the implementation
     * method (its declaring class, name and JVM signature). We resolve that directly to a
     * {@link Method} via core reflection, avoiding the hidden lambda-proxy bytecode.
     */
    private static Method resolveViaSerializedLambda(Object task) {
        Method writeReplace;
        try {
            writeReplace = task.getClass().getDeclaredMethod("writeReplace");
        } catch (NoSuchMethodException e) {
            // javac emits writeReplace() only when the lambda's functional interface is Serializable
            // at COMPILE time, so its absence means the application was compiled against a tornado-api
            // predating Serializable TaskN. There is no runtime fallback: the implementation method the
            // lambda targets is recorded nowhere else reachable, and the lambda proxy is a hidden class
            // with no readable classfile. Report the cause rather than the symptom.
            throw new TornadoInternalError("Kernel entry %s has no writeReplace(): this task lambda was compiled against a tornado-api release whose "
                    + "TornadoFunctions.TaskN interfaces were not Serializable. Recompile the application against this TornadoVM's tornado-api.", task.getClass().getName());
        }
        try {
            makeAccessible(writeReplace);
            Object replacement = writeReplace.invoke(task);
            if (!(replacement instanceof SerializedLambda serializedLambda)) {
                throw new TornadoInternalError("Task lambda did not serialize to a SerializedLambda: " + replacement);
            }
            ClassLoader loader = task.getClass().getClassLoader();
            Class<?> implClass = Class.forName(serializedLambda.getImplClass().replace('/', '.'), false, loader);
            Class<?>[] parameterTypes = parseParameterTypes(serializedLambda.getImplMethodSignature(), loader);
            Method implementation = findDeclaredMethod(implClass, serializedLambda.getImplMethodName(), parameterTypes);
            makeAccessible(implementation);
            return implementation;
        } catch (ReflectiveOperationException e) {
            throw new TornadoInternalError("Unable to resolve kernel entry via SerializedLambda: " + e);
        }
    }

    /**
     * The lambda belongs to the package that builds the task graph, and the kernel can be in another one: the error
     * names the package of the method that is not accessible.
     */
    private static void makeAccessible(Method method) {
        try {
            method.setAccessible(true);
        } catch (InaccessibleObjectException e) {
            Class<?> owner = method.getDeclaringClass();
            throw new TornadoRuntimeException("[ERROR] Module " + owner.getModule().getName() + " must open the packages of its task graphs and kernels to TornadoVM: add \"opens " //
                    + owner.getPackageName() + ";\" to its module-info.java", e);
        }
    }

    /** Walk the class hierarchy so implementation methods inherited from a supertype still resolve. */
    private static Method findDeclaredMethod(Class<?> start, String name, Class<?>[] parameterTypes) throws NoSuchMethodException {
        for (Class<?> c = start; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredMethod(name, parameterTypes);
            } catch (NoSuchMethodException ignored) {
                // try the superclass
            }
        }
        throw new NoSuchMethodException(start.getName() + "." + name);
    }

    /** Parse the parameter portion of a JVM method descriptor (e.g. {@code (I[JLp/C;)V}) into classes. */
    private static Class<?>[] parseParameterTypes(String methodDescriptor, ClassLoader loader) throws ClassNotFoundException {
        List<Class<?>> types = new ArrayList<>();
        int i = methodDescriptor.indexOf('(') + 1;
        int end = methodDescriptor.indexOf(')');
        while (i < end) {
            int dims = 0;
            while (methodDescriptor.charAt(i) == '[') {
                dims++;
                i++;
            }
            char c = methodDescriptor.charAt(i);
            Class<?> type;
            if (c == 'L') {
                int semicolon = methodDescriptor.indexOf(';', i);
                String binaryName = methodDescriptor.substring(i + 1, semicolon).replace('/', '.');
                type = Class.forName(binaryName, false, loader);
                i = semicolon + 1;
            } else {
                type = primitiveType(c);
                i++;
            }
            if (dims > 0) {
                type = java.lang.reflect.Array.newInstance(type, new int[dims]).getClass();
            }
            types.add(type);
        }
        return types.toArray(new Class<?>[0]);
    }

    private static Class<?> primitiveType(char descriptor) {
        return switch (descriptor) {
            case 'Z' -> boolean.class;
            case 'B' -> byte.class;
            case 'C' -> char.class;
            case 'S' -> short.class;
            case 'I' -> int.class;
            case 'J' -> long.class;
            case 'F' -> float.class;
            case 'D' -> double.class;
            default -> throw new TornadoInternalError("Unknown primitive descriptor: " + descriptor);
        };
    }

    /**
     * Creates a task for a kernel named directly by a {@link Method}, with no lambda involved.
     *
     * <p>Captured-variable extraction is skipped because there is nothing to capture: a
     * {@link Method} carries no receiver and no enclosing state, so {@code args} is the complete
     * argument list. This is the same path {@link #scalaTask} already uses.
     *
     * @param meta
     *     {@link ScheduleContext}
     * @param id
     *     Task-id
     * @param method
     *     the kernel; must be static
     * @param args
     *     arguments to the kernel, in declaration order
     */
    public static CompilableTask createMethodTask(ScheduleContext meta, String id, Method method, Object... args) {
        return createTask(meta, id, method, null, false, args);
    }

    /**
     * Creates a task for a kernel given as a lambda or a method reference.
     *
     * @param meta
     *     {@link ScheduleContext}
     * @param id
     *     Task-id
     * @param method
     *     the kernel {@code lambda} resolves to ({@link #resolveMethodHandle})
     * @param lambda
     *     the lambda; the variables it captures become the first arguments of the kernel
     * @param args
     *     arguments to the kernel, in declaration order
     */
    public static CompilableTask createLambdaTask(ScheduleContext meta, String id, Method method, Object lambda, Object... args) {
        return createTask(meta, id, method, lambda, true, args);
    }

    private static Object[] extractCapturedVariables(Object code) {
        final Class<?> type = code.getClass();
        int count = 0;
        for (Field field : type.getDeclaredFields()) {
            if (!field.getType().getName().contains("$$Lambda$") && !field.getName().contains("LAMBDA_INSTANCE$")) {
                count++;
            }
        }

        final Object[] cvs = new Object[count];
        int index = 0;
        for (Field field : type.getDeclaredFields()) {
            if (!field.getType().getName().contains("$$Lambda$") && !field.getName().contains("LAMBDA_INSTANCE$")) {
                field.setAccessible(true);
                try {
                    cvs[index] = field.get(code);
                } catch (IllegalArgumentException | IllegalAccessException e) {
                    throw new TornadoRuntimeException("Cannot read the captured variable " + field.getName() + " of a task lambda", e);
                }
                index++;
            }
        }
        return cvs;
    }

    /**
     * Marshal object from {@link PrebuiltTaskPackage} to {@link PrebuiltTask}.
     * 
     * @param meta
     *     {@link ScheduleContext}
     * @param taskPackage
     *     {@link PrebuiltTaskPackage}
     * @return {@link PrebuiltTask}
     */
    private static Class<?>[] prepend(Class<?> first, Class<?>[] rest) {
        var all = new Class<?>[rest.length + 1];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    public static PrebuiltTask createTask(ScheduleContext meta, PrebuiltTaskPackage taskPackage) {
        PrebuiltTask prebuiltTask = new PrebuiltTask(meta, //
                taskPackage.getId(), //
                taskPackage.getEntryPoint(), //
                taskPackage.getFilename(), //
                taskPackage.getArgs(),  //
                taskPackage.getAccesses());
        if (taskPackage.getAtomics() != null) {
            prebuiltTask.setAtomics(taskPackage.getAtomics());
        }
        return prebuiltTask;
    }

    private static CompilableTask createTask(ScheduleContext meta, String id, Method method, Object code, boolean extractCVs, Object... args) {
        final int numArgs;
        final Object[] cvs;

        if (extractCVs) {
            cvs = extractCapturedVariables(code);
            numArgs = cvs.length + args.length;
        } else {
            cvs = null;
            numArgs = args.length;
        }

        final Object[] parameters = new Object[numArgs];
        int index = 0;
        if (extractCVs) {
            for (Object cv : cvs) {
                parameters[index] = cv;
                index++;
            }
        }

        for (Object arg : args) {
            parameters[index] = arg;
            index++;
        }
        // Null value objects (JEP 401) are refused when the task is defined, before any device buffer
        // is allocated for them; TcArguments checks again when the kernel is compiled.
        var declared = java.lang.reflect.Modifier.isStatic(method.getModifiers()) ? method.getParameterTypes() : prepend(method.getDeclaringClass(), method.getParameterTypes());
        ValueObjectArguments.check(method, declared, parameters);
        return new CompilableTask(meta, id, method, parameters);
    }

}
