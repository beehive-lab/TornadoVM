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
package uk.ac.manchester.tornado.drivers.common;

import uk.ac.manchester.tornado.api.enums.TornadoExecutionStatus;

/**
 * The execution status of a device command, for all backends. The values are those of OpenCL's
 * {@code CL_EVENT_COMMAND_EXECUTION_STATUS}, which the other backends report too.
 */
public enum CommandExecutionStatus {

    COMPLETE(0, TornadoExecutionStatus.COMPLETE),
    RUNNING(1, TornadoExecutionStatus.RUNNING),
    SUBMITTED(2, TornadoExecutionStatus.SUBMITTED),
    QUEUED(3, TornadoExecutionStatus.QUEUED),
    ERROR(-1, TornadoExecutionStatus.ERROR);

    private final int value;
    private final TornadoExecutionStatus tornadoStatus;

    CommandExecutionStatus(int value, TornadoExecutionStatus tornadoStatus) {
        this.value = value;
        this.tornadoStatus = tornadoStatus;
    }

    /**
     * The status with the given value. Any value that is not a known status is an {@link #ERROR}: a driver reports a
     * failed command as a negative error code.
     */
    public static CommandExecutionStatus of(int value) {
        return switch (value) {
            case 0 -> COMPLETE;
            case 1 -> RUNNING;
            case 2 -> SUBMITTED;
            case 3 -> QUEUED;
            default -> ERROR;
        };
    }

    public int getValue() {
        return value;
    }

    public TornadoExecutionStatus toTornadoExecutionStatus() {
        return tornadoStatus;
    }
}
