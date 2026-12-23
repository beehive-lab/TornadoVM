/*
 * Copyright (c) 2013-2023, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.api.utils;

import uk.ac.manchester.tornado.api.types.HalfFloat;

import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TornadoAPIUtils {

    public static final int ONE_GIGABYTE = 1024 * 1024 * 1024;
    public static final int ONE_MEGABYTE = 1024 * 1024;
    public static final int ONE_KILOBYTE = 1024;

    private static final Map<Class<?>, Class<?>> UNBOXED = unboxedClasses();

    private TornadoAPIUtils() {
    }

    private static Map<Class<?>, Class<?>> unboxedClasses() {
        Map<Class<?>, Class<?>> classes = new HashMap<>();
        for (Class<?> primitive : List.of(boolean.class, byte.class, char.class, short.class, int.class, long.class, float.class, double.class)) {
            classes.put(MethodType.methodType(primitive).wrap().returnType(), primitive);
        }
        return classes;
    }

    /**
     * The number of bytes in a text such as {@code "512"}, {@code "512B"} or {@code "64MB"}. The units are powers of 1024.
     *
     * @throws NumberFormatException
     *     if there is no whole number before the unit
     */
    public static long parseSize(String size) {
        if (!size.endsWith("B")) {
            return Long.parseLong(size);
        }
        final String number = size.substring(0, size.length() - 1);
        final int prefix = number.isEmpty() ? -1 : "KMGTPE".indexOf(number.charAt(number.length() - 1));
        if (prefix < 0) {
            return Long.parseLong(number);
        }
        return Long.parseLong(number.substring(0, number.length() - 1)) << (10 * (prefix + 1));
    }

    /**
     * A byte count with one decimal and a unit prefix: {@code "1.5 MB"} in SI units (powers of 1000),
     * {@code "1.4 MiB"} in binary units (powers of 1024). Counts below one unit stay in bytes
     * ({@code "512 B"}).
     *
     * @param bytes
     *     number of bytes
     * @param si
     *     units (true if 1000, false if 1024).
     *
     * @return the formatted size
     */
    public static String humanReadableByteCount(long bytes, boolean si) {
        final int base = si ? 1000 : 1024;
        if (bytes < base) {
            return bytes + " B";
        }
        final String prefixes = si ? "kMGTPE" : "KMGTPE";
        double value = bytes;
        int prefix = -1;
        while (value >= base && prefix < prefixes.length() - 1) {
            value /= base;
            prefix++;
        }
        return String.format("%.1f %c%sB", value, prefixes.charAt(prefix), si ? "" : "i");
    }

    public static String humanReadableFreq(int freq) {
        final int unit = 1000;
        if (freq < unit) {
            return freq + " MHz";
        }
        final int exp = (int) (Math.log(freq) / Math.log(unit));
        final char pre = "GT".charAt(exp - 1);
        return String.format("%.1f %sHz", freq / Math.pow(unit, exp), pre);
    }

    public static String formatBytes(final long bytes) {
        if (bytes >= ONE_GIGABYTE) {
            return String.format("%.2f GB", (double) bytes / ONE_GIGABYTE);
        } else if (bytes >= ONE_MEGABYTE) {
            return String.format("%.2f MB", (double) bytes / ONE_MEGABYTE);
        } else if (bytes >= ONE_KILOBYTE) {
            return String.format("%.2f KB", (double) bytes / ONE_KILOBYTE);
        }
        return bytes + " B";
    }

    public static String formatBytesPerSecond(final double bytes) {
        if (bytes >= ONE_GIGABYTE) {
            return String.format("%.2f GB/s", bytes / ONE_GIGABYTE);
        } else if (bytes >= ONE_MEGABYTE) {
            return String.format("%.2f MB/s", bytes / ONE_MEGABYTE);
        } else if (bytes >= ONE_KILOBYTE) {
            return String.format("%.2f KB/s", bytes / ONE_KILOBYTE);
        }
        return String.format("%f B/s", bytes);
    }

    /**
     * Returns true if object is a boxed type.
     *
     * @param obj
     *     Object
     *
     * @return boolean
     */
    public static boolean isBoxedPrimitive(final Object obj) {
        return obj instanceof HalfFloat || obj != null && isBoxedPrimitiveClass(obj.getClass());
    }

    /**
     * Returns true if object is a boxed type.
     *
     * @param clazz
     *     Class
     *
     * @return boolean
     */
    public static boolean isBoxedPrimitiveClass(final Class<?> clazz) {
        return clazz == HalfFloat.class || UNBOXED.containsKey(clazz);
    }

    /**
     * Returns true if object is a boxed type.
     *
     * @param clazz
     *     Class
     *
     * @return {@link Class<?>}
     */
    public static Class<?> toUnboxedPrimitiveClass(final Class<?> clazz) {
        return UNBOXED.getOrDefault(clazz, clazz);
    }

    /**
     * determines whether a given array is composed of primitives or objects.
     *
     * @param type
     *     type to check
     *
     * @return true if the array is composed of a primitive type
     */
    public static boolean isPrimitiveArray(Class<?> type) {
        Class<?> componentType = type.getComponentType();
        while (componentType.isArray()) {
            componentType = componentType.getComponentType();
        }
        return componentType.isPrimitive() || isBoxedPrimitive(componentType);
    }

    public static void printBuffer(ByteBuffer buffer) {

        System.out.printf("buffer : position=%d, remaining=%d, capacity=%d, limit=%d\n", buffer.position(), buffer.remaining(), buffer.capacity(), buffer.limit());
        System.out.printf("array  : length=%d, offset=%d\n", buffer.array().length, buffer.arrayOffset());
        System.out.printf("%-8s: ", "Index");
        for (int i = 0; i < 8; i++) {
            System.out.printf("%-8d ", i * 4);
        }
        System.out.println();
        System.out.println();

        System.out.printf("");
        for (int i = 0; i < buffer.remaining(); i += 32) {
            System.out.printf("%-8d: ", i);
            for (int j = 0; j < 32; j += 4) {
                for (int k = 0; k < 4; k++) {
                    if ((i + j + k) < buffer.remaining()) {
                        final byte b = buffer.get(i + j + k);
                        System.out.printf("%02x", b);
                    } else {
                        System.out.printf("%2s", "..");
                    }
                }
                System.out.printf(" ");
            }
            System.out.println();
        }
        System.out.println();
    }

    public static void printBuffer(final ByteBuffer buffer, final int start, final int len) {

        System.out.printf("Index : ");
        for (int i = 0; i < 5; i++) {
            System.out.printf(" %8d", i);
        }
        System.out.println();

        System.out.printf("Buffer: ");
        for (int i = 0; i < len; i++) {
            System.out.printf(" %2X", buffer.get(start + i));
        }
        System.out.println();
    }

    public static double elapsedTimeInSeconds(long start, long end) {
        final long duration = end - start;
        return duration * 1e-9;
    }

    public static String formatArray(Object object) {
        if (object.getClass().isArray()) {
            return String.format("%s[%d]", object.getClass().getComponentType().getName(), Array.getLength(object));
        }
        return object.toString();
    }

    public static boolean isPrimitive(Class<?> type) {
        if (type.isPrimitive()) {
            return true;
        } else {
            return isBoxedPrimitive(type);
        }
    }
}
