#pragma OPENCL EXTENSION cl_khr_fp64 : enable
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#pragma OPENCL EXTENSION cl_khr_int64_base_atomics : enable

static inline float java_fmaxf(float a, float b) {
  if ((as_uint(a) & 0x7fffffffu) > 0x7f800000u || (as_uint(b) & 0x7fffffffu) > 0x7f800000u) return as_float(0x7fc00000);
  if (a == 0.0f && b == 0.0f) return as_float(as_int(a) & as_int(b));
  return a > b ? a : b;
}

__kernel void TestVirtualDeviceKernel_maxReduction(__global long *_kernel_context, __constant uchar *_constant_region, __local uchar *_local_region, __global int *_atomics, __global unsigned char *input, __global unsigned char *result)
{
  __global float *input_data = (__global float *) input;
  __global float *result_data = (__global float *) result;
  __local float reduce_scratch[1024] __attribute__((aligned(16)));
  long v3, v6, v12;
  int i, lid_x, active, half_;
  float acc, partial;
  v3 = (long) ((int) get_global_size(0));  // TestVirtualDeviceKernel.java:61
  i = (int) get_global_id(0);
  acc = as_float(0xff800000);
  while (i < 8192) {
    v6 = (long) i;  // TestVirtualDeviceKernel.java:61
    v12 = v6 + v3;  // TestVirtualDeviceKernel.java:61
    i = (int) (v12 > 2147483647L ? 2147483647L : v12);
    acc = java_fmaxf(acc, input_data[v6]);
  }
  lid_x = (int) get_local_id(0);  // TestVirtualDeviceKernel.java:61
  reduce_scratch[lid_x] = acc;  // TestVirtualDeviceKernel.java:61
  barrier(CLK_LOCAL_MEM_FENCE);  // TestVirtualDeviceKernel.java:61
  active = (int) get_local_size(0);
  while (active > 1) {
    half_ = (int) ((uint) active + (uint) 1) >> 1;  // TestVirtualDeviceKernel.java:61
    if (lid_x < (int) ((uint) active - (uint) half_)) {
      reduce_scratch[lid_x] = java_fmaxf(reduce_scratch[lid_x], reduce_scratch[(int) ((uint) lid_x + (uint) half_)]);  // TestVirtualDeviceKernel.java:61
    }
    barrier(CLK_LOCAL_MEM_FENCE);  // TestVirtualDeviceKernel.java:61
    active = half_;
  }
  partial = reduce_scratch[0];  // TestVirtualDeviceKernel.java:61
  if (lid_x == 0) {
    result_data[(int) ((uint) ((int) get_group_id(0)) + (uint) 1)] = partial;  // TestVirtualDeviceKernel.java:61
  }
}

#pragma OPENCL EXTENSION cl_khr_fp64 : enable
#pragma OPENCL EXTENSION cl_khr_fp16 : enable
#pragma OPENCL EXTENSION cl_khr_int64_base_atomics : enable

static inline float java_fmaxf(float a, float b) {
  if ((as_uint(a) & 0x7fffffffu) > 0x7f800000u || (as_uint(b) & 0x7fffffffu) > 0x7f800000u) return as_float(0x7fc00000);
  if (a == 0.0f && b == 0.0f) return as_float(as_int(a) & as_int(b));
  return a > b ? a : b;
}

__kernel void ReduceFactory_rMax(__global long *_kernel_context, __constant uchar *_constant_region, __local uchar *_local_region, __global int *_atomics, __global unsigned char *array, int size)
{
  float acc, acc_1, acc_2, acc_3, acc_4, acc_5, acc_6, acc_7, acc_8;
  acc = *((__global float *) array);  // ReduceFactory.java:179
  acc_1 = java_fmaxf(acc, *((__global float *) (array + 4L)));  // ReduceFactory.java:181
  acc_2 = java_fmaxf(acc_1, *((__global float *) (array + 8L)));  // ReduceFactory.java:181
  acc_3 = java_fmaxf(acc_2, *((__global float *) (array + 12L)));  // ReduceFactory.java:181
  acc_4 = java_fmaxf(acc_3, *((__global float *) (array + 16L)));  // ReduceFactory.java:181
  acc_5 = java_fmaxf(acc_4, *((__global float *) (array + 20L)));  // ReduceFactory.java:181
  acc_6 = java_fmaxf(acc_5, *((__global float *) (array + 24L)));  // ReduceFactory.java:181
  acc_7 = java_fmaxf(acc_6, *((__global float *) (array + 28L)));  // ReduceFactory.java:181
  acc_8 = java_fmaxf(acc_7, *((__global float *) (array + 32L)));  // ReduceFactory.java:181
  *((__global float *) array) = acc_8;  // ReduceFactory.java:183
}

