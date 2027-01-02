// Thread 0 stores what slot 0 of its frame holds (the global size the runtime wrote) and the size it was launched with.
__kernel void frameRead(__global long *_kernel_context, __constant uchar *_constant_region, __local uchar *_local_region, __global int *_atomics, __global long *out)
{
  if (get_global_id(0) == 0) {
    out[0] = _kernel_context[0];
    out[1] = get_global_size(0);
  }
}
