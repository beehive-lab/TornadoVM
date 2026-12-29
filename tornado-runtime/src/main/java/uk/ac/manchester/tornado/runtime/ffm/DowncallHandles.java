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
package uk.ac.manchester.tornado.runtime.ffm;

import java.lang.foreign.AddressLayout;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * Downcall handles that are not bound to an address: the address of the C function is their first
 * argument.
 *
 * <p>
 * A GraalVM native image has no JIT compiler. A handle it can see while it builds the image becomes
 * a direct call of a few nanoseconds; one created when the image runs costs microseconds on every
 * call. A handle bound to an address cannot be created at build time, because the library is only
 * loaded at run time, but an unbound one can. A binding therefore keeps its unbound handles in a
 * class of their own, which {@code tornado-native-image} initialises at build time (from GraalVM
 * 25.2, the first that can compile them; list new classes there), and its addresses in one that is
 * initialised at run time. On the JVM both are constants to the JIT compiler, as a bound handle is.
 *
 * <p>
 * This class and the classes that hold the handles must not touch {@link FFMSupport}, or anything
 * else with run-time state, in their initialisers: that would run at build time too.
 */
public final class DowncallHandles {

    public static final ValueLayout.OfByte C_CHAR = ValueLayout.JAVA_BYTE;
    public static final ValueLayout.OfInt C_INT = ValueLayout.JAVA_INT;
    public static final ValueLayout.OfLong C_LONG = ValueLayout.JAVA_LONG;
    public static final ValueLayout.OfDouble C_DOUBLE = ValueLayout.JAVA_DOUBLE;
    public static final AddressLayout C_POINTER = ValueLayout.ADDRESS;

    private DowncallHandles() {
    }

    /** A handle for a C function that returns {@code int}, whose address is the first argument of every call. */
    public static MethodHandle ofInt(MemoryLayout... arguments) {
        return of(FunctionDescriptor.of(C_INT, arguments));
    }

    /** A handle for a C function of the given type, whose address is the first argument of every call. */
    public static MethodHandle of(FunctionDescriptor descriptor) {
        return Linker.nativeLinker().downcallHandle(descriptor);
    }
}
