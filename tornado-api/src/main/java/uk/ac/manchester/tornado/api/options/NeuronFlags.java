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
package uk.ac.manchester.tornado.api.options;

/** Options of the Neuron backend (AWS Trainium). */
public final class NeuronFlags {

    private static final OptionCategory CATEGORY = OptionCategory.NEURON;

    public static final Option<String> TARGET = Option.choice("tornado.neuron.target", "trn1", "trn1n", "trn2", "trn2n", "trn3") //
            .defaultValue("trn2") //
            .description("Instance family kernels are compiled for (`neuronx-cc --target`).") //
            .category(CATEGORY).build();

    public static final Option<String> COMPILER = Option.string("tornado.neuron.compiler") //
            .defaultValue("neuronx-cc") //
            .description("Command that runs the Neuron compiler, with any leading arguments, separated by spaces.") //
            .category(CATEGORY).build();

    public static final Option<String> COMPILER_FLAGS = Option.string("tornado.neuron.compiler.flags") //
            .defaultValue("") //
            .description("Options passed to `neuronx-cc compile`, before those of a plan's `withCompilerFlags(...)`.") //
            .category(CATEGORY).build();

    public static final Option<String> RUNTIME_LIBRARY = Option.string("tornado.neuron.runtime.library") //
            .defaultValue("") //
            .description("Path of the Neuron runtime library; empty searches the system and `/opt/aws/neuron/lib` for `libnrt.so.1`.") //
            .category(CATEGORY).build();

    public static final Option<Integer> PRIORITY = Option.integer("tornado.neuron.priority") //
            .defaultValue(0) //
            .description("Priority of the Neuron backend when choosing the default backend; the highest priority comes first.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> CODE_CACHE = Option.bool("tornado.neuron.codecache.enable") //
            .defaultValue(true) //
            .description("Keep compiled Neuron executables on disk and reuse them in later runs.") //
            .category(CATEGORY).build();

    public static final Option<String> CODE_CACHE_DIR = Option.string("tornado.neuron.codecache.dir") //
            .defaultValue("/var/neuron-codecache") //
            .description("Directory, under `$TORNADOVM_HOME`, of the Neuron executable cache.") //
            .category(CATEGORY).build();

    private NeuronFlags() {
    }
}
