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

/** Options of the TPU backend. */
public final class TpuFlags {

    private static final OptionCategory CATEGORY = OptionCategory.TPU;

    public static final Option<String> PLUGIN = Option.string("tornado.tpu.plugin") //
            .defaultValue("") //
            .description("Path of the PJRT plugin that drives the device, such as `libtpu.so`. Empty takes the `TPU_LIBRARY_PATH` environment "
                    + "variable, and without that `libtpu.so` from the system's library path.") //
            .category(CATEGORY).build();

    public static final Option<Integer> PRIORITY = Option.integer("tornado.tpu.priority") //
            .defaultValue(0) //
            .description("Priority of the TPU backend when choosing the default backend; the highest priority comes first.") //
            .category(CATEGORY).build();

    private TpuFlags() {
    }
}
