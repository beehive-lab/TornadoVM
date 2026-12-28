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
package uk.ac.manchester.tornado.coreml.provider;

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongConsumer;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Objective-C blocks through {@code java.lang.foreign}: global block literals whose invoke function
 * is an upcall into Java. A global block is never copied to the heap, so the literal must outlive
 * every use of it, including the release that follows the call. The literals are therefore never
 * freed: a block is reused once it has run. The upcall finds its Java side by the block's address.
 */
final class ObjCBlock {

    /** {@code BLOCK_IS_GLOBAL}: the block is static, {@code Block_copy} returns it unchanged. */
    private static final int BLOCK_IS_GLOBAL = 1 << 28;

    /** {@code struct Block_literal}: isa, flags, reserved, invoke, descriptor. */
    private static final MemoryLayout LITERAL = MemoryLayout.structLayout(C_POINTER.withName("isa"), C_INT.withName("flags"), C_INT.withName("reserved"), C_POINTER.withName("invoke"),
            C_POINTER.withName("descriptor"));

    /** {@code struct Block_descriptor}: reserved, size. */
    private static final MemoryLayout DESCRIPTOR = MemoryLayout.structLayout(C_LONG.withName("reserved"), C_LONG.withName("size"));

    private static final MemorySegment GLOBAL_BLOCK_ISA = globalBlockIsa();

    /** {@code void (^)(id object, NSError *error)}, called once, on any thread. */
    private static final Blocks<ObjectHandler> OBJECT_HANDLERS = new Blocks<>("complete", FunctionDescriptor.ofVoid(C_POINTER, C_POINTER, C_POINTER));

    /** {@code void (^)(id object)}, called before the message it is passed to returns. */
    private static final Blocks<Visitor> VISITORS = new Blocks<>("visit", FunctionDescriptor.ofVoid(C_POINTER, C_POINTER));

    private ObjCBlock() {
    }

    private static MemorySegment globalBlockIsa() {
        MemorySegment isa = Linker.nativeLinker().defaultLookup().find("_NSConcreteGlobalBlock").orElse(null);
        if (isa == null && ObjC.isAvailable()) {
            var system = FFMSupport.loadLibrary("/usr/lib/libSystem.B.dylib");
            isa = system == null ? null : FFMSupport.findSymbol(system, "_NSConcreteGlobalBlock");
        }
        return isa;
    }

    static boolean isAvailable() {
        return GLOBAL_BLOCK_ISA != null;
    }

    /** The block literals of one signature, and the Java side of those waiting for their call. */
    private static final class Blocks<T> {
        private final String function;
        private final FunctionDescriptor signature;
        private final Queue<Long> free = new ConcurrentLinkedQueue<>();
        private final Map<Long, T> waiting = new ConcurrentHashMap<>();
        private MemorySegment invoke;

        Blocks(String function, FunctionDescriptor signature) {
            this.function = function;
            this.signature = signature;
        }

        /** A block that calls {@code target} once. */
        long register(T target) {
            Long block = free.poll();
            if (block == null) {
                block = allocate();
            }
            waiting.put(block, target);
            return block;
        }

        /** The Java side of a block that is being called or that was never passed on; the block can be used again. */
        T take(long block) {
            T target = waiting.remove(block);
            if (target != null) {
                free.add(block);
            }
            return target;
        }

        private synchronized long allocate() {
            if (!isAvailable()) {
                throw new TornadoRuntimeException("[ERROR] Objective-C blocks are not available");
            }
            if (invoke == null) {
                try {
                    MethodType type = MethodType.methodType(void.class, signature.toMethodType().parameterArray());
                    invoke = FFMSupport.upcallStub(MethodHandles.lookup().findStatic(ObjCBlock.class, function, type), signature, FFMSupport.GLOBAL);
                } catch (ReflectiveOperationException e) {
                    throw new TornadoRuntimeException(e);
                }
            }
            MemorySegment descriptor = FFMSupport.GLOBAL.allocate(DESCRIPTOR);
            descriptor.set(C_LONG, 8, LITERAL.byteSize());
            MemorySegment literal = FFMSupport.GLOBAL.allocate(LITERAL);
            literal.set(C_POINTER, 0, GLOBAL_BLOCK_ISA);
            literal.set(C_INT, 8, BLOCK_IS_GLOBAL);
            literal.set(C_POINTER, 16, invoke);
            literal.set(C_POINTER, 24, descriptor);
            return literal.address();
        }
    }

    /**
     * A completion handler {@code (id object, NSError *error)} to pass to {@code send}, and a wait for
     * it. The object is retained for the caller, who releases it.
     */
    static final class ObjectHandler {
        private final CompletableFuture<Long> result = new CompletableFuture<>();
        private final Runnable onCompletion;
        private final long block;

        ObjectHandler() {
            this(() -> {
            });
        }

        /** {@code onCompletion} runs on the thread of the handler, before {@code await} returns; it must not throw. */
        ObjectHandler(Runnable onCompletion) {
            this.onCompletion = onCompletion;
            this.block = OBJECT_HANDLERS.register(this);
        }

        /** The block, as a message argument. */
        long block() {
            return block;
        }

        /** Gives back a block that no message received. */
        void discard() {
            OBJECT_HANDLERS.take(block);
        }

        /** Waits for the handler; returns the retained object or throws with the error it received. */
        long await(String what, long timeoutSeconds) {
            try {
                return result.get(timeoutSeconds, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw new TornadoRuntimeException("[ERROR] " + what + ": " + e.getCause().getMessage());
            } catch (TimeoutException e) {
                throw new TornadoRuntimeException("[ERROR] " + what + ": no answer after " + timeoutSeconds + " s");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TornadoRuntimeException("[ERROR] " + what + ": interrupted");
            }
        }

        /**
         * Waits for the handler, however long it takes and also when the thread is interrupted: until
         * then Core ML uses the caller's buffers. Returns the retained object, or 0 after an error.
         */
        long join() {
            return result.handle((object, error) -> error == null ? object : 0L).join();
        }

        /** The error the handler received, once {@link #join()} has returned 0. */
        String errorMessage() {
            return result.isCompletedExceptionally() ? result.exceptionNow().getMessage() : null;
        }
    }

    /** The invoke function of an {@link ObjectHandler}; runs on a Core ML queue and must not throw. */
    @SuppressWarnings("unused")
    private static void complete(MemorySegment block, MemorySegment object, MemorySegment error) {
        ObjectHandler handler = OBJECT_HANDLERS.take(block.address());
        if (handler == null) {
            return;
        }
        try {
            if (object.address() != 0) {
                ObjC.retain(object.address());
            }
            String message = object.address() != 0 ? null : error.address() == 0 ? "unknown error" : ObjC.string(ObjC.send(error.address(), "localizedDescription"));
            handler.onCompletion.run();
            if (message == null) {
                handler.result.complete(object.address());
            } else {
                handler.result.completeExceptionally(new TornadoRuntimeException(message));
            }
        } catch (Throwable t) {
            handler.result.completeExceptionally(t);
        }
    }

    /** The Java side of a block {@code (id object)}, and what it threw. */
    private static final class Visitor {
        private final LongConsumer body;
        private boolean called;
        private Throwable failure;

        Visitor(LongConsumer body) {
            this.body = body;
        }
    }

    /**
     * Sends a message that takes a block {@code (id object)} and calls it before returning:
     * {@code message} gets the block, {@code body} the object. Returns whether the block was called.
     */
    static boolean visit(LongConsumer message, LongConsumer body) {
        Visitor visitor = new Visitor(body);
        long block = VISITORS.register(visitor);
        try {
            message.accept(block);
        } finally {
            VISITORS.take(block);
        }
        if (visitor.failure != null) {
            throw ObjC.rethrow(visitor.failure);
        }
        return visitor.called;
    }

    /** The invoke function of a {@link Visitor}; runs inside {@link #visit} and must not throw. */
    @SuppressWarnings("unused")
    private static void visit(MemorySegment block, MemorySegment object) {
        Visitor visitor = VISITORS.waiting.get(block.address());
        if (visitor == null) {
            return;
        }
        visitor.called = true;
        try {
            visitor.body.accept(object.address());
        } catch (Throwable t) {
            visitor.failure = t;
        }
    }
}
