// c[i] = a[i] + b[i] over 8 ints, in the kernel ABI TornadoVM launches: the grid and the scalar parameters in binding 0,
// the array parameters from binding 2.
override tc_local_x: u32 = 1u;

@group(0) @binding(2) var<storage, read_write> a: array<i32>;
@group(0) @binding(3) var<storage, read_write> b: array<i32>;
@group(0) @binding(4) var<storage, read_write> c: array<i32>;

@compute @workgroup_size(tc_local_x)
fn add(@builtin(global_invocation_id) thread: vec3<u32>) {
  let i = thread.x;
  if (i < 8u) {
    c[i] = a[i] + b[i];
  }
}
