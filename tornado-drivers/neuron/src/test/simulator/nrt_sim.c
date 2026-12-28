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
 * A stand-in for the Neuron runtime (libnrt), to test the Neuron backend on a machine without one:
 * tensors are host memory, an "executable" is the HLO module itself, and hlo_server.py runs it with XLA
 * on the CPU. It checks what the runtime would reject: tensor names, sizes, and a tensor that is both
 * input and output. See the README.md of this module.
 */
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

enum { SUCCESS = 0, FAILURE = 1, INVALID = 2, RESOURCE = 4, UNINITIALIZED = 13 };
enum { NAME_MAX_BYTES = 256, MAX_TENSORS = 64 };

typedef struct { size_t size; char *data; } tensor_t;
typedef struct { char name[NAME_MAX_BYTES]; int usage; size_t size; int dtype; uint32_t *shape; uint32_t ndim; } info_t;
typedef struct { uint64_t count; info_t info[]; } info_array_t;
typedef struct { int64_t id; info_array_t *tensors; } model_t;
typedef struct { int count; char names[MAX_TENSORS][NAME_MAX_BYTES]; tensor_t *tensors[MAX_TENSORS]; } set_t;

static FILE *to_server, *from_server;
static pthread_mutex_t server = PTHREAD_MUTEX_INITIALIZER; /* held for a request and its answer */
static int initialised;
static _Atomic long live_tensors, live_bytes, live_sets, live_models;
static long executions;

static void put(const void *data, size_t size) { fwrite(data, 1, size, to_server); }
static void put_int(int64_t value) { put(&value, 8); }
static int get(void *data, size_t size) { return fread(data, 1, size, from_server) == size; }
static int64_t get_int(void) { int64_t value; return get(&value, 8) ? value : -1; }

static void report(void) {
    if (getenv("NRT_SIM_REPORT")) {
        fprintf(stderr, "[nrt_sim] executions=%ld, still allocated: tensors=%ld (%ld bytes) sets=%ld models=%ld\n", executions, live_tensors, live_bytes, live_sets, live_models);
    }
}

int nrt_init(int framework, const char *framework_version, const char *adapter_version) {
    if (framework != 1 || *framework_version || *adapter_version) return INVALID;
    const char *command = getenv("NRT_SIM_SERVER");
    int down[2], up[2];
    if (!command || pipe(down) || pipe(up)) { fprintf(stderr, "[nrt_sim] set NRT_SIM_SERVER to the command that runs hlo_server.py\n"); return FAILURE; }
    signal(SIGPIPE, SIG_IGN);
    pid_t child = fork();
    if (child < 0) return FAILURE;
    if (child == 0) {
        dup2(down[0], 0); dup2(up[1], 1);
        close(down[0]); close(down[1]); close(up[0]); close(up[1]);
        execl("/bin/sh", "sh", "-c", command, (char *) NULL);
        _exit(127);
    }
    close(down[0]); close(up[1]);
    to_server = fdopen(down[1], "wb"); from_server = fdopen(up[0], "rb");
    atexit(report);
    initialised = 1;
    return SUCCESS;
}

int nrt_get_visible_nc_count(uint32_t *count) {
    if (!initialised) return UNINITIALIZED;
    const char *cores = getenv("NEURON_RT_NUM_CORES");
    *count = cores ? atoi(cores) : 2;
    return SUCCESS;
}

static int load(const void *neff, size_t size, model_t **model) {
    fputc('L', to_server); put_int(size); put(neff, size); fflush(to_server);
    int64_t id = get_int();
    if (id < 0) return INVALID;
    int64_t inputs = get_int(), outputs = get_int();
    if (inputs < 0 || outputs < 0) return FAILURE;
    info_array_t *tensors = calloc(1, sizeof(info_array_t) + (inputs + outputs) * sizeof(info_t));
    tensors->count = inputs + outputs;
    for (int64_t i = 0; i < inputs + outputs; i++) {
        info_t *info = &tensors->info[i];
        info->usage = i >= inputs;
        snprintf(info->name, NAME_MAX_BYTES, "%s%lld", info->usage ? "output" : "input", (long long) (info->usage ? i - inputs : i));
        info->size = get_int();
    }
    *model = malloc(sizeof(model_t));
    (*model)->id = id; (*model)->tensors = tensors;
    live_models++;
    return SUCCESS;
}

int nrt_load(const void *neff, size_t size, int32_t core, int32_t cores, model_t **model) {
    if (!initialised) return UNINITIALIZED;
    if (cores != 1 || core < 0) return INVALID;
    pthread_mutex_lock(&server);
    int status = load(neff, size, model);
    pthread_mutex_unlock(&server);
    return status;
}

int nrt_unload(model_t *model) { free(model->tensors); free(model); live_models--; return SUCCESS; }

int nrt_get_model_tensor_info(model_t *model, info_array_t **out) {
    size_t size = sizeof(info_array_t) + model->tensors->count * sizeof(info_t);
    *out = malloc(size); memcpy(*out, model->tensors, size);
    return SUCCESS;
}

int nrt_free_model_tensor_info(info_array_t *info) { free(info); return SUCCESS; }

int nrt_tensor_allocate(int placement, int core, size_t size, const char *name, tensor_t **out) {
    if (!initialised) return UNINITIALIZED;
    if (placement != 0 || core < 0 || size == 0 || !name) return INVALID;
    const char *limit = getenv("NRT_SIM_MEMORY");
    if (limit && live_bytes + (long) size > atol(limit)) return RESOURCE;
    tensor_t *tensor = malloc(sizeof(tensor_t));
    tensor->size = size; tensor->data = malloc(size);
    memset(tensor->data, 0xCD, size); /* a new tensor's contents are undefined: make a use of them visible */
    live_tensors++; live_bytes += size;
    *out = tensor;
    return SUCCESS;
}

void nrt_tensor_free(tensor_t **tensor) {
    live_tensors--; live_bytes -= (*tensor)->size;
    free((*tensor)->data); free(*tensor); *tensor = NULL;
}

int nrt_tensor_read(const tensor_t *tensor, void *buffer, size_t offset, size_t size) {
    if (offset + size > tensor->size) return INVALID;
    memcpy(buffer, tensor->data + offset, size);
    return SUCCESS;
}

int nrt_tensor_write(tensor_t *tensor, const void *buffer, size_t offset, size_t size) {
    if (offset + size > tensor->size) return INVALID;
    memcpy(tensor->data + offset, buffer, size);
    return SUCCESS;
}

int nrt_allocate_tensor_set(set_t **set) { *set = calloc(1, sizeof(set_t)); live_sets++; return SUCCESS; }

void nrt_destroy_tensor_set(set_t **set) { free(*set); *set = NULL; live_sets--; }

int nrt_add_tensor_to_tensor_set(set_t *set, const char *name, tensor_t *tensor) {
    if (set->count == MAX_TENSORS || !tensor) return INVALID;
    snprintf(set->names[set->count], NAME_MAX_BYTES, "%s", name);
    set->tensors[set->count++] = tensor;
    return SUCCESS;
}

static tensor_t *find(const set_t *set, const info_t *info) {
    for (int i = 0; i < set->count; i++) {
        if (!strcmp(set->names[i], info->name)) return set->tensors[i]->size == info->size ? set->tensors[i] : NULL;
    }
    return NULL;
}

static int execute(model_t *model, const set_t *inputs, set_t *outputs) {
    info_array_t *tensors = model->tensors;
    for (uint64_t i = 0; i < tensors->count; i++) {
        if (!find(tensors->info[i].usage ? outputs : inputs, &tensors->info[i])) return INVALID;
    }
    for (int o = 0; o < outputs->count; o++) {
        for (int i = 0; i < inputs->count; i++) if (outputs->tensors[o] == inputs->tensors[i]) return INVALID;
    }
    fputc('X', to_server); put_int(model->id);
    for (uint64_t i = 0; i < tensors->count; i++) {
        if (!tensors->info[i].usage) put(find(inputs, &tensors->info[i])->data, tensors->info[i].size);
    }
    fflush(to_server);
    if (get_int() != 0) return FAILURE;
    for (uint64_t i = 0; i < tensors->count; i++) {
        if (tensors->info[i].usage && !get(find(outputs, &tensors->info[i])->data, tensors->info[i].size)) return FAILURE;
    }
    executions++;
    return SUCCESS;
}

int nrt_execute(model_t *model, const set_t *inputs, set_t *outputs) {
    pthread_mutex_lock(&server);
    int status = execute(model, inputs, outputs);
    pthread_mutex_unlock(&server);
    return status;
}
