/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.runtime.common;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.List;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;

/**
 * Null value objects passed to a kernel (JEP 401 allows them; kernels do not) are refused on the host
 * by {@link ValueObjectArguments}. Needs JDK 28 or later with {@code --enable-preview} (the
 * {@code value-classes} Maven profile adds it); skipped otherwise.
 */
public class ValueObjectArgumentsTest {

    private static final String TASKS = """
            package valhalla;

            public class Tasks {
                public enum Colour { RED, GREEN }

                public value record Point(float x, float y) {
                }

                public value record Segment(Point a, Point b) {
                }

                public value record Tagged(Point p, Colour colour) {
                }

                public record IdentityPoint(float x, float y) {
                }

                public static void segment(Segment s, float[] out) {
                }

                public static void tagged(Tagged t, float[] out) {
                }

                public static void identity(IdentityPoint p, float[] out) {
                }
            }
            """;

    private static Class<?> tasks;

    @BeforeAll
    public static void compileTasks() throws IOException {
        int feature = Runtime.version().feature();
        assumeTrue(feature >= 28, "value classes need JDK 28 or later");
        var javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no system Java compiler");
        var dir = Files.createTempDirectory("tornado-value-args");
        var source = dir.resolve("src/valhalla/Tasks.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, TASKS);
        var classes = Files.createDirectories(dir.resolve("classes"));
        var errors = new StringWriter();
        var options = List.of("--release", String.valueOf(feature), "--enable-preview", "-Xlint:-preview", "-parameters", "-d", classes.toString());
        var files = javac.getStandardFileManager(null, null, null).getJavaFileObjects(source.toFile());
        assertTrue(javac.getTask(errors, null, null, options, null, files).call(), errors.toString());
        var loader = new URLClassLoader(new java.net.URL[] { classes.toUri().toURL() }, ValueObjectArgumentsTest.class.getClassLoader());
        try {
            tasks = loader.loadClass("valhalla.Tasks");
            loader.loadClass("valhalla.Tasks$Point");
        } catch (ClassNotFoundException | UnsupportedClassVersionError e) {
            assumeTrue(false, "value classes need --enable-preview: " + e);
        }
    }

    private static Class<?> nested(String name) throws ClassNotFoundException {
        return Class.forName("valhalla.Tasks$" + name, true, tasks.getClassLoader());
    }

    private static Object make(String name, Object... fields) throws ReflectiveOperationException {
        var type = nested(name);
        return type.getDeclaredConstructors()[0].newInstance(fields);
    }

    private static Method task(String name) {
        return java.util.Arrays.stream(tasks.getDeclaredMethods()).filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
    }

    private static String refused(String method, Object... arguments) {
        var m = task(method);
        return assertThrows(TornadoRuntimeException.class, () -> ValueObjectArguments.check(m, m.getParameterTypes(), arguments)).getMessage();
    }

    @Test
    public void valueClassesAreRecognised() throws ReflectiveOperationException {
        assertTrue(ValueObjectArguments.isValueClass(nested("Point")));
        assertTrue(!ValueObjectArguments.isValueClass(nested("IdentityPoint")));
    }

    @Test
    public void nullValueObjectArgument() {
        var message = refused("segment", null, new float[1]);
        assertTrue(message.contains("Tasks.segment") && message.contains("parameter s") && message.contains("is null"), message);
    }

    @Test
    public void nullNestedValueObject() throws ReflectiveOperationException {
        var message = refused("segment", make("Segment", make("Point", 1f, 2f), null), new float[1]);
        assertTrue(message.contains("field s.b") && message.contains("Point"), message);
    }

    @Test
    public void nullEnumField() throws ReflectiveOperationException {
        var message = refused("tagged", make("Tagged", make("Point", 1f, 2f), null), new float[1]);
        assertTrue(message.contains("field t.colour"), message);
    }

    @Test
    public void completeValueObjectsPass() throws ReflectiveOperationException {
        var m = task("segment");
        var s = make("Segment", make("Point", 1f, 2f), make("Point", 3f, 4f));
        assertDoesNotThrow(() -> ValueObjectArguments.check(m, m.getParameterTypes(), new Object[] { s, new float[1] }));
    }

    @Test
    public void identityClassesAreNotChecked() {
        var m = task("identity");
        assertDoesNotThrow(() -> ValueObjectArguments.check(m, m.getParameterTypes(), new Object[] { null, new float[1] }));
    }
}
