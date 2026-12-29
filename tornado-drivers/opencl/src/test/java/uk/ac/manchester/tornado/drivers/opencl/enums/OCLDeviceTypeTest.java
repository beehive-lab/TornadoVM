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
package uk.ac.manchester.tornado.drivers.opencl.enums;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class OCLDeviceTypeTest {

    private static final long DEFAULT = 1, CPU = 1 << 1, GPU = 1 << 2, ACCELERATOR = 1 << 3, CUSTOM = 1 << 4;

    @Test
    public void singleBits() {
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_DEFAULT, OCLDeviceType.toDeviceType(DEFAULT));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_CPU, OCLDeviceType.toDeviceType(CPU));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_GPU, OCLDeviceType.toDeviceType(GPU));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_ACCELERATOR, OCLDeviceType.toDeviceType(ACCELERATOR));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_CUSTOM, OCLDeviceType.toDeviceType(CUSTOM));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_ALL, OCLDeviceType.toDeviceType(0xFFFFFFFFL));
        assertEquals(OCLDeviceType.Unknown, OCLDeviceType.toDeviceType(0));
    }

    /** Oclgrind reports GPU | ACCELERATOR | CPU | DEFAULT; it was Unknown, and the runtime dropped the device. */
    @Test
    public void combinedBitsTakeTheMostSpecific() {
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_GPU, OCLDeviceType.toDeviceType(GPU | ACCELERATOR | CPU | DEFAULT));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_GPU, OCLDeviceType.toDeviceType(GPU | DEFAULT));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_CPU, OCLDeviceType.toDeviceType(CPU | DEFAULT));
        assertEquals(OCLDeviceType.CL_DEVICE_TYPE_ACCELERATOR, OCLDeviceType.toDeviceType(ACCELERATOR | CPU));
    }
}
