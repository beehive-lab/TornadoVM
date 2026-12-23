/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */
open module tornado.nvcomp {
    requires transitive tornado.api;
    requires tornado.runtime;

    exports uk.ac.manchester.tornado.nvcomp;
    exports uk.ac.manchester.tornado.nvcomp.provider;

    provides uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider with //
            uk.ac.manchester.tornado.nvcomp.provider.NvCompLibraryProvider;
}
