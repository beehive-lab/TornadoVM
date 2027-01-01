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
package uk.ac.manchester.tornado.tc.ir;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Hands out names that are unique within one function: the name itself the first time, then with the
 * first free suffix 1, 2, ... It remembers where the search for each name stopped, so naming
 * {@code n} values that share a hint takes {@code n} steps and not {@code n * n}.
 */
public final class UniqueNames {

    private final String separator;
    private final Set<String> used = new HashSet<>();
    /** The first suffix not yet tried for a name. Names are never freed, so the ones below stay taken. */
    private final Map<String, Integer> nextSuffix = new HashMap<>();

    public UniqueNames(String separator) {
        this.separator = separator;
    }

    /** Takes {@code name} as it is; false if it is already taken. */
    public boolean add(String name) {
        return used.add(name);
    }

    /** {@code base} if it is free, otherwise {@code base} with the first free suffix. */
    public String unique(String base) {
        if (used.add(base)) {
            return base;
        }
        int suffix = nextSuffix.getOrDefault(base, 1);
        var candidate = base + separator + suffix;
        while (!used.add(candidate)) {
            suffix++;
            candidate = base + separator + suffix;
        }
        nextSuffix.put(base, suffix + 1);
        return candidate;
    }
}
