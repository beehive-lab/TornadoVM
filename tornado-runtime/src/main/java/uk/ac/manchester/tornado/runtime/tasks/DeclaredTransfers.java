/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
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
 *
 */
package uk.ac.manchester.tornado.runtime.tasks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;

/**
 * The objects a task-graph was told to copy to and from the device, with the mode of each copy.
 */
final class DeclaredTransfers {

    private final List<StreamingObject> inputs;
    private final List<StreamingObject> outputs;
    /** The inputs that are copied on every execution. */
    private final List<Object> streamIn;
    /** The outputs that are copied without being asked for, so all but those under demand. */
    private final List<Object> streamOut;

    /**
     * The access of every object this graph streams in or out, keyed by identity. A consumer graph
     * looks up each object it consumes in its producer's lists on every execution, and a linear
     * scan of those lists costs a plan with many shared buffers milliseconds per execution. Rebuilt
     * when either list has changed size; the lists are unmodifiable once the graph is snapshotted.
     */
    private IdentityHashMap<Object, Access> accessByIdentity;
    private int accessInputs = -1;
    private int accessOutputs = -1;

    DeclaredTransfers() {
        this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    private DeclaredTransfers(List<StreamingObject> inputs, List<StreamingObject> outputs, List<Object> streamIn, List<Object> streamOut) {
        this.inputs = inputs;
        this.outputs = outputs;
        this.streamIn = streamIn;
        this.streamOut = streamOut;
    }

    /** An unmodifiable view, for an immutable task-graph. */
    DeclaredTransfers snapshot() {
        return new DeclaredTransfers(Collections.unmodifiableList(inputs), Collections.unmodifiableList(outputs), Collections.unmodifiableList(streamIn), Collections.unmodifiableList(streamOut));
    }

    void addInput(int mode, Object object) {
        inputs.add(new StreamingObject(mode, object));
        if (mode == DataTransferMode.EVERY_EXECUTION) {
            streamIn.add(object);
        }
    }

    void addOutput(int mode, Object object) {
        outputs.add(new StreamingObject(mode, object));
        if (mode != DataTransferMode.UNDER_DEMAND) {
            streamOut.add(object);
        }
    }

    List<StreamingObject> inputs() {
        return inputs;
    }

    List<StreamingObject> outputs() {
        return outputs;
    }

    List<Object> streamIn() {
        return streamIn;
    }

    List<Object> streamOut() {
        return streamOut;
    }

    /** Whether this same instance is copied in or out. */
    boolean declares(Object object) {
        return inputs.stream().anyMatch(input -> input.object() == object) || outputs.stream().anyMatch(output -> output.object() == object);
    }

    /** The objects copied in or out only when the user asks for it. */
    List<Object> underDemand() {
        List<Object> objects = new ArrayList<>();
        for (List<StreamingObject> transfers : List.of(inputs, outputs)) {
            for (StreamingObject transfer : transfers) {
                if (transfer.mode() == DataTransferMode.UNDER_DEMAND) {
                    objects.add(transfer.object());
                }
            }
        }
        return objects;
    }

    boolean isCopiedOutUnderDemand(Object object) {
        for (StreamingObject outputObject : outputs) {
            if (outputObject.object().equals(object) && outputObject.mode() == DataTransferMode.UNDER_DEMAND) {
                return true;
            }
        }
        return false;
    }

    /** How the host uses {@code object}: read for an input, written for an output. */
    Access accessOf(Object object) {
        if (accessByIdentity == null || accessInputs != inputs.size() || accessOutputs != outputs.size()) {
            IdentityHashMap<Object, Access> map = new IdentityHashMap<>();
            for (StreamingObject inputStreamObject : inputs) {
                map.put(inputStreamObject.object(), Access.READ_ONLY);
            }
            for (StreamingObject outputStreamObject : outputs) {
                map.merge(outputStreamObject.object(), Access.WRITE_ONLY, (previous, write) -> previous == Access.READ_ONLY ? Access.READ_WRITE : previous);
            }
            accessByIdentity = map;
            accessInputs = inputs.size();
            accessOutputs = outputs.size();
        }
        Access access = accessByIdentity.get(object);
        if (access != null) {
            return access;
        }
        return accessByEquality(object);
    }

    /** The original lookup by {@code equals}, for an object that is not the same instance. */
    private Access accessByEquality(Object object) {
        boolean isRead = false;
        boolean isWrite = false;
        for (StreamingObject inputStreamObject : inputs) {
            if (inputStreamObject.object().equals(object)) {
                isRead = true;
            }
        }

        for (StreamingObject outputStreamObject : outputs) {
            if (outputStreamObject.object().equals(object)) {
                isWrite = true;
            }
        }

        if (isRead && isWrite) {
            return Access.READ_WRITE;
        } else if (isRead) {
            return Access.READ_ONLY;
        } else if (isWrite) {
            return Access.WRITE_ONLY;
        } else {
            return Access.NONE;
        }
    }
}
