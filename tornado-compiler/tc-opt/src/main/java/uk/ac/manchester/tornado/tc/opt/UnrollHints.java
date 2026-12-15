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
package uk.ac.manchester.tornado.tc.opt;

import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.analysis.Analyses;

/**
 * Marks {@code [unroll]} the loops {@link FullLoopUnroll} would take but for its instruction budget:
 * a header and one body block with a constant trip count. The loop stays rolled in TC IR; backends
 * whose compiler unrolls well (CUDA) write it with {@code #pragma unroll}.
 *
 * <p>Runs at the end of the pipeline, as a loop whose inner loops were unrolled only reaches the
 * one-block shape once the CFG has been simplified. Measured with NVRTC 12.6 (sm_89) on a
 * register-tiled SGEMM (64x64 block per 256 threads, 4x4 outputs per thread, a 16-trip loop over the
 * shared-memory tiles): without the hint the loop compiles to 16 128-bit and 64 32-bit shared-memory
 * loads (456 SASS instructions); with it, to 32 128-bit loads and no 32-bit ones (408), and the
 * kernel runs 1.2-1.35x faster on an RTX 4090.</p>
 */
public final class UnrollHints implements Pass {

    /** The most instructions a hinted loop may have once unrolled. */
    static final int MAX_INSTS = 16384;

    @Override
    public String name() {
        return "unroll-hints";
    }

    @Override
    public boolean run(Function function) {
        boolean changed = false;
        for (var loop : Analyses.loops(function).loops()) {
            var candidate = FullLoopUnroll.candidate(loop).orElse(null);
            if (candidate == null || candidate.header().hasAttribute("unroll") || candidate.size() * (candidate.trips() + 1) > MAX_INSTS) {
                continue;
            }
            candidate.header().addAttribute(Attribute.of("unroll"));
            changed = true;
        }
        return changed;
    }
}
