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

// CUDA Dynamic Parallelism: one parent thread (n = 1024 elements) launches a child grid that doubles every element, then
// a tail-launched grid that adds one once the parent grid (and so the child) has completed.
extern "C" __global__ void dp_child(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics, int *a)
{
  const int n = 1024;
  int i = blockIdx.x * blockDim.x + threadIdx.x;
  if (i < n) a[i] = a[i] * 2;
}

extern "C" __global__ void dp_tail(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics, int *a)
{
  const int n = 1024;
  int i = blockIdx.x * blockDim.x + threadIdx.x;
  if (i < n) a[i] = a[i] + 1;
}

extern "C" __global__ void dp(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics, int *a)
{
  const int n = 1024;
  if (blockIdx.x == 0 && threadIdx.x == 0) {
    dim3 grid((n + 127) / 128), block(128);
    dp_child<<<grid, block>>>(_kernel_context, _constant_region, _local_region, _atomics, a);
    dp_tail<<<grid, block, 0, cudaStreamTailLaunch>>>(_kernel_context, _constant_region, _local_region, _atomics, a);
  }
}
