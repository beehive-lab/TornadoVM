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
package uk.ac.manchester.tornado.drivers.webgpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import uk.ac.manchester.tornado.runtime.common.KernelStackFrame;

/** The arguments of a launch, in the order of the kernel's parameters. */
public final class WebGpuKernelStackFrame implements KernelStackFrame {

    private final List<CallArgument> arguments = new ArrayList<>();
    private boolean valid = true;

    @Override
    public void reset() {
        arguments.clear();
    }

    @Override
    public List<CallArgument> getCallArguments() {
        return arguments;
    }

    @Override
    public void addCallArgument(Object value, boolean isReferenceType) {
        arguments.add(new CallArgument(value, isReferenceType));
    }

    @Override
    public void setKernelContext(HashMap<Integer, Integer> map) {
        // the launch passes the grid with the scalar arguments
    }

    @Override
    public boolean isValid() {
        return valid;
    }

    @Override
    public void invalidate() {
        valid = false;
    }
}
