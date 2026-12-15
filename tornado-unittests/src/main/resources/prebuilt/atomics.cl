// Each thread takes the next value of the task's atomic counter (_atomics[0], initialised by the host) and stores it in a[i].
__kernel void add(__global long *_kernel_context, __constant uchar *_constant_region, __local uchar *_local_region, __global int *_atomics,
                  __global int *a, __global int *b)
{
  int i = get_global_id(0);
  a[i] = atomic_add(&_atomics[0], 1);
}
