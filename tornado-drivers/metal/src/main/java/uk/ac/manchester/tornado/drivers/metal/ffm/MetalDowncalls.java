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
package uk.ac.manchester.tornado.drivers.metal.ffm;

import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_CHAR;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_DOUBLE;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.DowncallHandles.C_POINTER;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.invoke.MethodHandle;

import uk.ac.manchester.tornado.runtime.ffm.DowncallHandles;

/**
 * The downcall handles of the Metal backend, which take the address of the function as their first
 * argument. Initialised when a native image is built, so nothing here may depend on the machine it
 * runs on; see {@link DowncallHandles}.
 */
final class MetalDowncalls {

    /** {@code MTLSize}: three {@code NSUInteger} (64-bit) fields, passed and returned by value. */
    static final MemoryLayout MTL_SIZE = MemoryLayout.structLayout(C_LONG.withName("width"), C_LONG.withName("height"), C_LONG.withName("depth"));

    /* ---- Message sends, one per signature of the target method; see ObjCRuntime for why ---- */

    static final MethodHandle CHAR_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_CHAR, C_LONG, C_LONG));
    static final MethodHandle DOUBLE_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_DOUBLE, C_LONG, C_LONG));
    static final MethodHandle LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG));
    static final MethodHandle LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle LONG_LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle LONG_LONG_LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle LONG_LONG_LONG_LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle LONG_LONG_LONG_LONG_LONG_POINTER = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_POINTER));
    static final MethodHandle LONG_LONG_LONG_LONG_LONG_POINTER_POINTER = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_POINTER, C_POINTER));
    static final MethodHandle LONG_LONG_LONG_LONG_POINTER = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_LONG, C_POINTER));
    static final MethodHandle LONG_LONG_LONG_POINTER = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_POINTER));
    static final MethodHandle LONG_LONG_LONG_POINTER_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_LONG, C_LONG, C_POINTER, C_LONG, C_LONG));
    static final MethodHandle POINTER_LONG_LONG = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_LONG, C_LONG));
    static final MethodHandle SIZE_LONG_LONG_STRET = DowncallHandles.of(FunctionDescriptor.of(MTL_SIZE, C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG_LONG_LONG_LONG_LONG_LONG = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG_POINTER_LONG_LONG = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG, C_POINTER, C_LONG, C_LONG));
    static final MethodHandle VOID_LONG_LONG_SIZE_SIZE = DowncallHandles.of(FunctionDescriptor.ofVoid(C_LONG, C_LONG, MTL_SIZE, MTL_SIZE));

    /* ---- Plain C functions ---- */

    static final MethodHandle OBJC_GET_CLASS = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_POINTER));
    static final MethodHandle SEL_REGISTER_NAME = DowncallHandles.of(FunctionDescriptor.of(C_POINTER, C_POINTER));
    static final MethodHandle MTL_CREATE_SYSTEM_DEFAULT_DEVICE = DowncallHandles.of(FunctionDescriptor.of(C_LONG));
    static final MethodHandle MTL_COPY_ALL_DEVICES = DowncallHandles.of(FunctionDescriptor.of(C_LONG));
    static final MethodHandle DISPATCH_DATA_CREATE = DowncallHandles.of(FunctionDescriptor.of(C_LONG, C_POINTER, C_LONG, C_POINTER, C_POINTER));
    static final MethodHandle GETPAGESIZE = DowncallHandles.ofInt();
    static final MethodHandle VM_REGION_RECURSE = DowncallHandles.ofInt(C_INT, C_POINTER, C_POINTER, C_POINTER, C_POINTER, C_POINTER);

    private MetalDowncalls() {
    }
}
