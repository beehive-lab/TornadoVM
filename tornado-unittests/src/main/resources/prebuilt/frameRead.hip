// Thread 0 stores what slot 0 of its frame holds (the global size the runtime wrote) and the size it was launched with.
extern "C" __global__ void frameRead(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics, long long *out)
{
  if (blockIdx.x * blockDim.x + threadIdx.x == 0) {
    out[0] = _kernel_context[0];
    out[1] = (long long) gridDim.x * blockDim.x;
  }
}
