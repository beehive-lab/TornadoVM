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
/**
 * The TC pipeline driver: options, stage instrumentation, dumps and JFR events.
 */
module tornado.tc.runtime {
    requires transitive tornado.tc.frontend;
    requires transitive tornado.tc.opt;
    requires transitive tornado.tc.codegen;
    requires transitive tornado.tc.tornado;
    requires jdk.jfr;

    exports uk.ac.manchester.tornado.tc.runtime;
}
