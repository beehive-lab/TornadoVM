// c[i] = a[i] + b[i] over 8 ints, in the kernel ABI TornadoVM launches: four runtime pointers, then the task's parameters.
extern "C" __global__ void add(long long *_kernel_context, unsigned char *_constant_region, unsigned char *_local_region, int *_atomics,
                               int *a, int *b, int *c)
{
  for (int i = blockIdx.x * blockDim.x + threadIdx.x; i < 8; i += gridDim.x * blockDim.x) {
    c[i] = a[i] + b[i];
  }
}
