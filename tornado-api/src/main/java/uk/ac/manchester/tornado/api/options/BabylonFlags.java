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

/**
 * Options of the {@code tornado-babylon} module: kernels compiled from Babylon code models, and HAT programs on
 * TornadoVM devices. The module is built apart from TornadoVM with a Babylon JDK, so all of them are internal.
 */
public final class BabylonFlags {

    private static final OptionCategory CATEGORY = OptionCategory.BABYLON;

    public static final Option<String> FRONTEND = Option.choice("tornado.tc.frontend", "auto", "babylon", "bytecode") //
            .defaultValue("auto") //
            .description("What TC reads kernels from: `auto` takes code models for HAT kernels only, `babylon` for every kernel that has one, "
                    + "`bytecode` for none.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> DUMP_MODELS = Option.bool("tornado.babylon.dump.models") //
            .defaultValue(false) //
            .description("Print each lowered code model as TC reads it.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_STRICT_FP = Option.bool("tornado.hat.strict.fp") //
            .defaultValue(false) //
            .description("Run HAT kernels with strict floating point: IEEE division and square root, and no contraction.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_CUDA_GRAPH = Option.bool("tornado.hat.cuda.graph") //
            .defaultValue(false) //
            .description("Launch the plan of each HAT kernel through a CUDA graph.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_RESIDENT = Option.bool("tornado.hat.resident") //
            .defaultValue(true) //
            .description("Keep HAT buffers on the device across compute calls; `false` copies every buffer on every dispatch.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_WARM_UP = Option.bool("tornado.hat.warm.up") //
            .defaultValue(true) //
            .description("Initialise the device in the background when the HAT backend is created; `false` does it on the first dispatch.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_ZERO_COPY = Option.bool("tornado.hat.zero.copy") //
            .defaultValue(true) //
            .description("Wrap the memory of HAT buffers in place; `false` copies them into TornadoVM arrays on every dispatch.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_TRACE_RESIDENCY = Option.bool("tornado.hat.trace.residency") //
            .defaultValue(false) //
            .description("Print every upload, copy back and host write of HAT buffers.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_MEMBER_COPIES = Option.bool("tornado.hat.member.copies") //
            .defaultValue(true) //
            .description("Copy back only the member the host reads when it is a scalar; `false` copies the whole buffer.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> HAT_SHARED = Option.bool("tornado.hat.shared") //
            .defaultValue(true) //
            .description("Use one plan for all HAT kernels, so that they share device memory; `false` makes a plan per kernel.") //
            .category(CATEGORY).internal().build();

    public static final Option<Integer> HAT_PLANS = Option.integer("tornado.hat.plans") //
            .defaultValue(64) //
            .description("The most plans kept for HAT kernels; the least recently used one is closed first.") //
            .category(CATEGORY).internal().build();

    private BabylonFlags() {
    }
}
