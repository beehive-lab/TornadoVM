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
package uk.ac.manchester.tornado.drivers.tpu.pjrt;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.drivers.tpu.pjrt.PjrtApi.Function;

/**
 * A PJRT client: the devices of a plugin that this process can use, and the buffers and executables on
 * them. Those are handles of the plugin's; whoever gets one destroys it.
 */
public final class PjrtClient {

    /** {@code PJRT_HostBufferSemantics_kImmutableOnlyDuringCall}: the plugin has read the host memory when the call returns. */
    private static final int IMMUTABLE_ONLY_DURING_CALL = 0;

    /** Fields of {@code PJRT_ExecuteOptions}. */
    private static final int EXECUTE_OPTIONS_FIELDS = 18;

    /**
     * A device.
     *
     * @param handle      the {@code PJRT_Device}
     * @param id          its id among the devices of the client
     * @param kind        the vendor's name for this kind of device
     * @param description a string that tells it from the client's other devices
     */
    public record Device(long handle, int id, String kind, String description) {
    }

    /** The buffers an execution returns, and the event for its end. */
    public record Execution(long[] outputs, long event) {
    }

    private final PjrtApi api;
    private final long client;
    private final String platformName;
    private final String platformVersion;
    private final List<Device> devices;

    public PjrtClient(PjrtApi api) {
        this.api = api;
        try (var call = api.call(Function.CLIENT_CREATE, 9)) {
            client = call.invoke().get(6);
        }
        try (var call = api.call(Function.CLIENT_PLATFORM_NAME, 3).set(0, client)) {
            platformName = call.invoke().getString(1);
        }
        try (var call = api.call(Function.CLIENT_PLATFORM_VERSION, 3).set(0, client)) {
            platformVersion = call.invoke().getString(1);
        }
        var found = new ArrayList<Device>();
        try (var call = api.call(Function.CLIENT_ADDRESSABLE_DEVICES, 3).set(0, client)) {
            for (long device : call.invoke().getPointers(1)) {
                found.add(describe(device));
            }
        }
        devices = List.copyOf(found);
    }

    private Device describe(long device) {
        long description;
        try (var call = api.call(Function.DEVICE_GET_DESCRIPTION, 2).set(0, device)) {
            description = call.invoke().get(1);
        }
        try (var id = api.call(Function.DEVICE_DESCRIPTION_ID, 2).set(0, description); //
                var kind = api.call(Function.DEVICE_DESCRIPTION_KIND, 3).set(0, description); //
                var text = api.call(Function.DEVICE_DESCRIPTION_TO_STRING, 3).set(0, description)) {
            return new Device(device, id.invoke().getInt(1), kind.invoke().getString(1), text.invoke().getString(1));
        }
    }

    public PjrtApi api() {
        return api;
    }

    public String platformName() {
        return platformName;
    }

    public String platformVersion() {
        return platformVersion;
    }

    /** The devices attached to this host. */
    public List<Device> devices() {
        return devices;
    }

    /** The bytes the device can allocate, or -1 when the plugin does not say. */
    public long memoryBytes(Device device) {
        try (var call = api.call(Function.DEVICE_MEMORY_STATS, 24).set(0, device.handle())) {
            call.invoke();
            return call.getBoolean(9) ? call.get(8) : -1;
        } catch (PjrtException e) {
            return -1;
        }
    }

    /** Compiles a serialised {@code HloModuleProto} for {@code device}; returns a {@code PJRT_LoadedExecutable}. */
    public long compile(byte[] module, Device device) {
        try (var call = api.call(Function.CLIENT_COMPILE, 5)) {
            var code = call.bytes(module);
            var format = "hlo".getBytes(StandardCharsets.US_ASCII);
            var program = call.struct(4);
            program.set(ValueLayout.JAVA_LONG, 16, code.address());
            program.set(ValueLayout.JAVA_LONG, 24, module.length);
            program.set(ValueLayout.JAVA_LONG, 32, call.bytes(format).address());
            program.set(ValueLayout.JAVA_LONG, 40, format.length);
            return call.set(0, client).set(1, program).set(2, compileOptions(device.id())).invoke().get(4);
        }
    }

    /**
     * A serialised {@code CompileOptionsProto} for one device: {@code executable_build_options} (3) with
     * {@code num_replicas} (4) and {@code num_partitions} (5) of 1, and {@code device_assignment} (9), which has
     * {@code replica_count} (1), {@code computation_count} (2) and for the only computation (3) its device ids (1).
     */
    static byte[] compileOptions(int device) {
        var ids = varint(device);
        var assignment = message(new byte[] { 1 << 3, 1, 2 << 3, 1 }, field(3, field(1, ids)));
        // device_ordinal (1) of -1: the assignment gives the device.
        return field(3, message(new byte[] { 1 << 3 }, varint(-1), new byte[] { 4 << 3, 1, 5 << 3, 1 }, field(9, assignment)));
    }

    private static byte[] field(int number, byte[] content) {
        return message(varint((long) number << 3 | 2), varint(content.length), content);
    }

    private static byte[] varint(long value) {
        var out = new ByteArrayOutputStream();
        for (; (value & ~0x7FL) != 0; value >>>= 7) {
            out.write((int) (value & 0x7F | 0x80));
        }
        out.write((int) value);
        return out.toByteArray();
    }

    private static byte[] message(byte[]... parts) {
        var out = new ByteArrayOutputStream();
        for (var part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    /**
     * Copies host memory into a new buffer on {@code device}.
     *
     * @param type       {@code PJRT_Buffer_Type} of the elements
     * @param dimensions none for a scalar
     */
    public long upload(MemorySegment data, int type, long[] dimensions, Device device) {
        long buffer;
        long event;
        try (var call = api.call(Function.CLIENT_BUFFER_FROM_HOST_BUFFER, 13)) {
            call.set(0, client).set(1, data).set(2, type).set(3, call.longs(dimensions)).set(4, dimensions.length) //
                    .set(7, IMMUTABLE_ONLY_DURING_CALL).set(8, device.handle()).invoke();
            event = call.get(11);
            buffer = call.get(12);
        }
        if (event != 0) {
            await(event);
        }
        return buffer;
    }

    /** Copies a whole buffer to host memory, once the work that computes it has finished. */
    public void download(long buffer, MemorySegment data) {
        long event;
        try (var call = api.call(Function.BUFFER_TO_HOST_BUFFER, 5)) {
            event = call.set(0, buffer).set(2, data).set(3, data.byteSize()).invoke().get(4);
        }
        if (event != 0) {
            await(event);
        }
    }

    /** Starts an executable on the device it was compiled for. */
    public Execution execute(long executable, long[] arguments, int results) {
        try (var call = api.call(Function.LOADED_EXECUTABLE_EXECUTE, 8)) {
            var outputs = call.longs(new long[results]);
            var event = call.longs(0);
            call.set(0, executable).set(1, call.struct(EXECUTE_OPTIONS_FIELDS)) //
                    .set(2, call.longs(call.longs(arguments).address())).set(3, 1).set(4, arguments.length) //
                    .set(5, call.longs(outputs.address())).set(6, event).invoke();
            return new Execution(outputs.asSlice(0, 8L * results).toArray(ValueLayout.JAVA_LONG), event.get(ValueLayout.JAVA_LONG, 0));
        }
    }

    /** Waits for an event and destroys it, also when what it stands for failed, which it throws. */
    public void await(long event) {
        try (var call = api.call(Function.EVENT_AWAIT, 1).set(0, event)) {
            call.invoke();
        } finally {
            destroy(Function.EVENT_DESTROY, event);
        }
    }

    /** Whether the work an event stands for has ended. */
    public boolean isReady(long event) {
        try (var call = api.call(Function.EVENT_IS_READY, 2).set(0, event)) {
            return call.invoke().getBoolean(1);
        }
    }

    /** Frees the buffer once no work uses it. */
    public void destroyBuffer(long buffer) {
        destroy(Function.BUFFER_DESTROY, buffer);
    }

    public void destroyExecutable(long executable) {
        destroy(Function.LOADED_EXECUTABLE_DESTROY, executable);
    }

    /** Destroys the client, and with it access to its devices. */
    public void destroy() {
        destroy(Function.CLIENT_DESTROY, client);
    }

    private void destroy(Function function, long handle) {
        try (var call = api.call(function, 1).set(0, handle)) {
            call.invoke();
        }
    }
}
