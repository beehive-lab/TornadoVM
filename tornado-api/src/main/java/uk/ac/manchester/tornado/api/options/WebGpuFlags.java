/*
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
package uk.ac.manchester.tornado.api.options;

/** Options of the WebGPU backend. */
public final class WebGpuFlags {

    private static final OptionCategory CATEGORY = OptionCategory.WEBGPU;

    public static final Option<String> LIBRARY = Option.string("tornado.webgpu.library") //
            .defaultValue("") //
            .description("Path of the wgpu-native library; empty searches the system, `/opt/homebrew/lib` and `/usr/local/lib`.") //
            .category(CATEGORY).build();

    public static final Option<Integer> PRIORITY = Option.integer("tornado.webgpu.priority") //
            .defaultValue(0) //
            .description("Priority of the WebGPU backend when choosing the default backend; the highest priority comes first.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> BOUNDS_CHECKS = Option.bool("tornado.webgpu.bounds.check") //
            .defaultValue(true) //
            .description("Keep a kernel's accesses inside its buffers, as WebGPU does. `false` removes the checks; an access outside a buffer is then undefined.") //
            .category(CATEGORY).build();

    private WebGpuFlags() {
    }
}
