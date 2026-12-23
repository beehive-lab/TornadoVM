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

/**
 * How {@link CoreAI#load(String, CoreAIOptions)} loads a model: where it should run, which of its
 * functions, and the order in which a task passes its arrays. Immutable; every method returns a new
 * instance.
 *
 * <pre>
 * CoreAIModel model = CoreAI.load("Model.aimodel", CoreAIOptions.prefer(ComputeUnit.GPU) //
 *         .inputs("tokens", "mask") //
 *         .outputs("logits"));
 * </pre>
 */
public final class CoreAIOptions {

    private static final CoreAIOptions DEFAULTS = new CoreAIOptions(ComputeUnit.DEFAULT, "main", true, List.of(), List.of(), List.of());

    private final ComputeUnit computeUnit;
    private final String function;
    private final boolean queued;
    private final List<String> inputs;
    private final List<String> states;
    private final List<String> outputs;

    private CoreAIOptions(ComputeUnit computeUnit, String function, boolean queued, List<String> inputs, List<String> states, List<String> outputs) {
        this.computeUnit = computeUnit;
        this.function = function;
        this.queued = queued;
        this.inputs = inputs;
        this.states = states;
        this.outputs = outputs;
    }

    /** Core AI's choice of compute unit, the function {@code main} and the model's own order of arrays. */
    public static CoreAIOptions defaults() {
        return DEFAULTS;
    }

    /** The defaults, with a preferred compute unit. */
    public static CoreAIOptions prefer(ComputeUnit unit) {
        return DEFAULTS.withComputeUnit(unit);
    }

    /** These options, with a preferred compute unit. */
    public CoreAIOptions withComputeUnit(ComputeUnit unit) {
        return new CoreAIOptions(unit, function, queued, inputs, states, outputs);
    }

    /** These options, loading the named function of the model instead of {@code main}. */
    public CoreAIOptions function(String name) {
        return new CoreAIOptions(computeUnit, name, queued, inputs, states, outputs);
    }

    /**
     * Whether to queue the model behind the kernels before it when Core AI allows it, which
     * {@link CoreAI#load} finds out with three runs of the model. With {@code false} those runs are
     * skipped, and the host waits for the kernels before every run and for the run itself.
     */
    public CoreAIOptions queued(boolean enabled) {
        return new CoreAIOptions(computeUnit, function, enabled, inputs, states, outputs);
    }

    /** These options, with the model's inputs passed to a task in this order. */
    public CoreAIOptions inputs(String... names) {
        return new CoreAIOptions(computeUnit, function, queued, List.of(names), states, outputs);
    }

    /** These options, with the model's states passed to a task in this order, after the inputs. */
    public CoreAIOptions states(String... names) {
        return new CoreAIOptions(computeUnit, function, queued, inputs, List.of(names), outputs);
    }

    /** These options, with the model's outputs passed to a task in this order, after the inputs and states. */
    public CoreAIOptions outputs(String... names) {
        return new CoreAIOptions(computeUnit, function, queued, inputs, states, List.of(names));
    }

    public ComputeUnit getComputeUnit() {
        return computeUnit;
    }

    public String getFunction() {
        return function;
    }

    public boolean isQueued() {
        return queued;
    }

    /** The order of the inputs, or an empty list for the model's own. */
    public List<String> getInputs() {
        return inputs;
    }

    /** The order of the states, or an empty list for the model's own. */
    public List<String> getStates() {
        return states;
    }

    /** The order of the outputs, or an empty list for the model's own. */
    public List<String> getOutputs() {
        return outputs;
    }

    @Override
    public String toString() {
        return "CoreAIOptions[computeUnit=" + computeUnit + ", function=" + function + ", queued=" + queued + ", inputs=" + inputs + ", states=" + states + ", outputs=" + outputs + "]";
    }
}
