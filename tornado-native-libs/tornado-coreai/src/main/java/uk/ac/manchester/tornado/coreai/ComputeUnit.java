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

/**
 * Where Core AI should run a model. Except for {@link #CPU_ONLY} this is a preference: Core AI may
 * still run a part of the model, or all of it, elsewhere.
 */
public enum ComputeUnit {

    /** Core AI's own choice. */
    DEFAULT(0),

    /** The CPU, and nothing else. */
    CPU_ONLY(1),

    /** The GPU where possible. */
    GPU(2),

    /** The Neural Engine where possible. */
    NEURAL_ENGINE(4);

    private final int value;

    ComputeUnit(int value) {
        this.value = value;
    }

    /** The value {@code libtornado-coreai} uses. */
    public int value() {
        return value;
    }
}
