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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class UniqueNamesTest {

    @Test
    public void repeatedNamesGetTheNextSuffix() {
        var names = new UniqueNames(".");
        assertEquals("x", names.unique("x"));
        assertEquals("x.1", names.unique("x"));
        assertEquals("y", names.unique("y"));
        assertEquals("x.2", names.unique("x"));
    }

    @Test
    public void aSuffixedNameThatIsAlreadyTakenIsSkipped() {
        var names = new UniqueNames("_");
        assertEquals("x_1", names.unique("x_1"));
        assertEquals("x", names.unique("x"));
        assertEquals("x_2", names.unique("x"));
        assertTrue(names.add("x_3"));
        assertFalse(names.add("x_3"));
        assertEquals("x_4", names.unique("x"));
        assertEquals("x_1_1", names.unique("x_1"));
    }
}
