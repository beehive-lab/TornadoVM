/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.drivers.opencl.ffm;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.exceptions.TornadoOutOfMemoryException;
import uk.ac.manchester.tornado.drivers.opencl.exceptions.OCLException;

/** Every status other than CL_SUCCESS has to end in an exception that names the call and the error. */
public class OpenCLStatusTest {

    @Test
    public void testSuccess() {
        assertDoesNotThrow(() -> OpenCLStatus.check(0, "clFinish"));
    }

    @Test
    public void testFailureNamesCallAndError() {
        var failure = assertThrows(OCLException.class, () -> OpenCLStatus.check(-54, "clEnqueueNDRangeKernel"));
        assertEquals("clEnqueueNDRangeKernel failed: CL_INVALID_WORK_GROUP_SIZE (-54)", failure.getMessage());
    }

    @Test
    public void testUnknownErrorKeepsItsNumber() {
        var failure = assertThrows(OCLException.class, () -> OpenCLStatus.check(-9999, "clFinish"));
        assertTrue(failure.getMessage().contains("-9999"), failure.getMessage());
    }

    @Test
    public void testOutOfDeviceMemory() {
        assertThrows(TornadoOutOfMemoryException.class, () -> OpenCLStatus.check(-4, "clEnqueueWriteBuffer"));
    }
}
