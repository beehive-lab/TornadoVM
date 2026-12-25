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
package uk.ac.manchester.tornado.tc.codegen.hlo;

/** The compiler a module is for: they accept different parts of HLO. */
public enum HloTarget {
    /**
     * {@code neuronx-cc}, for AWS Trainium: it has no {@code while}, {@code xor}, arithmetic shift or empty
     * tensors, computes integer scatters in {@code f32}, and fails when a {@code remainder} is an array index.
     */
    NEURON,
    /** XLA, for Google TPUs: all of HLO. */
    XLA;

    boolean isComplete() {
        return this == XLA;
    }
}
