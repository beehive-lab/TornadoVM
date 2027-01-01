/*
 * Copyright (c) 2020-2026, APT Group, Department of Computer Science,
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
open module tornado.drivers.common {
    requires transitive tornado.runtime;
    requires transitive tornado.tc.runtime;
    requires tornado.tc.debug;
    
    exports uk.ac.manchester.tornado.drivers.common;
    exports uk.ac.manchester.tornado.drivers.common.mm;
    exports uk.ac.manchester.tornado.drivers.common.utils;
    exports uk.ac.manchester.tornado.drivers.common.power;
    exports uk.ac.manchester.tornado.drivers.common.ffm;
    exports uk.ac.manchester.tornado.drivers.common.tc;

    provides uk.ac.manchester.tornado.runtime.common.KernelAccess.Provider with uk.ac.manchester.tornado.drivers.common.tc.TcAccessProvider;
}
