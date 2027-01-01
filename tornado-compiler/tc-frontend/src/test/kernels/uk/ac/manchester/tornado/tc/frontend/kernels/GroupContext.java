/*
 * Copyright (c) 2027, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.tc.frontend.kernels;

import java.util.function.BiFunction;
import java.util.function.Supplier;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.types.HalfFloat;
import uk.ac.manchester.tornado.api.types.vectors.Half2;

/**
 * The context of one thread of a work-group on the JVM. In {@link KernelContext} a barrier does nothing and
 * each call allocates a local array of its own, since a Java method has one thread. Here a barrier waits for
 * the other threads, and the n-th local array that a thread asks for is the n-th one of its group.
 */
public class GroupContext extends KernelContext {

    private final Runnable barrier;
    private final BiFunction<Object, Supplier<Object>, Object> shared;
    private int arrays;

    public GroupContext(Runnable barrier, BiFunction<Object, Supplier<Object>, Object> shared) {
        this.barrier = barrier;
        this.shared = shared;
    }

    @Override
    public void localBarrier() {
        barrier.run();
    }

    @Override
    public void globalBarrier() {
        barrier.run();
    }

    private Object local(Supplier<Object> make) {
        return shared.apply(arrays++, make);
    }

    @Override
    public int[] allocateIntLocalArray(int size) {
        return (int[]) local(() -> new int[size]);
    }

    @Override
    public byte[] allocateByteLocalArray(int size) {
        return (byte[]) local(() -> new byte[size]);
    }

    @Override
    public long[] allocateLongLocalArray(int size) {
        return (long[]) local(() -> new long[size]);
    }

    @Override
    public float[] allocateFloatLocalArray(int size) {
        return (float[]) local(() -> new float[size]);
    }

    @Override
    public double[] allocateDoubleLocalArray(int size) {
        return (double[]) local(() -> new double[size]);
    }

    @Override
    public HalfFloat[] allocateHalfFloatLocalArray(int size) {
        return (HalfFloat[]) local(() -> new HalfFloat[size]);
    }

    @Override
    public Half2[] allocateHalf2LocalArray(int size) {
        return (Half2[]) local(() -> new Half2[size]);
    }
}
