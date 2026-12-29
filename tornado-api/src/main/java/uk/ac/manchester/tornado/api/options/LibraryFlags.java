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
 * Options of the native-library bindings (MLX, cuDNN, NCCL, cuDF, cuVS, Parquet).
 */
public final class LibraryFlags {

    private static final OptionCategory CATEGORY = OptionCategory.LIBRARIES;

    public static final Option<Boolean> MLX_ASYNC = Option.bool("tornado.mlx.async") //
            .defaultValue(false) //
            .description("Commit MLX library tasks without waiting for the GPU; library calls only encode GPU work.") //
            .category(CATEGORY).build();

    public static final Option<String> MLX_METALLIB = Option.string("tornado.mlx.metallib") //
            .noDefault("the mlx.metallib installed next to libmlx") //
            .description("Path of MLX's compiled kernel library (`mlx.metallib`).") //
            .category(CATEGORY).build();

    public static final Option<Boolean> CUDNN_DETERMINISTIC = Option.bool("tornado.cudnn.deterministic") //
            .defaultValue(false) //
            .description("Choose only deterministic cuDNN algorithms.") //
            .category(CATEGORY).build();

    public static final Option<Long> NCCL_SPIN_WAIT_MICROS = Option.longValue("tornado.nccl.spin.wait.micros") //
            .defaultValue(1000L) //
            .description("Microseconds NCCL rank threads and the caller spin before parking; 0 parks at once.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.nccl.spinWaitMicros", NEXT_RELEASE).build();

    public static final Option<String> CUDNN_FP32_MATH = Option.choice("tornado.cudnn.fp32.math", "default", "fma") //
            .defaultValue("default") //
            .description("FP32 convolutions: `fma` runs them in FP32 arithmetic; `default` lets cuDNN use TF32 where the device has it. "
                    + "For one program, use `CuDnn.setStrictFp32`.") //
            .category(CATEGORY).dynamic().deprecatedKey("tornado.cudnn.fp32Math", NEXT_RELEASE).build();

    public static final Option<String> TIER = Option.choice("tornado.lib.tier", "auto", "portable") //
            .defaultValue("auto") //
            .description("Library tier: `auto` uses the vendor library (cuDF, cuVS, ...) where it loads; `portable` hands every call to the "
                    + "portable TornadoVM kernels on every device.") //
            .category(CATEGORY).dynamic().build();

    public static final Option<Boolean> CONTEXT_POOL = Option.bool("tornado.lib.context.pool") //
            .defaultValue(true) //
            .description("Share library contexts (cuBLAS, cuDNN, cuFFT, ... handles and workspaces) between execution plans through a pool per "
                    + "library and device; `false` gives every plan contexts of its own.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> CONTEXT_POOL_LOG = Option.bool("tornado.lib.context.pool.log") //
            .defaultValue(false) //
            .description("Print a line to stderr when a library context pool grows, and each pool's size and waits at shutdown.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> GPU_TARGET_CHECK = Option.bool("tornado.lib.gpu.target.check") //
            .defaultValue(true) //
            .description("Use a ROCm library only on AMD GPUs it has code for; `false` skips the check.") //
            .category(CATEGORY).internal().dynamic().deprecatedKey("tornado.lib.gpuTargetCheck", NEXT_RELEASE).build();

    public static final Option<String> CUDF_GPU_TARGETS = Option.string("tornado.lib.cudf.gpu.targets") //
            .noDefault("the architectures in the loaded library") //
            .description("Comma-separated AMD GPU architectures hipDF is taken to have code for, instead of those read from the library.") //
            .category(CATEGORY).internal().dynamic().deprecatedKey("tornado.lib.cudf.gpuTargets", NEXT_RELEASE).build();

    public static final Option<String> CUVS_GPU_TARGETS = Option.string("tornado.lib.cuvs.gpu.targets") //
            .noDefault("the architectures in the loaded library") //
            .description("Comma-separated AMD GPU architectures hipVS is taken to have code for, instead of those read from the library.") //
            .category(CATEGORY).internal().dynamic().deprecatedKey("tornado.lib.cuvs.gpuTargets", NEXT_RELEASE).build();

    public static final Option<String> CUDF_LIBRARY = Option.choice("tornado.cudf.library", "auto", "cudf", "hipdf") //
            .defaultValue("auto") //
            .description("Library behind the cuDF bindings: `cudf`, `hipdf`, or `auto` for cuDF where it loads, else hipDF.") //
            .category(CATEGORY).build();

    public static final Option<String> CUVS_LIBRARY = Option.choice("tornado.cuvs.library", "auto", "cuvs", "hipvs") //
            .defaultValue("auto") //
            .description("Library behind the cuVS bindings: `cuvs`, `hipvs`, or `auto` to choose by the backend.") //
            .category(CATEGORY).build();

    public static final Option<String> NCCL_LIBRARY = Option.choice("tornado.nccl.library", "auto", "nccl", "rccl") //
            .defaultValue("auto") //
            .description("Collective library: `nccl`, `rccl`, or `auto` for RCCL on HIP devices and NCCL elsewhere.") //
            .category(CATEGORY).build();

    public static final Option<String> HIPCOMP_LIBRARY = Option.string("tornado.hipcomp.library") //
            .noDefault("the bundled libhipcomp.so") //
            .description("Path or name of the hipCOMP library that decompresses Parquet pages on AMD GPUs.") //
            .category(CATEGORY).build();

    public static final Option<Boolean> PORTABLE_DENSE_GROUP_BY = Option.bool("tornado.portable.dense.group.by") //
            .defaultValue(true) //
            .description("Group small integer keys by direct indexing in the portable tier; `false` always sorts.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.portable.denseGroupBy", NEXT_RELEASE).build();

    public static final Option<Integer> PARQUET_PREFETCH = Option.integer("tornado.parquet.prefetch") //
            .defaultValue(4) //
            .description("Parquet reads the prefetcher prepares or runs at once.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> PARQUET_PREFETCH_UPLOAD = Option.bool("tornado.parquet.prefetch.upload") //
            .defaultValue(true) //
            .description("Upload a prefetched Parquet read ahead, on a stream of its own; `false` lets the read upload it.") //
            .category(CATEGORY).internal().dynamic().deprecatedKey("tornado.parquet.prefetchUpload", NEXT_RELEASE).build();

    public static final Option<Boolean> PARQUET_STAGE2 = Option.bool("tornado.parquet.stage2") //
            .defaultValue(true) //
            .description("Decompress the pages of a Parquet read without nulls in parallel and parse them on the device.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> PARQUET_GPU_VERBOSE = Option.bool("tornado.parquet.gpu.verbose") //
            .defaultValue(false) //
            .description("Print why a Parquet read falls back to the host decoder.") //
            .category(CATEGORY).internal().build();

    public static final Option<Boolean> PARQUET_DECODE_ALL = Option.bool("tornado.parquet.decode.all") //
            .defaultValue(true) //
            .description("Decode all columns of a Parquet read in one launch; `false` decodes a column a launch.") //
            .category(CATEGORY).internal().deprecatedKey("tornado.parquet.decodeAll", NEXT_RELEASE).build();

    private LibraryFlags() {
    }
}
