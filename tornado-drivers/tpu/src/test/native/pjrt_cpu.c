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

/*
 * A PJRT plugin for machines without a TPU: it implements the part of the PJRT C API that the TPU
 * backend uses (and what JAX needs to use it too), and gives modules to XLA's CPU compiler through a
 * Python process that runs pjrt_cpu_worker.py. For tests only.
 *
 * It is stricter than a real plugin: it aborts on a handle that was destroyed or is of another kind,
 * on a struct that is too small, and on memory that does not have the size its shape says. At exit it
 * prints the handles that are still there.
 *
 * Build: cc -shared -fPIC -DPYTHON='"/path/to/python"' -DWORKER='"/path/to/pjrt_cpu_worker.py"' \
 *           -o libpjrt_cpu.so pjrt_cpu.c
 */

#include <fcntl.h>
#include <pthread.h>
#include <spawn.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

extern char **environ;

#define DEVICES 2
#define FUNCTIONS 138

#define HEADER size_t struct_size; void *extension_start

// ------------------------------------------------------------------------------------------ handles

typedef enum { ERROR = 0x5501, EVENT, CLIENT, DEVICE, MEMORY, BUFFER, LOADED, EXECUTABLE, TOPOLOGY, KINDS } Kind;

// Clients look for a table of functions at the start of some handles; null says that there is none.
typedef struct { void *functions; Kind kind; } Handle;

static int live[KINDS - ERROR];
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;

typedef struct { Handle handle; int code; char message[4096]; } Error;
typedef struct { Handle handle; } Event;
typedef struct { Handle handle; } Client;
typedef struct { Handle handle; int id; } Device;
typedef struct { Handle handle; int id; } Memory;
typedef struct { Handle handle; int type; size_t rank; int64_t dims[8]; size_t size; char *data; Device *device; } Buffer;
typedef struct { Handle handle; int64_t id; int device; size_t outputs; char name[256]; } Loaded;

static Client client = { { NULL, CLIENT } };
static Client topology = { { NULL, TOPOLOGY } };
static Device devices[DEVICES];
static Memory memories[DEVICES];

static void fail(const char *what, const char *why) {
    fprintf(stderr, "[pjrt_cpu] %s: %s\n", what, why);
    abort();
}

static void *check(const char *function, void *handle, Kind kind) {
    if (handle == NULL) fail(function, "null handle");
    if (((Handle *) handle)->kind != kind) fail(function, "handle destroyed or of another kind");
    return handle;
}

static void *create(Kind kind, size_t size) {
    Handle *handle = calloc(1, size);
    handle->kind = kind;
    __sync_fetch_and_add(&live[kind - ERROR], 1);
    return handle;
}

// The handle itself stays allocated, so that a later use is found.
static void destroy(const char *function, void *handle, Kind kind) {
    check(function, handle, kind);
    ((Handle *) handle)->kind = 0;
    __sync_fetch_and_sub(&live[kind - ERROR], 1);
}

static Error *error(int code, const char *message) {
    Error *e = create(ERROR, sizeof(Error));
    e->code = code;
    snprintf(e->message, sizeof e->message, "%s", message);
    return e;
}

static void report(void) {
    fprintf(stderr, "[pjrt_cpu] at exit: %d errors, %d events, %d buffers, %d executables\n", //
            live[0], live[EVENT - ERROR], live[BUFFER - ERROR], live[LOADED - ERROR]);
}

// The header gives sizes without the padding after the last field.
#define TOO_SMALL(size, type) (((size) + 7) / 8 * 8 < sizeof(type))

// Defines the function that takes `struct PJRT_<name>_Args` with the given fields.
#define FUNCTION(name, fields) \
    typedef struct { HEADER; fields } name##_Args; \
    static Error *name##_body(name##_Args *a); \
    static Error *name(name##_Args *a) { \
        if (TOO_SMALL(a->struct_size, name##_Args)) fail(#name, "struct_size is too small"); \
        return name##_body(a); \
    } \
    static Error *name##_body(name##_Args *a)

#define CHECK(handle, kind) check(__func__, handle, kind)

// ------------------------------------------------------------------------------------------ the worker

static int to_worker = -1;
static int from_worker = -1;

// What one call moves: macOS refuses more than 2 GB.
static size_t chunk(size_t size) {
    return size < (1u << 30) ? size : 1u << 30;
}

static void put(const void *data, size_t size) {
    for (const char *p = data; size > 0;) {
        ssize_t n = write(to_worker, p, chunk(size));
        if (n <= 0) fail("worker", "it does not take input any more");
        p += n;
        size -= n;
    }
}

static void put_long(int64_t value) { put(&value, 8); }

static void put_bytes(const void *data, size_t size) { put_long(size); put(data, size); }

static void get(void *data, size_t size) {
    for (char *p = data; size > 0;) {
        ssize_t n = read(from_worker, p, chunk(size));
        if (n <= 0) fail("worker", "it has ended");
        p += n;
        size -= n;
    }
}

static int64_t get_long(void) { int64_t value; get(&value, 8); return value; }

// Reads the status of a request: 0, or an error code and a message.
static Error *get_status(void) {
    int code = (int) get_long();
    if (code == 0) return NULL;
    size_t size = get_long();
    char *message = calloc(1, size + 1);
    get(message, size);
    Error *e = error(code, message);
    free(message);
    return e;
}

static Error *start_worker(void) {
    if (to_worker >= 0) return NULL;
    int in[2], out[2];
    if (pipe(in) || pipe(out)) return error(13, "no pipe");
    fcntl(in[1], F_SETFD, FD_CLOEXEC);
    fcntl(out[0], F_SETFD, FD_CLOEXEC);
    posix_spawn_file_actions_t actions;
    posix_spawn_file_actions_init(&actions);
    posix_spawn_file_actions_adddup2(&actions, in[0], 0);
    posix_spawn_file_actions_adddup2(&actions, out[1], 1);
    char count[16];
    snprintf(count, sizeof count, "%d", DEVICES);
    char *argv[] = { PYTHON, WORKER, count, NULL };
    pid_t pid;
    int failed = posix_spawn(&pid, PYTHON, &actions, NULL, argv, environ);
    posix_spawn_file_actions_destroy(&actions);
    close(in[0]);
    close(out[1]);
    if (failed) return error(14, "cannot start " PYTHON);
    to_worker = in[1];
    from_worker = out[0];
    return get_status();
}

// ------------------------------------------------------------------------------------------ errors, events

static void Error_Destroy(void *a) {
    struct { HEADER; Error *error; } *args = a;
    destroy(__func__, args->error, ERROR);
}

static void Error_Message(void *a) {
    struct { HEADER; Error *error; const char *message; size_t size; } *args = a;
    CHECK(args->error, ERROR);
    args->message = args->error->message;
    args->size = strlen(args->message);
}

FUNCTION(Error_GetCode, Error *error; int code;) { a->code = ((Error *) CHECK(a->error, ERROR))->code; return NULL; }
// Errors have no payload.
FUNCTION(Error_ForEachPayload, Error *error; void *visitor; void *argument;) { CHECK(a->error, ERROR); return NULL; }

FUNCTION(Plugin_Initialize, ) { return NULL; }
FUNCTION(Plugin_Attributes, const void *attributes; size_t count;) { a->attributes = NULL; a->count = 0; return NULL; }

FUNCTION(Event_Destroy, Event *event;) { destroy(__func__, a->event, EVENT); return NULL; }
FUNCTION(Event_IsReady, Event *event; bool ready;) { CHECK(a->event, EVENT); a->ready = true; return NULL; }
FUNCTION(Event_Error, Event *event;) { CHECK(a->event, EVENT); return NULL; }
FUNCTION(Event_Await, Event *event;) { CHECK(a->event, EVENT); return NULL; }
FUNCTION(Event_OnReady, Event *event; void (*callback)(Error *, void *); void *argument;) {
    CHECK(a->event, EVENT);
    a->callback(NULL, a->argument);
    return NULL;
}

static Event *event(void) { return create(EVENT, sizeof(Event)); }

// ------------------------------------------------------------------------------------------ client, devices, memories

static Device *device_list[DEVICES];
static Memory *memory_list[DEVICES];

FUNCTION(Client_Create, const void *options; size_t option_count; void *kv_get; void *kv_get_arg; void *kv_put; void *kv_put_arg; //
        Client *client; void *kv_try_get; void *kv_try_get_arg;) {
    pthread_mutex_lock(&lock);
    if (device_list[0] == NULL) {
        atexit(report);
        for (int i = 0; i < DEVICES; i++) {
            devices[i] = (Device) { { NULL, DEVICE }, i };
            memories[i] = (Memory) { { NULL, MEMORY }, i };
            device_list[i] = &devices[i];
            memory_list[i] = &memories[i];
        }
    }
    Error *e = start_worker();
    pthread_mutex_unlock(&lock);
    a->client = &client;
    return e;
}

FUNCTION(Client_Destroy, Client *client;) { CHECK(a->client, CLIENT); return NULL; }

#define STRING(name, type, kind, text) \
    FUNCTION(name, type *handle; const char *text_out; size_t size;) { \
        type *handle = CHECK(a->handle, kind); \
        (void) handle; \
        a->text_out = text; \
        a->size = strlen(a->text_out); \
        return NULL; \
    }

static const char *numbered[DEVICES] = { "CPU:0", "CPU:1" };

STRING(Client_PlatformName, Client, CLIENT, "cpu_stand_in")
STRING(Client_PlatformVersion, Client, CLIENT, "XLA CPU through jaxlib")
STRING(DeviceDescription_Kind, Device, DEVICE, "CPU stand-in")
STRING(DeviceDescription_DebugString, Device, DEVICE, numbered[handle->id])
STRING(DeviceDescription_ToString, Device, DEVICE, numbered[handle->id])
STRING(Memory_Kind, Memory, MEMORY, "device")
STRING(Memory_DebugString, Memory, MEMORY, numbered[handle->id])
STRING(Memory_ToString, Memory, MEMORY, numbered[handle->id])
STRING(TopologyDescription_PlatformName, Client, TOPOLOGY, "cpu_stand_in")
STRING(TopologyDescription_PlatformVersion, Client, TOPOLOGY, "XLA CPU through jaxlib")

FUNCTION(Client_ProcessIndex, Client *client; int index;) { CHECK(a->client, CLIENT); a->index = 0; return NULL; }
FUNCTION(Client_Devices, Client *client; Device *const *devices; size_t count;) {
    CHECK(a->client, CLIENT);
    a->devices = device_list;
    a->count = DEVICES;
    return NULL;
}
FUNCTION(Client_AddressableDevices, Client *client; Device *const *devices; size_t count;) {
    CHECK(a->client, CLIENT);
    a->devices = device_list;
    a->count = DEVICES;
    return NULL;
}
FUNCTION(Client_LookupDevice, Client *client; int id; Device *device;) {
    CHECK(a->client, CLIENT);
    if (a->id < 0 || a->id >= DEVICES) return error(3, "no such device");
    a->device = &devices[a->id];
    return NULL;
}
FUNCTION(Client_LookupAddressableDevice, Client *client; int id; Device *device;) {
    CHECK(a->client, CLIENT);
    if (a->id < 0 || a->id >= DEVICES) return error(3, "no such device");
    a->device = &devices[a->id];
    return NULL;
}
FUNCTION(Client_AddressableMemories, Client *client; Memory *const *memories; size_t count;) {
    CHECK(a->client, CLIENT);
    a->memories = memory_list;
    a->count = DEVICES;
    return NULL;
}
FUNCTION(Client_TopologyDescription, Client *client; void *topology;) { CHECK(a->client, CLIENT); a->topology = &topology; return NULL; }
FUNCTION(TopologyDescription_GetDeviceDescriptions, Client *topology; Device *const *descriptions; size_t count;) {
    CHECK(a->topology, TOPOLOGY);
    a->descriptions = device_list;
    a->count = DEVICES;
    return NULL;
}
FUNCTION(TopologyDescription_Attributes, Client *topology; const void *attributes; size_t count;) { a->attributes = NULL; a->count = 0; return NULL; }

// A device is its own description.
FUNCTION(Device_GetDescription, Device *device; Device *description;) { a->description = CHECK(a->device, DEVICE); return NULL; }
FUNCTION(Device_IsAddressable, Device *device; bool addressable;) { CHECK(a->device, DEVICE); a->addressable = true; return NULL; }
FUNCTION(Device_LocalHardwareId, Device *device; int id;) { a->id = ((Device *) CHECK(a->device, DEVICE))->id; return NULL; }
FUNCTION(Device_AddressableMemories, Device *device; Memory *const *memories; size_t count;) {
    a->memories = &memory_list[((Device *) CHECK(a->device, DEVICE))->id];
    a->count = 1;
    return NULL;
}
FUNCTION(Device_DefaultMemory, Device *device; Memory *memory;) { a->memory = &memories[((Device *) CHECK(a->device, DEVICE))->id]; return NULL; }
FUNCTION(Device_MemoryStats, Device *device; int64_t in_use; struct { int64_t value; bool is_set; } more[11];) {
    CHECK(a->device, DEVICE);
    a->in_use = 0;
    memset(a->more, 0, sizeof a->more);
    a->more[3].value = 8LL << 30; // bytes_limit
    a->more[3].is_set = true;
    return NULL;
}
static void nothing(void *argument) { (void) argument; }
FUNCTION(Device_GetAttributes, Device *device; const void *attributes; size_t count; void *holder; void (*deleter)(void *);) {
    CHECK(a->device, DEVICE);
    a->attributes = NULL;
    a->count = 0;
    a->holder = NULL;
    a->deleter = nothing;
    return NULL;
}
FUNCTION(DeviceDescription_Id, Device *device; int id;) { a->id = ((Device *) CHECK(a->device, DEVICE))->id; return NULL; }
FUNCTION(DeviceDescription_ProcessIndex, Device *device; int index;) { CHECK(a->device, DEVICE); a->index = 0; return NULL; }
FUNCTION(DeviceDescription_Attributes, Device *device; size_t count; const void *attributes;) { a->attributes = NULL; a->count = 0; return NULL; }
FUNCTION(Memory_Id, Memory *memory; int id;) { a->id = ((Memory *) CHECK(a->memory, MEMORY))->id; return NULL; }
FUNCTION(Memory_Kind_Id, Memory *memory; int id;) { CHECK(a->memory, MEMORY); a->id = 0; return NULL; }
FUNCTION(Memory_AddressableByDevices, Memory *memory; Device *const *devices; size_t count;) {
    a->devices = &device_list[((Memory *) CHECK(a->memory, MEMORY))->id];
    a->count = 1;
    return NULL;
}

// ------------------------------------------------------------------------------------------ buffers

static size_t element_size(int type) {
    // INVALID PRED S8 S16 S32 S64 U8 U16 U32 U64 F16 F32 F64 BF16
    static const size_t sizes[] = { 0, 1, 1, 2, 4, 8, 1, 2, 4, 8, 2, 4, 8, 2 };
    if (type < 1 || type > 13) fail("buffer", "unknown element type");
    return sizes[type];
}

static Buffer *new_buffer(int type, const int64_t *dims, size_t rank, Device *device) {
    Buffer *b = create(BUFFER, sizeof(Buffer));
    if (rank > 8) fail("buffer", "too many dimensions");
    b->type = type;
    b->rank = rank;
    b->size = element_size(type);
    for (size_t i = 0; i < rank; i++) b->size *= b->dims[i] = dims[i];
    b->data = malloc(b->size + 1);
    b->device = device;
    return b;
}

FUNCTION(Client_BufferFromHostBuffer, Client *client; const void *data; int type; const int64_t *dims; size_t rank; //
        const int64_t *strides; size_t stride_count; int semantics; Device *device; Memory *memory; void *layout; Event *done; Buffer *buffer;) {
    CHECK(a->client, CLIENT);
    Device *device = a->memory != NULL ? &devices[((Memory *) CHECK(a->memory, MEMORY))->id] : CHECK(a->device, DEVICE);
    Buffer *b = new_buffer(a->type, a->dims, a->rank, device);
    memcpy(b->data, a->data, b->size);
    a->buffer = b;
    a->done = event();
    return NULL;
}

FUNCTION(Buffer_Destroy, Buffer *buffer;) {
    destroy(__func__, a->buffer, BUFFER);
    free(a->buffer->data);
    a->buffer->data = NULL;
    return NULL;
}
FUNCTION(Buffer_Delete, Buffer *buffer;) { CHECK(a->buffer, BUFFER); return NULL; }
FUNCTION(Buffer_IsDeleted, Buffer *buffer; bool deleted;) { CHECK(a->buffer, BUFFER); a->deleted = false; return NULL; }
FUNCTION(Buffer_ElementType, Buffer *buffer; int type;) { a->type = ((Buffer *) CHECK(a->buffer, BUFFER))->type; return NULL; }
FUNCTION(Buffer_Dimensions, Buffer *buffer; const int64_t *dims; size_t rank;) {
    CHECK(a->buffer, BUFFER);
    a->dims = a->buffer->dims;
    a->rank = a->buffer->rank;
    return NULL;
}
FUNCTION(Buffer_UnpaddedDimensions, Buffer *buffer; const int64_t *dims; size_t rank;) {
    CHECK(a->buffer, BUFFER);
    a->dims = a->buffer->dims;
    a->rank = a->buffer->rank;
    return NULL;
}
FUNCTION(Buffer_DynamicDimensionIndices, Buffer *buffer; const size_t *indices; size_t count;) {
    CHECK(a->buffer, BUFFER);
    a->indices = NULL;
    a->count = 0;
    return NULL;
}
FUNCTION(Buffer_OnDeviceSizeInBytes, Buffer *buffer; size_t size;) { a->size = ((Buffer *) CHECK(a->buffer, BUFFER))->size; return NULL; }
FUNCTION(Buffer_Device, Buffer *buffer; Device *device;) { a->device = ((Buffer *) CHECK(a->buffer, BUFFER))->device; return NULL; }
FUNCTION(Buffer_Memory, Buffer *buffer; Memory *memory;) { a->memory = &memories[((Buffer *) CHECK(a->buffer, BUFFER))->device->id]; return NULL; }
FUNCTION(Buffer_IsOnCpu, Buffer *buffer; bool on_cpu;) { a->on_cpu = false; return NULL; }
FUNCTION(Buffer_ReadyEvent, Buffer *buffer; Event *event;) { CHECK(a->buffer, BUFFER); a->event = event(); return NULL; }

FUNCTION(Buffer_ToHostBuffer, Buffer *buffer; void *layout; void *to; size_t size; Event *event;) {
    Buffer *b = CHECK(a->buffer, BUFFER);
    if (a->to == NULL) {
        a->size = b->size;
        return NULL;
    }
    if (a->size != b->size) fail(__func__, "the host memory does not have the size of the buffer");
    memcpy(a->to, b->data, b->size);
    a->event = event();
    return NULL;
}

// ------------------------------------------------------------------------------------------ executables

typedef struct { HEADER; const char *code; size_t code_size; const char *format; size_t format_size; } Program;

FUNCTION(Client_Compile, Client *client; const Program *program; const char *options; size_t options_size; Loaded *executable;) {
    CHECK(a->client, CLIENT);
    if (TOO_SMALL(a->program->struct_size, Program)) fail(__func__, "struct_size of the program is too small");
    pthread_mutex_lock(&lock);
    put("C", 1);
    put_bytes(a->program->format, a->program->format_size);
    put_bytes(a->program->code, a->program->code_size);
    put_bytes(a->options, a->options_size);
    Error *e = get_status();
    if (e == NULL) {
        Loaded *loaded = create(LOADED, sizeof(Loaded));
        loaded->id = get_long();
        loaded->device = (int) get_long();
        loaded->outputs = get_long();
        size_t size = get_long();
        if (size >= sizeof loaded->name) fail(__func__, "the module's name is too long");
        get(loaded->name, size);
        a->executable = loaded;
    }
    pthread_mutex_unlock(&lock);
    return e;
}

FUNCTION(LoadedExecutable_Destroy, Loaded *executable;) {
    destroy(__func__, a->executable, LOADED);
    pthread_mutex_lock(&lock);
    put("D", 1);
    put_long(a->executable->id);
    pthread_mutex_unlock(&lock);
    return NULL;
}
// An executable and its loaded form are the same here.
FUNCTION(LoadedExecutable_GetExecutable, Loaded *loaded; Loaded *executable;) { a->executable = CHECK(a->loaded, LOADED); return NULL; }
FUNCTION(LoadedExecutable_AddressableDevices, Loaded *executable; Device *const *devices; size_t count;) {
    a->devices = &device_list[((Loaded *) CHECK(a->executable, LOADED))->device];
    a->count = 1;
    return NULL;
}
FUNCTION(LoadedExecutable_Delete, Loaded *executable;) { return NULL; }
FUNCTION(LoadedExecutable_IsDeleted, Loaded *executable; bool deleted;) { a->deleted = false; return NULL; }
FUNCTION(Executable_Destroy, Loaded *executable;) { return NULL; }
STRING(Executable_Name, Loaded, LOADED, handle->name)
FUNCTION(Executable_NumReplicas, Loaded *executable; size_t count;) { a->count = 1; return NULL; }
FUNCTION(Executable_NumPartitions, Loaded *executable; size_t count;) { a->count = 1; return NULL; }
FUNCTION(Executable_NumOutputs, Loaded *executable; size_t count;) { a->count = ((Loaded *) CHECK(a->executable, LOADED))->outputs; return NULL; }
// A serialised DeviceAssignmentProto for one replica, one computation and the executable's device.
FUNCTION(LoadedExecutable_GetDeviceAssignment, Loaded *executable; const char *proto; size_t size; void *holder; void (*deleter)(void *);) {
    static const char assignments[DEVICES][9] = { { 8, 1, 16, 1, 26, 3, 10, 1, 0 }, { 8, 1, 16, 1, 26, 3, 10, 1, 1 } };
    a->proto = assignments[((Loaded *) CHECK(a->executable, LOADED))->device];
    a->size = 9;
    a->holder = NULL;
    a->deleter = nothing;
    return NULL;
}

typedef struct {
    HEADER;
    void *send_callbacks;
    void *recv_callbacks;
    size_t send_count;
    size_t recv_count;
    int launch_id;
    const int64_t *non_donatable;
    size_t non_donatable_count;
    void *context;
} ExecuteOptions;

FUNCTION(LoadedExecutable_Execute, Loaded *executable; ExecuteOptions *options; Buffer *const *const *arguments; size_t device_count; //
        size_t argument_count; Buffer **const *outputs; Event **events; Device *device;) {
    Loaded *loaded = CHECK(a->executable, LOADED);
    if (TOO_SMALL(a->options->struct_size, ExecuteOptions)) fail(__func__, "struct_size of the options is too small");
    if (a->options->send_count != 0 || a->options->recv_count != 0 || a->options->context != NULL) fail(__func__, "unexpected options");
    if (a->device_count != 1) fail(__func__, "more than one device");
    for (size_t i = 0; i < a->argument_count; i++) {
        Buffer *b = CHECK(a->arguments[0][i], BUFFER);
        if (b->device->id != loaded->device) return error(3, "an argument is on another device than the executable");
    }
    pthread_mutex_lock(&lock);
    put("X", 1);
    put_long(loaded->id);
    put_long(a->argument_count);
    for (size_t i = 0; i < a->argument_count; i++) {
        Buffer *b = a->arguments[0][i];
        put_long(b->type);
        put_long(b->rank);
        put(b->dims, 8 * b->rank);
        put_bytes(b->data, b->size);
    }
    Error *e = get_status();
    if (e == NULL) {
        for (size_t i = 0; i < loaded->outputs; i++) {
            int type = (int) get_long();
            size_t rank = get_long();
            int64_t dims[8];
            get(dims, 8 * rank);
            Buffer *b = new_buffer(type, dims, rank, &devices[loaded->device]);
            get(b->data, b->size);
            a->outputs[0][i] = b;
        }
        if (a->events != NULL) a->events[0] = event();
    }
    pthread_mutex_unlock(&lock);
    return e;
}

// ------------------------------------------------------------------------------------------ the table

static Error *unimplemented(void *args) {
    (void) args;
    return error(12, "not implemented by the CPU stand-in");
}

static struct {
    HEADER;
    struct { HEADER; int major; int minor; } version;
    void *functions[FUNCTIONS];
} api;

#define SET(position, function) api.functions[position - 1] = (void *) function

// The positions are those of the header of the C API, counted from 1.
const void *GetPjrtApi(void) {
    api.struct_size = sizeof api;
    api.version.struct_size = sizeof api.version;
    api.version.major = 0;
    api.version.minor = 123;
    for (int i = 0; i < FUNCTIONS; i++) api.functions[i] = (void *) unimplemented;
    SET(1, Error_Destroy);
    SET(2, Error_Message);
    SET(3, Error_GetCode);
    SET(4, Plugin_Initialize);
    SET(5, Plugin_Attributes);
    SET(6, Event_Destroy);
    SET(7, Event_IsReady);
    SET(8, Event_Error);
    SET(9, Event_Await);
    SET(10, Event_OnReady);
    SET(11, Client_Create);
    SET(12, Client_Destroy);
    SET(13, Client_PlatformName);
    SET(14, Client_ProcessIndex);
    SET(15, Client_PlatformVersion);
    SET(16, Client_Devices);
    SET(17, Client_AddressableDevices);
    SET(18, Client_LookupDevice);
    SET(19, Client_LookupAddressableDevice);
    SET(20, Client_AddressableMemories);
    SET(21, Client_Compile);
    SET(23, Client_BufferFromHostBuffer);
    SET(24, DeviceDescription_Id);
    SET(25, DeviceDescription_ProcessIndex);
    SET(26, DeviceDescription_Attributes);
    SET(27, DeviceDescription_Kind);
    SET(28, DeviceDescription_DebugString);
    SET(29, DeviceDescription_ToString);
    SET(30, Device_GetDescription);
    SET(31, Device_IsAddressable);
    SET(32, Device_LocalHardwareId);
    SET(33, Device_AddressableMemories);
    SET(34, Device_DefaultMemory);
    SET(35, Device_MemoryStats);
    SET(36, Memory_Id);
    SET(37, Memory_Kind);
    SET(38, Memory_DebugString);
    SET(39, Memory_ToString);
    SET(40, Memory_AddressableByDevices);
    SET(41, Executable_Destroy);
    SET(42, Executable_Name);
    SET(43, Executable_NumReplicas);
    SET(44, Executable_NumPartitions);
    SET(45, Executable_NumOutputs);
    SET(51, LoadedExecutable_Destroy);
    SET(52, LoadedExecutable_GetExecutable);
    SET(53, LoadedExecutable_AddressableDevices);
    SET(54, LoadedExecutable_Delete);
    SET(55, LoadedExecutable_IsDeleted);
    SET(56, LoadedExecutable_Execute);
    SET(59, Buffer_Destroy);
    SET(60, Buffer_ElementType);
    SET(61, Buffer_Dimensions);
    SET(62, Buffer_UnpaddedDimensions);
    SET(63, Buffer_DynamicDimensionIndices);
    SET(65, Buffer_OnDeviceSizeInBytes);
    SET(66, Buffer_Device);
    SET(67, Buffer_Memory);
    SET(68, Buffer_Delete);
    SET(69, Buffer_IsDeleted);
    SET(71, Buffer_ToHostBuffer);
    SET(72, Buffer_IsOnCpu);
    SET(73, Buffer_ReadyEvent);
    SET(85, TopologyDescription_PlatformName);
    SET(86, TopologyDescription_PlatformVersion);
    SET(87, TopologyDescription_GetDeviceDescriptions);
    SET(89, TopologyDescription_Attributes);
    SET(96, Client_TopologyDescription);
    SET(98, Memory_Kind_Id);
    SET(118, LoadedExecutable_GetDeviceAssignment);
    SET(129, Device_GetAttributes);
    SET(133, Error_ForEachPayload);
    return &api;
}
