// c[i] = a[i] + b[i] over 8 ints, in the kernel ABI TornadoVM launches: four runtime pointers, then the task's parameters.
__kernel void add(__global long *_kernel_context, __constant uchar *_constant_region, __local uchar *_local_region, __global int *_atomics,
                  __global int *a, __global int *b, __global int *c)
{
  for (int i = get_global_id(0); i < 8; i += get_global_size(0)) {
    c[i] = a[i] + b[i];
  }
}
