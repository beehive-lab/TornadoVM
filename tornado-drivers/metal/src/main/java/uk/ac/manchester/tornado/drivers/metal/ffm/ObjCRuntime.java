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

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * The Objective-C runtime, reached through {@code java.lang.foreign}.
 *
 * <p>
 * Metal has no C API. {@code MTLDevice}, {@code MTLCommandQueue} and the rest are Objective-C
 * protocols, and the only way to call them without a compiled shim is the Objective-C runtime,
 * which <em>is</em> a C ABI: {@code objc_getClass} to find a class, {@code sel_registerName} to
 * intern a selector, and {@code objc_msgSend} to send one. This class is that layer; everything
 * Metal-specific is in {@link MetalAPI}.
 *
 * <h2>The one rule that matters</h2>
 *
 * {@code objc_msgSend} is declared variadic in the headers but is not a variadic function: it is a
 * trampoline that must be called through a prototype matching the <em>target method's</em>
 * signature exactly, so the arguments land in the registers the method expects. In C you cast the
 * symbol per call site. Here, the equivalent is a separate downcall handle per signature: the set of
 * signatures is small and fixed, and {@link MetalDowncalls} holds one of each. Reusing a handle whose
 * descriptor does not match the selector being sent is undefined behaviour, not a type error, so
 * each wrapper in {@link MetalAPI} names its descriptor next to the selector it goes with.
 *
 * <h2>Architecture caveats, for the person finishing this on a Mac</h2>
 *
 * <ul>
 * <li><b>arm64 only, as written.</b> On Apple silicon every message send goes through
 * {@code objc_msgSend}, including ones returning a struct or a float. On x86_64 the ABI splits
 * these out: large struct returns use {@code objc_msgSend_stret} and floating-point returns
 * {@code objc_msgSend_fpret}. {@link #IS_APPLE_SILICON} records which host this is;
 * {@link #MSG_SEND_STRET} exists for the x86_64 path and is the plain send on arm64, where no
 * split applies.</li>
 * <li><b>No ARC.</b> Objective-C reference counting is compiler-inserted, and there is no compiler
 * here. Anything from a method whose name begins {@code new}, {@code alloc}, {@code copy} or
 * {@code mutableCopy} is owned by the caller and must be {@link #release}d; anything else is
 * autoreleased and must be {@link #retain}ed to outlive the enclosing pool. {@link AutoreleasePool}
 * brackets a scope so that autoreleased temporaries do not accumulate.</li>
 * <li><b>Struct arguments are passed by value.</b> {@code MTLSize} is three {@code NSUInteger}s,
 * and {@code dispatchThreadgroups:threadsPerThreadgroup:} takes two of them by value. Panama
 * handles that natively when the descriptor names {@link #MTL_SIZE} rather than a pointer.</li>
 * </ul>
 */
public final class ObjCRuntime {

    /** {@code MTLSize}: three {@code NSUInteger} (64-bit) fields, passed and returned by value. */
    public static final MemoryLayout MTL_SIZE = MetalDowncalls.MTL_SIZE;

    /**
     * Whether this is Apple silicon, which decides whether the {@code _stret} and {@code _fpret}
     * message-send variants exist at all.
     */
    public static final boolean IS_APPLE_SILICON = isAppleSilicon();

    private static final SymbolLookup LIBOBJC = FFMSupport.loadLibrary("libobjc.A.dylib", "/usr/lib/libobjc.A.dylib");

    /**
     * Frameworks are opened for their side effect: loading one registers its Objective-C classes
     * with the runtime, which is what makes {@code objc_getClass("MTLCompileOptions")} resolve.
     * Foundation brings in {@code NSString} and {@code NSAutoreleasePool}.
     */
    private static final SymbolLookup FOUNDATION = FFMSupport.loadLibrary("/System/Library/Frameworks/Foundation.framework/Foundation");

    private static final SymbolLookup METAL = FFMSupport.loadLibrary("/System/Library/Frameworks/Metal.framework/Metal");

    private static final MemorySegment OBJC_GET_CLASS;
    private static final MemorySegment SEL_REGISTER_NAME;

    /** {@code objc_msgSend}, sent through the handle in {@link MetalDowncalls} that has the method's signature. */
    static final MemorySegment MSG_SEND;

    /**
     * What a method returning a struct too large for registers is sent through. On Apple silicon
     * there is no such variant -- the caller passes the return slot in {@code x8} and the ordinary
     * send is used -- so this is {@link #MSG_SEND} there.
     */
    static final MemorySegment MSG_SEND_STRET;

    /** Interned classes and selectors: both are process-wide and never change. */
    private static final Map<String, Long> CLASSES = new ConcurrentHashMap<>();

    private static final Map<String, Long> SELECTORS = new ConcurrentHashMap<>();

    static {
        if (LIBOBJC == null) {
            OBJC_GET_CLASS = null;
            SEL_REGISTER_NAME = null;
            MSG_SEND = null;
            MSG_SEND_STRET = null;
        } else {
            OBJC_GET_CLASS = FFMSupport.findSymbol(LIBOBJC, "objc_getClass");
            SEL_REGISTER_NAME = FFMSupport.findSymbol(LIBOBJC, "sel_registerName");
            MSG_SEND = FFMSupport.findSymbol(LIBOBJC, "objc_msgSend");
            MSG_SEND_STRET = IS_APPLE_SILICON ? MSG_SEND : FFMSupport.findSymbol(LIBOBJC, "objc_msgSend_stret");
        }
    }

    private ObjCRuntime() {
    }

    private static boolean isAppleSilicon() {
        String architecture = System.getProperty("os.arch", "");
        return architecture.equals("aarch64") || architecture.equals("arm64");
    }

    /**
     * Whether the Objective-C runtime and the Metal framework could both be opened. False on any
     * non-Apple host, where every method here would otherwise fail on a null handle.
     */
    public static boolean isAvailable() {
        return LIBOBJC != null && METAL != null && OBJC_GET_CLASS != null && MSG_SEND != null;
    }

    /** The Foundation framework lookup, for the few plain C functions that live there. */
    public static SymbolLookup foundation() {
        return FOUNDATION;
    }

    /** The Metal framework lookup; {@code MTLCreateSystemDefaultDevice} is a C function in it. */
    public static SymbolLookup metal() {
        return METAL;
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException e) {
            throw e;
        }
        if (t instanceof Error e) {
            throw e;
        }
        throw new IllegalStateException(t);
    }

    /** Looks up an Objective-C class by name, interning the result. Returns 0 if it is unknown. */
    public static long objc_getClass(String name) {
        if (OBJC_GET_CLASS == null) {
            return 0;
        }
        return CLASSES.computeIfAbsent(name, key -> {
            try (var arena = Arena.ofConfined()) {
                var result = (MemorySegment) MetalDowncalls.OBJC_GET_CLASS.invokeExact(OBJC_GET_CLASS, FFMSupport.allocateCString(arena, key));
                return result.address();
            } catch (Throwable t) {
                throw rethrow(t);
            }
        });
    }

    /** Interns a selector by name. Selectors are unique per process, so this is cached too. */
    public static long sel(String name) {
        if (SEL_REGISTER_NAME == null) {
            return 0;
        }
        return SELECTORS.computeIfAbsent(name, key -> {
            try (var arena = Arena.ofConfined()) {
                var result = (MemorySegment) MetalDowncalls.SEL_REGISTER_NAME.invokeExact(SEL_REGISTER_NAME, FFMSupport.allocateCString(arena, key));
                return result.address();
            } catch (Throwable t) {
                throw rethrow(t);
            }
        });
    }

    /** Sends a selector taking no arguments and returning an object or integer. */
    public static long send(long receiver, String selector) {
        if (receiver == 0) {
            return 0;
        }
        try {
            return (long) MetalDowncalls.LONG_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector));
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector taking one {@code id}- or integer-sized argument. */
    public static long send(long receiver, String selector, long argument) {
        if (receiver == 0) {
            return 0;
        }
        try {
            return (long) MetalDowncalls.LONG_LONG_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector), argument);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector taking two {@code id}- or integer-sized arguments. */
    public static long send(long receiver, String selector, long first, long second) {
        if (receiver == 0) {
            return 0;
        }
        try {
            return (long) MetalDowncalls.LONG_LONG_LONG_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector), first, second);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector taking three {@code id}- or integer-sized arguments. */
    public static long send(long receiver, String selector, long first, long second, long third) {
        if (receiver == 0) {
            return 0;
        }
        try {
            return (long) MetalDowncalls.LONG_LONG_LONG_LONG_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector), first, second, third);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector taking four {@code id}- or integer-sized arguments. */
    public static long send(long receiver, String selector, long first, long second, long third, long fourth) {
        if (receiver == 0) {
            return 0;
        }
        try {
            return (long) MetalDowncalls.LONG_LONG_LONG_LONG_LONG_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector), first, second, third, fourth);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector returning {@code BOOL}, which is a signed char. */
    public static boolean sendBoolean(long receiver, String selector) {
        if (receiver == 0) {
            return false;
        }
        try {
            return (byte) MetalDowncalls.CHAR_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector)) != 0;
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector returning {@code void}. */
    public static void sendVoid(long receiver, String selector) {
        if (receiver == 0) {
            return;
        }
        try {
            MetalDowncalls.VOID_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector));
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Sends a selector returning {@code void} and taking one argument. */
    public static void sendVoid(long receiver, String selector, long argument) {
        if (receiver == 0) {
            return;
        }
        try {
            MetalDowncalls.VOID_LONG_LONG_LONG.invokeExact(MSG_SEND, receiver, sel(selector), argument);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** {@code [[NSString alloc] initWithUTF8String:]}, owned by the caller: release it. */
    public static long newNSString(String value) {
        long nsString = objc_getClass("NSString");
        if (nsString == 0) {
            return 0;
        }
        try (var arena = Arena.ofConfined()) {
            long allocated = send(nsString, "alloc");
            var utf8 = FFMSupport.allocateCString(arena, value);
            return (long) MetalDowncalls.LONG_LONG_LONG_POINTER.invokeExact(MSG_SEND, allocated, sel("initWithUTF8String:"), utf8);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** Reads an {@code NSString} back as a Java string via {@code -UTF8String}. */
    public static String toJavaString(long nsString) {
        if (nsString == 0) {
            return null;
        }
        try {
            var utf8 = (MemorySegment) MetalDowncalls.POINTER_LONG_LONG.invokeExact(MSG_SEND, nsString, sel("UTF8String"));
            return FFMSupport.readCString(utf8);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    /** {@code -retain}: takes ownership of an object that would otherwise be autoreleased. */
    public static long retain(long object) {
        return send(object, "retain");
    }

    /** {@code -release}: gives up ownership taken by {@code new}/{@code alloc}/{@code copy} or {@link #retain}. */
    public static void release(long object) {
        sendVoid(object, "release");
    }

    /**
     * An {@code @autoreleasepool} block, as a try-with-resources scope.
     *
     * <p>
     * Many Metal methods hand back autoreleased objects. Without a pool on the calling thread those
     * accumulate for the life of the process, which on a per-dispatch path is a leak in all but
     * name. Anything that must outlive the pool has to be {@link #retain}ed inside it.
     */
    public static final class AutoreleasePool implements AutoCloseable {

        private final long pool;

        public AutoreleasePool() {
            long poolClass = objc_getClass("NSAutoreleasePool");
            this.pool = poolClass == 0 ? 0 : send(send(poolClass, "alloc"), "init");
        }

        @Override
        public void close() {
            if (pool != 0) {
                sendVoid(pool, "drain");
            }
        }
    }

    /** Convenience for the common {@code (id, SEL) -> id} shape. */
    public static FunctionDescriptor returningObject(MemoryLayout... arguments) {
        var all = new MemoryLayout[arguments.length + 2];
        all[0] = C_LONG;
        all[1] = C_LONG;
        System.arraycopy(arguments, 0, all, 2, arguments.length);
        return FunctionDescriptor.of(C_LONG, all);
    }

    /** Convenience for the common {@code (id, SEL) -> void} shape. */
    public static FunctionDescriptor returningVoid(MemoryLayout... arguments) {
        var all = new MemoryLayout[arguments.length + 2];
        all[0] = C_LONG;
        all[1] = C_LONG;
        System.arraycopy(arguments, 0, all, 2, arguments.length);
        return FunctionDescriptor.ofVoid(all);
    }

    /** Convenience for a selector returning a 32-bit integer. */
    public static FunctionDescriptor returningInt(MemoryLayout... arguments) {
        var all = new MemoryLayout[arguments.length + 2];
        all[0] = C_LONG;
        all[1] = C_LONG;
        System.arraycopy(arguments, 0, all, 2, arguments.length);
        return FunctionDescriptor.of(C_INT, all);
    }
}
