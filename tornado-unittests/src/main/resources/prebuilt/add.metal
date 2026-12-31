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
 */

// c[i] = a[i] + b[i] over 8 ints, in the kernel ABI TornadoVM launches: four runtime buffers, the task's parameters,
// then the thread positions and the global sizes buffer.
#include <metal_stdlib>
using namespace metal;

kernel void add(device long *_kernel_context [[buffer(0)]], constant uchar *_constant_region [[buffer(1)]],
                threadgroup uchar *_local_region [[threadgroup(2)]], device int *_atomics [[buffer(3)]],
                device int *a [[buffer(4)]], device int *b [[buffer(5)]], device int *c [[buffer(6)]],
                uint3 _thread_position_in_grid [[thread_position_in_grid]], uint3 _thread_position_in_threadgroup [[thread_position_in_threadgroup]],
                uint3 _threadgroup_position_in_grid [[threadgroup_position_in_grid]], uint3 _local_size [[threads_per_threadgroup]],
                device uint *_global_sizes [[buffer(7)]])
{
  for (int i = _thread_position_in_grid.x; i < 8; i += _global_sizes[0]) {
    c[i] = a[i] + b[i];
  }
}
