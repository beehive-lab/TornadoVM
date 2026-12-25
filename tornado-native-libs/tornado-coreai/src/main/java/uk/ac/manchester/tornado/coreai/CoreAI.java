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
package uk.ac.manchester.tornado.coreai;

import java.util.List;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.coreai.provider.CoreAINativeLib;

/**
 * Apple Core AI models as library tasks on the Metal backend (macOS 27 or newer). A model is loaded
 * once with {@link #load(String, CoreAIOptions)}; each {@code CoreAI::run} task runs it once, with its
 * inputs, then its states, then its outputs as TornadoVM arrays:
 *
 * <pre>
 * CoreAIModel model = CoreAI.load("Decoder.aimodel", CoreAIOptions.prefer(ComputeUnit.GPU));
 * taskGraph.task("mask", MyKernels::mask, context, position, mask) //
 *         .libraryTask("decode", CoreAI::run, model, tokens, mask, cache, logits) //
 *         .task("sample", MyKernels::sample, context, logits, next);
 * </pre>
 *
 * <p>
 * Core AI uses TornadoVM's buffers in place. States are buffers like any other: kernels can read and
 * write them, and they keep their contents from one run to the next. On the GPU, Core AI queues its
 * work between the kernels around the task, and the host does not wait
 * ({@link CoreAIModel#isQueued()}). {@link CoreAIModel#getFeatures()} lists the arrays a task passes,
 * up to 17.
 * </p>
 */
public final class CoreAI {

    public static final String LIBRARY_NAME = "apple/coreai";

    /** The function name of a run of a model. */
    public static final String RUN = "coreai_run";

    private CoreAI() {
    }

    /** Whether Core AI can run library tasks on this host. */
    public static boolean isAvailable() {
        return CoreAINativeLib.isAvailable();
    }

    /** The compute units Core AI can use on this host; empty where it is not available. */
    public static Set<ComputeUnit> availableComputeUnits() {
        return CoreAINativeLib.availableComputeUnits();
    }

    /** Loads an {@code .aimodel} with Core AI's defaults. */
    public static CoreAIModel load(String path) {
        return load(path, CoreAIOptions.defaults());
    }

    /**
     * Loads an {@code .aimodel}. Core AI specializes a model for this host the first time, which can
     * take seconds or more, and keeps the result for later loads. Every array must have a fixed shape.
     */
    public static CoreAIModel load(String path, CoreAIOptions options) {
        return CoreAINativeLib.load(path, options);
    }

    /** One run of {@code model}: {@code arrays} are its inputs, then its states, then its outputs. */
    public static LibraryTaskDescriptor run(CoreAIModel model, TornadoNativeArray... arrays) {
        List<CoreAIModel.Feature> features = model.getFeatures();
        if (arrays.length != features.size()) {
            throw new IllegalArgumentException("Core AI model " + model.getPath() + " takes the inputs " + model.getInputs() + ", the states " + model.getStates() + " and the outputs " + model
                    .getOutputs() + ", not " + arrays.length + " arrays");
        }
        Access[] accesses = features.stream().map(feature -> switch (feature.role()) {
            case INPUT -> Access.READ_ONLY;
            case STATE -> Access.READ_WRITE;
            case OUTPUT -> Access.WRITE_ONLY;
        }).toArray(Access[]::new);
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction(RUN) //
                .withParameters(arrays) //
                .withAccess(accesses) //
                .withTuning(model);
    }
}
