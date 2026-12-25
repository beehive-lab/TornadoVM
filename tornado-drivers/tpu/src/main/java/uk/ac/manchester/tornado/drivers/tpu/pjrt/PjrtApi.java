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

import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_INT;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_LONG;
import static uk.ac.manchester.tornado.runtime.ffm.FFMSupport.C_POINTER;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Panama bindings for the PJRT C API ({@code xla/pjrt/c/pjrt_c_api.h}), which device plugins such as
 * {@code libtpu.so} implement. A plugin exports one symbol, {@code GetPjrtApi}, which returns a table of
 * functions. Each takes a pointer to a struct of its own with inputs and outputs, and returns an error
 * or null.
 *
 * <p>All these structs start with their size and an extension pointer, and every field after that takes
 * eight bytes (the smaller ones are padded, as each is followed by an eight-byte one or ends the struct).
 * {@link Call} therefore addresses the fields by number.
 */
public final class PjrtApi {

    /** The major version these bindings are for; within it, plugins only add to structs and to the table. */
    private static final int MAJOR_VERSION = 0;

    /** Bytes before the first function: the table's size and extension pointer, and the version struct. */
    private static final long FUNCTIONS = 40;

    private static final FunctionDescriptor FUNCTION = FunctionDescriptor.of(C_POINTER, C_POINTER);

    /** The functions the driver calls, with their position in the table. */
    public enum Function {
        ERROR_DESTROY(0, "PJRT_Error_Destroy"), //
        ERROR_MESSAGE(1, "PJRT_Error_Message"), //
        ERROR_GET_CODE(2, "PJRT_Error_GetCode"), //
        PLUGIN_INITIALIZE(3, "PJRT_Plugin_Initialize"), //
        EVENT_DESTROY(5, "PJRT_Event_Destroy"), //
        EVENT_IS_READY(6, "PJRT_Event_IsReady"), //
        EVENT_AWAIT(8, "PJRT_Event_Await"), //
        CLIENT_CREATE(10, "PJRT_Client_Create"), //
        CLIENT_DESTROY(11, "PJRT_Client_Destroy"), //
        CLIENT_PLATFORM_NAME(12, "PJRT_Client_PlatformName"), //
        CLIENT_PLATFORM_VERSION(14, "PJRT_Client_PlatformVersion"), //
        CLIENT_ADDRESSABLE_DEVICES(16, "PJRT_Client_AddressableDevices"), //
        CLIENT_COMPILE(20, "PJRT_Client_Compile"), //
        CLIENT_BUFFER_FROM_HOST_BUFFER(22, "PJRT_Client_BufferFromHostBuffer"), //
        DEVICE_DESCRIPTION_ID(23, "PJRT_DeviceDescription_Id"), //
        DEVICE_DESCRIPTION_KIND(26, "PJRT_DeviceDescription_Kind"), //
        DEVICE_DESCRIPTION_TO_STRING(28, "PJRT_DeviceDescription_ToString"), //
        DEVICE_GET_DESCRIPTION(29, "PJRT_Device_GetDescription"), //
        DEVICE_MEMORY_STATS(34, "PJRT_Device_MemoryStats"), //
        LOADED_EXECUTABLE_DESTROY(50, "PJRT_LoadedExecutable_Destroy"), //
        LOADED_EXECUTABLE_EXECUTE(55, "PJRT_LoadedExecutable_Execute"), //
        BUFFER_DESTROY(58, "PJRT_Buffer_Destroy"), //
        BUFFER_TO_HOST_BUFFER(70, "PJRT_Buffer_ToHostBuffer");

        private final int index;
        private final String symbol;

        Function(int index, String symbol) {
            this.index = index;
            this.symbol = symbol;
        }
    }

    private final MethodHandle[] functions = new MethodHandle[Function.values().length];
    private final int majorVersion;
    private final int minorVersion;

    /**
     * Loads the plugin and initialises it.
     *
     * @param library path or name of the plugin's shared library
     * @return empty when there is no such library
     */
    public static Optional<PjrtApi> load(String library) {
        var lookup = FFMSupport.loadLibrary(library);
        return lookup == null ? Optional.empty() : Optional.of(new PjrtApi(library, lookup));
    }

    private PjrtApi(String library, SymbolLookup lookup) {
        var getApi = FFMSupport.downcall(lookup, FunctionDescriptor.of(C_POINTER), "GetPjrtApi");
        if (getApi == null) {
            throw new TornadoRuntimeException("[ERROR] " + library + " is not a PJRT plugin: it does not export GetPjrtApi");
        }
        long address;
        try {
            address = ((MemorySegment) getApi.invokeExact()).address();
        } catch (Throwable e) {
            throw new TornadoRuntimeException("[ERROR] GetPjrtApi of " + library + " failed: " + e);
        }
        if (address == 0) {
            throw new TornadoRuntimeException("[ERROR] GetPjrtApi of " + library + " returned no API");
        }
        long size = FFMSupport.asSegment(address, FUNCTIONS).get(C_LONG, 0);
        var table = FFMSupport.asSegment(address, Math.max(size, FUNCTIONS));
        majorVersion = table.get(C_INT, 32);
        minorVersion = table.get(C_INT, 36);
        if (majorVersion != MAJOR_VERSION) {
            throw new TornadoRuntimeException("[ERROR] " + library + " implements version " + version() + " of the PJRT C API; TornadoVM needs " + MAJOR_VERSION + ".x");
        }
        for (var f : Function.values()) {
            long at = FUNCTIONS + 8L * f.index;
            if (at + 8 <= size && table.get(C_LONG, at) != 0) {
                var pointer = MemorySegment.ofAddress(table.get(C_LONG, at));
                functions[f.ordinal()] = FFMSupport.downcall(name -> Optional.of(pointer), FUNCTION, f.symbol);
            }
        }
        try (var call = call(Function.PLUGIN_INITIALIZE, 0)) {
            call.invoke();
        }
    }

    /** The version of the C API the plugin implements. */
    public String version() {
        return majorVersion + "." + minorVersion;
    }

    /** A call of {@code function}, whose struct has {@code fields} fields after the size and the extension pointer. */
    Call call(Function function, int fields) {
        return new Call(function, fields);
    }

    /** One call's argument struct, and the memory its fields point to. */
    final class Call implements AutoCloseable {
        private final Function function;
        private final Arena arena = Arena.ofConfined();
        private final MemorySegment struct;

        private Call(Function function, int fields) {
            this.function = function;
            struct = struct(fields);
        }

        /** Another struct for this call to point to, with its size set. */
        MemorySegment struct(int fields) {
            var segment = arena.allocate(16 + 8L * fields, 8);
            segment.set(C_LONG, 0, segment.byteSize());
            return segment;
        }

        Call set(int field, long value) {
            struct.set(C_LONG, 16 + 8L * field, value);
            return this;
        }

        Call set(int field, MemorySegment pointer) {
            return set(field, pointer.address());
        }

        /** Sets a pointer and, in the next field, the length of what it points to. */
        Call set(int field, byte[] bytes) {
            return set(field, bytes(bytes)).set(field + 1, bytes.length);
        }

        MemorySegment bytes(byte[] bytes) {
            var segment = arena.allocate(Math.max(1, bytes.length), 8);
            MemorySegment.copy(bytes, 0, segment, FFMSupport.C_CHAR, 0, bytes.length);
            return segment;
        }

        MemorySegment longs(long... values) {
            return FFMSupport.allocateLongArray(arena, values);
        }

        long get(int field) {
            return struct.get(C_LONG, 16 + 8L * field);
        }

        int getInt(int field) {
            return struct.get(C_INT, 16 + 8L * field);
        }

        boolean getBoolean(int field) {
            return struct.get(FFMSupport.C_CHAR, 16 + 8L * field) != 0;
        }

        /** The string a pointer field and the length in the next field give. */
        String getString(int field) {
            long length = get(field + 1);
            return length == 0 ? "" : new String(FFMSupport.asSegment(get(field), length).toArray(FFMSupport.C_CHAR), StandardCharsets.UTF_8);
        }

        /** The array of pointers a pointer field and the count in the next field give. */
        long[] getPointers(int field) {
            long count = get(field + 1);
            return count == 0 ? new long[0] : FFMSupport.asSegment(get(field), 8 * count).toArray(C_LONG);
        }

        Call invoke() {
            long error = call();
            if (error != 0) {
                throw exception(function.symbol, error);
            }
            return this;
        }

        private long call() {
            var handle = functions[function.ordinal()];
            if (handle == null) {
                throw new TornadoRuntimeException("[ERROR] The PJRT plugin (C API " + version() + ") does not implement " + function.symbol);
            }
            try {
                return ((MemorySegment) handle.invokeExact(struct)).address();
            } catch (Throwable e) {
                throw new TornadoRuntimeException("[ERROR] " + function.symbol + " failed: " + e);
            }
        }

        @Override
        public void close() {
            arena.close();
        }
    }

    /** The exception for a {@code PJRT_Error}, which it destroys. */
    private PjrtException exception(String symbol, long error) {
        int code;
        String message;
        // Unlike the others, the functions that take an error apart and destroy it return nothing.
        try (var call = call(Function.ERROR_GET_CODE, 2).set(0, error)) {
            code = call.call() == 0 ? call.getInt(1) : 2;
        }
        try (var call = call(Function.ERROR_MESSAGE, 3).set(0, error)) {
            call.call();
            message = call.getString(1);
        }
        try (var call = call(Function.ERROR_DESTROY, 1).set(0, error)) {
            call.call();
        }
        return new PjrtException(symbol, code, message);
    }
}
