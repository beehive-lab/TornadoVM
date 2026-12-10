/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package uk.ac.manchester.tornado.curand.provider;

import java.util.EnumMap;
import java.util.Map;

import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.enums.TornadoVMBackendType;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.curand.CuRand;
import uk.ac.manchester.tornado.curand.enums.CuRandRngType;
import uk.ac.manchester.tornado.runtime.common.TornadoXPUDevice;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryContext;
import uk.ac.manchester.tornado.runtime.library.spi.LibraryInvocation;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;
import uk.ac.manchester.tornado.runtime.library.spi.TornadoNativeStreamSupport;

/**
 * Serves {@link CuRand} library tasks by calling NVIDIA cuRAND.
 *
 * <p>
 * One generator per execution plan and generator type ({@link CuRand#withGenerator}) is bound to that plan's CUDA stream, so generation
 * is ordered against the surrounding kernels and transfers. The generator carries its own sequence
 * position, which is what makes repeated dispatches produce fresh numbers rather than the same
 * block again: the seed is applied once, when the generator is created, and re-applying it would
 * reset the sequence.
 * </p>
 */
public final class CuRandLibraryProvider implements TornadoLibraryProvider {

    /**
     * The generators of one (device, execution plan): one per generator type its library tasks ask for
     * with {@link CuRand#withGenerator}, each with its own sequence position.
     */
    private static final class CuRandContext implements LibraryContext {
        private final Map<CuRandRngType, Generator> generators = new EnumMap<>(CuRandRngType.class);
        /** The stream a new generator is bound to; dispatch follows the plan's current stream. */
        private final long stream;

        private CuRandContext(long stream) {
            this.stream = stream;
        }
    }

    private static final class Generator {
        private final long handle;
        /** The stream the generator is bound to. */
        private long stream;
        private boolean seeded;

        private Generator(long handle, long stream) {
            this.handle = handle;
            this.stream = stream;
        }
    }

    /**
     * The generator type a task asked for with {@link CuRand#withGenerator}, or the library default.
     * The default is XORWOW in cuRAND, so the two share one generator: tasks that leave the type out and
     * tasks that ask for XORWOW draw from the same sequence rather than repeating each other's numbers.
     */
    private static CuRandRngType rngType(Object tuning) {
        if (tuning instanceof CuRandRngType type && type != CuRandRngType.CURAND_RNG_PSEUDO_XORWOW) {
            return type;
        }
        return CuRandRngType.CURAND_RNG_PSEUDO_DEFAULT;
    }

    /** The context's generator of {@code type}, created and bound to the context's stream on first use. */
    private static Generator generator(CuRandContext context, CuRandRngType type) {
        Generator generator = context.generators.get(type);
        if (generator == null) {
            long handle = CuRandNativeLib.curandCreateGenerator(type.value());
            if (handle == 0) {
                throw new TornadoRuntimeException("[ERROR] curandCreateGenerator failed for " + type);
            }
            CuRandNativeLib.checkStatus(CuRandNativeLib.curandSetStream(handle, context.stream), "curandSetStream");
            generator = new Generator(handle, context.stream);
            context.generators.put(type, generator);
        }
        return generator;
    }

    @FunctionalInterface
    private interface CuRandCall {
        int invoke(long generator, LibraryInvocation invocation);
    }

    private static final Map<String, CuRandCall> FUNCTIONS = Map.of(//
            "curandGenerateNormal", CuRandLibraryProvider::generateNormal, //
            "curandGenerateNormalDouble", CuRandLibraryProvider::generateNormalDouble, //
            "curandGenerateUniform", CuRandLibraryProvider::generateUniform, //
            "curandGenerateUniformDouble", CuRandLibraryProvider::generateUniformDouble);

    /**
     * Whether cuRAND resolved on this host. Exposed so callers and tests can ask rather than
     * probing for a shared library themselves.
     */
    public static boolean isAvailable() {
        try {
            CuRandNativeLib.load();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public String libraryName() {
        return CuRand.LIBRARY_NAME;
    }

    @Override
    public boolean canHandle(TornadoXPUDevice device) {
        // CUDA devices only: the Metal backend also implements TornadoNativeStreamSupport
        return device.getTornadoVMBackend() == TornadoVMBackendType.CUDA && device instanceof TornadoNativeStreamSupport;
    }

    @Override
    public LibraryContext createContext(TornadoXPUDevice device, long executionPlanId) {
        CuRandNativeLib.load();
        long stream = ((TornadoNativeStreamSupport) device).getNativeStream(executionPlanId);
        CuRandContext context = new CuRandContext(stream);
        generator(context, CuRandRngType.CURAND_RNG_PSEUDO_DEFAULT);
        return context;
    }

    /**
     * Creates the generator type the task asks for, if this plan has none yet. It runs before graph
     * capture starts, and creating a generator allocates device memory, which a capture would refuse.
     */
    @Override
    public void prepare(LibraryTaskDescriptor descriptor, LibraryContext context) {
        generator((CuRandContext) context, rngType(descriptor.getTuning()));
    }

    @Override
    public void dispatch(String functionName, LibraryInvocation invocation) {
        CuRandCall call = FUNCTIONS.get(functionName);
        if (call == null) {
            throw new TornadoRuntimeException("[ERROR] Unknown cuRAND function: " + functionName);
        }
        Generator generator = generator((CuRandContext) invocation.getContext(), rngType(invocation.getTuning()));
        // The stream belongs to the thread that runs the plan, which need not be the one that
        // created this context: follow it, or the call runs on another thread's stream, unordered
        // with the kernels around it.
        long stream = ((TornadoNativeStreamSupport) invocation.getDevice()).getNativeStream(invocation.getExecutionPlanId());
        if (stream != generator.stream) {
            CuRandNativeLib.checkStatus(CuRandNativeLib.curandSetStream(generator.handle, stream), "curandSetStream");
            generator.stream = stream;
        }
        seedOnce(generator, invocation);
        CuRandNativeLib.checkStatus(call.invoke(generator.handle, invocation), functionName);
    }

    /**
     * Applies the requested seed the first time this generator is used. cuRAND restarts the
     * sequence whenever a seed is set, so seeding on every dispatch would hand out the same numbers
     * over and over.
     */
    private static void seedOnce(Generator generator, LibraryInvocation invocation) {
        if (generator.seeded) {
            return;
        }
        long seed = ((Number) invocation.getArg(invocation.getNumArgs() - 1)).longValue();
        CuRandNativeLib.checkStatus(CuRandNativeLib.curandSetPseudoRandomGeneratorSeed(generator.handle, seed), "curandSetPseudoRandomGeneratorSeed");
        generator.seeded = true;
    }

    /** (output, elementOffset, count, mean, stddev, seed). */
    private static int generateNormal(long generator, LibraryInvocation invocation) {
        return CuRandNativeLib.curandGenerateNormal(generator, //
                invocation.getDevicePointer(0), //
                ((Number) invocation.getArg(1)).longValue(), //
                ((Number) invocation.getArg(2)).longValue(), //
                ((Number) invocation.getArg(3)).floatValue(), //
                ((Number) invocation.getArg(4)).floatValue());
    }

    /** (output, elementOffset, count, mean, stddev, seed). */
    private static int generateNormalDouble(long generator, LibraryInvocation invocation) {
        return CuRandNativeLib.curandGenerateNormalDouble(generator, //
                invocation.getDevicePointer(0), //
                ((Number) invocation.getArg(1)).longValue(), //
                ((Number) invocation.getArg(2)).longValue(), //
                ((Number) invocation.getArg(3)).doubleValue(), //
                ((Number) invocation.getArg(4)).doubleValue());
    }

    /** (output, elementOffset, count, seed). */
    private static int generateUniform(long generator, LibraryInvocation invocation) {
        return CuRandNativeLib.curandGenerateUniform(generator, //
                invocation.getDevicePointer(0), //
                ((Number) invocation.getArg(1)).longValue(), //
                ((Number) invocation.getArg(2)).longValue());
    }

    /** (output, elementOffset, count, seed). */
    private static int generateUniformDouble(long generator, LibraryInvocation invocation) {
        return CuRandNativeLib.curandGenerateUniformDouble(generator, //
                invocation.getDevicePointer(0), //
                ((Number) invocation.getArg(1)).longValue(), //
                ((Number) invocation.getArg(2)).longValue());
    }


    @Override
    public void destroyContext(LibraryContext context) {
        if (context instanceof CuRandContext c) {
            for (Generator generator : c.generators.values()) {
                CuRandNativeLib.curandDestroyGenerator(generator.handle);
            }
            c.generators.clear();
        }
    }
}
