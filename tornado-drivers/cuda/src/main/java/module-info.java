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

module tornado.drivers.cuda {
    requires transitive tornado.api;
    requires transitive tornado.runtime;
    requires tornado.drivers.common;

    exports uk.ac.manchester.tornado.drivers.cuda;
    exports uk.ac.manchester.tornado.drivers.cuda.enums;
    exports uk.ac.manchester.tornado.drivers.cuda.exceptions;
    exports uk.ac.manchester.tornado.drivers.cuda.ffm to tornado.unittests;
    exports uk.ac.manchester.tornado.drivers.cuda.mm;
    exports uk.ac.manchester.tornado.drivers.cuda.runtime;
    exports uk.ac.manchester.tornado.drivers.cuda.power;
    exports uk.ac.manchester.tornado.drivers.cuda.scheduler;
    exports uk.ac.manchester.tornado.drivers.cuda.natives;

    provides TornadoBackendProvider with
            uk.ac.manchester.tornado.drivers.cuda.CUDATornadoDriverProvider;
}
