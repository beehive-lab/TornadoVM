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
package uk.ac.manchester.tornado.tc.codegen;

/**
 * Whether matrix fragments take the portable lowering even where a native one exists, for comparing the two. The
 * compiler reads no system properties: the runtime sets this from {@code tornado.fragment.portable} before the
 * first compilation, because the fragment helpers are built once, when {@link Helpers} is loaded.
 */
public final class FragmentLowering {

    private static volatile boolean forcePortable;

    private FragmentLowering() {
    }

    public static void forcePortable(boolean on) {
        forcePortable = on;
    }

    static boolean portableForced() {
        return forcePortable;
    }
}
