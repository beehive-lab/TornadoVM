/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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

public enum OCLDeviceType {

    // @formatter:off
    Unknown (-1),
	CL_DEVICE_TYPE_DEFAULT(1 << 0),
	CL_DEVICE_TYPE_CPU(1 << 1),
	CL_DEVICE_TYPE_GPU(1 << 2),
	CL_DEVICE_TYPE_ACCELERATOR(1 << 3),
	CL_DEVICE_TYPE_CUSTOM(1 << 4),
	CL_DEVICE_TYPE_ALL(0xFFFFFFFFL);
    // @formatter:on

    private final long value;

    OCLDeviceType(final long v) {
        value = v;
    }

    public long getValue() {
        return value;
    }

    /**
     * The type of a device from its {@code CL_DEVICE_TYPE}, a bitfield. A device may set several bits:
     * Oclgrind, the OpenCL simulator, reports {@code GPU | ACCELERATOR | CPU | DEFAULT}, and some drivers
     * add {@code DEFAULT} to the device they prefer. Such a device takes its most specific bit (GPU, then
     * accelerator, CPU, custom, default) instead of {@link #Unknown}, which made the runtime drop it.
     */
    public static OCLDeviceType toDeviceType(final long v) {
        if ((v & 0xFFFFFFFFL) == 0xFFFFFFFFL) {
            return OCLDeviceType.CL_DEVICE_TYPE_ALL;
        }
        for (var type : new OCLDeviceType[] { CL_DEVICE_TYPE_GPU, CL_DEVICE_TYPE_ACCELERATOR, CL_DEVICE_TYPE_CPU, CL_DEVICE_TYPE_CUSTOM, CL_DEVICE_TYPE_DEFAULT }) {
            if ((v & type.value) != 0) {
                return type;
            }
        }
        return OCLDeviceType.Unknown;
    }
}
