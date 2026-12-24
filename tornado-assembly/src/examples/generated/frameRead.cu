// Reads the kernel-context frame: thread 0 stores frame slot 0 (the global size uploaded by the runtime)
// and the launch size gridDim.x * blockDim.x into a LongArray (data starts after its 16-byte header).
extern "C" __global__ void frameRead(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics, unsigned char *out)
{
  int i = blockIdx.x * blockDim.x + threadIdx.x;
  if (i == 0) {
    long long *data = (long long *) (out + 16);
    data[0] = _kernel_context[0];
    data[1] = (long long) gridDim.x * blockDim.x;
  }
}
