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
package uk.ac.manchester.tornado.api.enums;

/**
 * Matrix multiply-accumulate tile shapes for the {@code KernelContext.mma*} calls. The names are
 * PTX {@code mma.sync} shapes: the CUDA backend emits that instruction, and the HIP backend
 * implements the same shapes and per-lane fragment layouts on AMD matrix cores (MFMA on CDNA,
 * WMMA on RDNA3/RDNA4).
 *
 * <p>A shape is only the M/N/K tile geometry; the operand element type comes from
 * the KernelContext method used:
 * <ul>
 *   <li>{@code M16N8K16} - fp16 ({@code mma}, f32 accumulator, sm_80+) or
 *       bf16 ({@code mmaBF16}, f32 accumulator, sm_80+ on CUDA, matrix cores on HIP)</li>
 *   <li>{@code M16N8K32} - int8 ({@code mmaInt8}, s32 accumulator, sm_80+) or
 *       FP8 E4M3/E5M2 ({@code mmaFP8E4M3}/{@code mmaFP8E5M2}, f32 accumulator,
 *       sm_89+ on CUDA, FP8 matrix cores on HIP)</li>
 *   <li>{@code M16N8K8} - TF32 ({@code mmaTF32}, f32 accumulator, sm_80+ on CUDA; on HIP without matrix cores)</li>
 * </ul>
 *
 * PTX instruction emitted on the CUDA backend:
 *   mma.sync.aligned.{shape}.row.col.{acc}.{ab}.{ab}.{acc}
 */
public enum MMAShape {
    M16N8K16("m16n8k16"),
    M16N8K32("m16n8k32"),
    M16N8K8("m16n8k8");

    private final String shapeName;

    MMAShape(String shapeName) {
        this.shapeName = shapeName;
    }

    /**
     * The shape as written in an instruction name, for example {@code "m16n8k16"}.
     *
     * @since 8.3.0
     */
    public String shapeName() {
        return shapeName;
    }

    /**
     * @deprecated since 8.3.0, use {@link #shapeName()}: the shape is not PTX-only, the HIP backend
     *     uses it too.
     */
    @Deprecated(since = "8.3.0")
    public String getPtxName() {
        return shapeName;
    }
}
