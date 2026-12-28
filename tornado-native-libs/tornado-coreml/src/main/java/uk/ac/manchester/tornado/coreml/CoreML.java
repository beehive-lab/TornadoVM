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
package uk.ac.manchester.tornado.coreml;

import java.util.Arrays;
import java.util.Set;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.common.LibraryTaskDescriptor;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.coreml.provider.CoreMLLibraryProvider;
import uk.ac.manchester.tornado.coreml.provider.CoreMLRuntime;

/**
 * Apple Core ML models as library tasks on the Metal backend. A model is loaded once with
 * {@link #load(String, CoreMLOptions)}; each {@code CoreML::predict} task runs one prediction of it,
 * with the model's inputs and then its outputs as TornadoVM arrays:
 *
 * <pre>
 * CoreMLModel model = CoreML.load("Classifier.mlpackage", CoreMLOptions.computeUnits(ComputeUnits.ALL));
 * taskGraph.task("preprocess", MyKernels::normalise, context, image, pixels) //
 *         .libraryTask("classify", CoreML::predict, model, pixels, logits) //
 *         .task("softmax", MyKernels::softmax, context, logits, probabilities);
 * </pre>
 *
 * <p>
 * Core ML reads the inputs and writes the outputs in place, in TornadoVM's buffers. It decides by
 * itself which parts of the model run on the CPU, the GPU or the Neural Engine, within the compute
 * units of the model's options. Inputs are passed in the order of their names and outputs after them,
 * also by name, unless {@link CoreMLOptions#inputs(String...)} and
 * {@link CoreMLOptions#outputs(String...)} set the order; {@link CoreMLModel#getInputs()} and
 * {@link CoreMLModel#getOutputs()} list it. A task takes up to 17 arrays.
 * </p>
 *
 * <p>
 * A model with states (a KV cache, say) is predicted with a {@link CoreMLState} in place of the model.
 * {@code CoreML::predictAsync} starts a prediction without waiting for it, so kernels can use the GPU
 * while Core ML uses the Neural Engine; a {@code CoreML::await} task on its outputs joins it:
 * </p>
 *
 * <pre>
 * taskGraph.libraryTask("classify", CoreML::predictAsync, model, pixels, logits) //
 *         .task("other", MyKernels::other, context, a, b) //
 *         .libraryTask("join", CoreML::await, logits) //
 *         .task("softmax", MyKernels::softmax, context, logits, probabilities);
 * </pre>
 */
public final class CoreML {

    public static final String LIBRARY_NAME = "apple/coreml";

    /** The function name of a prediction. */
    public static final String PREDICT = "coreml_predict";

    /** The function name of a prediction that a later {@link #AWAIT} task waits for. */
    public static final String PREDICT_ASYNC = "coreml_predict_async";

    /** The function name of a wait for asynchronous predictions. */
    public static final String AWAIT = "coreml_await";

    private CoreML() {
    }

    /** Whether Core ML can run library tasks on this host. */
    public static boolean isAvailable() {
        return CoreMLLibraryProvider.isAvailable();
    }

    /** The devices Core ML can use on this host (macOS 14 or newer). */
    public static Set<ComputeDevice> availableComputeDevices() {
        return CoreMLRuntime.availableComputeDevices();
    }

    /** Loads a model ({@code .mlpackage}, {@code .mlmodel} or compiled {@code .mlmodelc}) with Core ML's defaults. */
    public static CoreMLModel load(String path) {
        return load(path, CoreMLOptions.defaults());
    }

    /**
     * Loads a model: an {@code .mlpackage} or {@code .mlmodel} is compiled first, a compiled
     * {@code .mlmodelc} is loaded as it is. The compiled copy is deleted when the model is closed. Every input and output must be a multi-array.
     */
    public static CoreMLModel load(String path, CoreMLOptions options) {
        return CoreMLRuntime.load(path, options);
    }

    /** One prediction of {@code model}; its inputs come first in {@code arrays}, then its outputs. */
    private static LibraryTaskDescriptor task(String function, CoreMLModel model, Object tuning, TornadoNativeArray... arrays) {
        if (arrays.length != model.getNumFeatures()) {
            throw new IllegalArgumentException("Core ML model " + model.getPath() + " takes " + model.getInputs() + " then " + model.getOutputs() + ", not " + arrays.length + " arrays");
        }
        Access[] accesses = new Access[arrays.length];
        for (int i = 0; i < arrays.length; i++) {
            accesses[i] = i < model.getInputs().size() ? Access.READ_ONLY : Access.WRITE_ONLY;
        }
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction(function) //
                .withParameters(arrays) //
                .withAccess(accesses) //
                .withTuning(tuning);
    }

    /** A prediction of {@code model}: {@code arrays} are its inputs, then its outputs. */
    public static LibraryTaskDescriptor predict(CoreMLModel model, TornadoNativeArray... arrays) {
        checkStateless(model);
        return task(PREDICT, model, model, arrays);
    }

    /**
     * A prediction of the model of {@code state} that reads and updates that state (macOS 15 or
     * newer): {@code arrays} are the model's inputs, then its outputs.
     */
    public static LibraryTaskDescriptor predict(CoreMLState state, TornadoNativeArray... arrays) {
        return task(PREDICT, state.getModel(), state, arrays);
    }

    /**
     * Starts a prediction of {@code model} and lets the tasks after it run meanwhile (macOS 14 or
     * newer). Until an {@link #await} task on its outputs, no task or transfer may write its inputs
     * or use its outputs.
     */
    public static LibraryTaskDescriptor predictAsync(CoreMLModel model, TornadoNativeArray... arrays) {
        checkStateless(model);
        return task(PREDICT_ASYNC, model, model, arrays);
    }

    /** {@link #predictAsync(CoreMLModel, TornadoNativeArray...)} with a state (macOS 15 or newer). */
    public static LibraryTaskDescriptor predictAsync(CoreMLState state, TornadoNativeArray... arrays) {
        return task(PREDICT_ASYNC, state.getModel(), state, arrays);
    }

    /**
     * Waits for the {@link #predictAsync} predictions that write {@code outputs}, and fails if one of
     * them did. One output of a prediction is enough: all its outputs are ready afterwards.
     */
    public static LibraryTaskDescriptor await(TornadoNativeArray... outputs) {
        Access[] accesses = new Access[outputs.length];
        Arrays.fill(accesses, Access.READ_ONLY);
        return new LibraryTaskDescriptor() //
                .withLibrary(LIBRARY_NAME) //
                .withFunction(AWAIT) //
                .withParameters(outputs) //
                .withAccess(accesses);
    }

    private static void checkStateless(CoreMLModel model) {
        if (!model.getStates().isEmpty()) {
            throw new IllegalArgumentException("Core ML model " + model.getPath() + " has the states " + model.getStates() + ": pass a CoreMLState from newState() instead of the model");
        }
    }
}
