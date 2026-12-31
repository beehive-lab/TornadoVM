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
 */
import uk.ac.manchester.tornado.runtime.TornadoBackendProvider;

module tornado.drivers.hip {
    requires transitive tornado.api;
    requires transitive tornado.runtime;
    requires tornado.drivers.common;

    exports uk.ac.manchester.tornado.drivers.hip;
    exports uk.ac.manchester.tornado.drivers.hip.enums;
    exports uk.ac.manchester.tornado.drivers.hip.exceptions;
    exports uk.ac.manchester.tornado.drivers.hip.mm;
    exports uk.ac.manchester.tornado.drivers.hip.runtime;
    exports uk.ac.manchester.tornado.drivers.hip.power;
    exports uk.ac.manchester.tornado.drivers.hip.scheduler;
    exports uk.ac.manchester.tornado.drivers.hip.natives;

    provides TornadoBackendProvider with
            uk.ac.manchester.tornado.drivers.hip.HIPTornadoDriverProvider;
}
