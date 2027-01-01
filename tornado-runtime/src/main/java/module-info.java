/*
 * Copyright (c) 2019-2026, APT Group, Department of Computer Science,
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
import uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider;

open module tornado.runtime {
    requires java.logging;
    // Not for TornadoVM's own code: the compression codecs bundled (shaded) in tornado-portable-parquet,
    // an automatic module, use sun.misc.Unsafe and cannot require jdk.unsupported themselves.
    requires jdk.unsupported;

    requires transitive tornado.api;
    requires java.management;
    requires jdk.management;

    exports uk.ac.manchester.tornado.runtime;
    exports uk.ac.manchester.tornado.runtime.ffm;
    exports uk.ac.manchester.tornado.runtime.analyzer;
    exports uk.ac.manchester.tornado.runtime.common;
    exports uk.ac.manchester.tornado.runtime.common.enums;
    exports uk.ac.manchester.tornado.runtime.common.exceptions;
    exports uk.ac.manchester.tornado.runtime.domain;
    exports uk.ac.manchester.tornado.runtime.graph;
    exports uk.ac.manchester.tornado.runtime.graph.nodes;
    exports uk.ac.manchester.tornado.runtime.library;
    exports uk.ac.manchester.tornado.runtime.library.spi;
    exports uk.ac.manchester.tornado.runtime.profiler;
    exports uk.ac.manchester.tornado.runtime.tasks;
    exports uk.ac.manchester.tornado.runtime.tasks.meta;
    exports uk.ac.manchester.tornado.runtime.utils;

    uses TornadoBackendProvider;
    uses uk.ac.manchester.tornado.runtime.common.KernelAccess.Provider;
    uses TornadoLibraryProvider;
}
