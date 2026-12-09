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
package uk.ac.manchester.tornado.cudnn.provider;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * System properties shared by the DNN providers: cuDNN on the CUDA backend and MIOpen on the HIP backend.
 */
final class DnnOptions {

    /** Restricts convolutions to algorithms (cuDNN) or solutions (MIOpen) the library reports as deterministic. */
    static final String DETERMINISTIC = "tornado.dnn.deterministic";

    /** The pre-8.3.0 name of {@link #DETERMINISTIC}, still honoured. */
    static final String DETERMINISTIC_DEPRECATED = "tornado.cudnn.deterministic";

    private static final AtomicBoolean deprecationReported = new AtomicBoolean();

    private DnnOptions() {
    }

    /**
     * Whether {@code -Dtornado.dnn.deterministic=true}. When that property is not set, the deprecated
     * {@code -Dtornado.cudnn.deterministic} is read instead, with a one-time notice.
     */
    static boolean isDeterministic() {
        String value = System.getProperty(DETERMINISTIC);
        if (value != null) {
            return Boolean.parseBoolean(value);
        }
        String deprecated = System.getProperty(DETERMINISTIC_DEPRECATED);
        if (deprecated == null) {
            return false;
        }
        if (deprecationReported.compareAndSet(false, true)) {
            System.err.println("[TornadoVM] WARNING: -D" + DETERMINISTIC_DEPRECATED + " is deprecated since 8.3.0 and applies to MIOpen too: use -D" + DETERMINISTIC);
        }
        return Boolean.parseBoolean(deprecated);
    }
}
