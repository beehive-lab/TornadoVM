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

import static uk.ac.manchester.tornado.api.internal.options.Deadlines.NEXT_RELEASE;

/**
 * Options of the HIP backend. The staged-transfer options ({@code tornado.staged.*}) are shared with the CUDA
 * backend and declared in {@link CudaFlags}.
 */
public final class HipFlags {

    private static final OptionCategory CATEGORY = OptionCategory.HIP;

    public static final Option<String> COMPILE_PROFILE = Option.choice("tornado.hip.compile.profile", "default", "none", "fast", "debug", "lineinfo", "repro", "deterministic") //
            .defaultValue("default") //
            .description("Named hipRTC option bundle: `default` (none), `fast` (`-ffast-math`), `debug` (`-gline-tables-only`, so profilers can "
                    + "attribute samples to the generated HIP C++) or `repro` (`-ffp-contract=off`).") //
            .category(CATEGORY).build();

    public static final Option<String> COMPILER_FLAGS = Option.string("tornado.hip.compiler.flags") //
            .defaultValue("") //
            .description("Options passed to hipRTC, added to those of `tornado.hip.compile.profile` and a plan's `withCompilerFlags(...)`; an option "
                    + "of the same name replaces the profile's.") //
            .category(CATEGORY).build();

    public static final Option<Integer> PRIORITY = Option.integer("tornado.hip.priority") //
            .defaultValue(0) //
            .description("Priority of the HIP backend when choosing the default backend; the highest priority comes first.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> CODE_CACHE = Option.bool("tornado.hip.codecache.enable") //
            .defaultValue(true) //
            .description("Keep compiled HIP code objects on disk and reuse them in later runs, so a kernel goes through hipRTC once per "
                    + "source, device, options and toolkit.") //
            .category(CATEGORY).build();

    public static final Option<String> CODE_CACHE_DIR = Option.string("tornado.hip.codecache.dir") //
            .defaultValue("/var/hip-codecache") //
            .description("Directory, under `$TORNADOVM_HOME`, of the HIP code object cache.") //
            .category(CATEGORY).build();

    public static final Option<String> SCHEDULING = Option.choice("tornado.hip.sched", "yield", "spin", "blocking", "auto") //
            .defaultValue("yield") //
            .description("How a host thread waits for the device: `yield`, `spin`, `blocking` (sleeps until signalled) or `auto`.") //
            .category(CATEGORY).build();

    public static final Option<Integer> COMPUTE_STREAMS = Option.integer("tornado.hip.compute.streams") //
            .defaultValue(4) //
            .description("HIP streams per execution plan that independent kernels are spread over, so they can run concurrently.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> HOST_PINNING = Option.bool("tornado.hip.host.pinning") //
            .defaultValue(true) //
            .description("Pin the host memory of buffers transferred on every execution; `false` uses pageable transfers.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> HOST_PINNING_ALL = Option.bool("tornado.hip.host.pinning.all") //
            .defaultValue(false) //
            .description("Pin the host memory of every device buffer, not only of those transferred on every execution.") //
            .category(CATEGORY).build();

    public static final Option<Long> PAYLOAD_ALIGNMENT = Option.longValue("tornado.hip.payload.alignment") //
            .defaultValue(256L) //
            .description("Byte boundary the first element of a native array is aligned to in device memory. 256 keeps hipBLAS GEMMs at full "
                    + "speed; generated kernels only need 32.") //
            .category(CATEGORY).deprecatedKey("tornado.hip.payloadAlignment", NEXT_RELEASE).build();

    public static final Option<Boolean> GRAPH_ASYNC_LAUNCH = Option.bool("tornado.hip.graph.async.launch") //
            .defaultValue(false) //
            .description("Launch a HIP graph that copies nothing back to the host without waiting for it.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.hip.graph.asyncLaunch", NEXT_RELEASE).build();

    private HipFlags() {
    }
}
