# Project Valhalla and TornadoVM: analysis and proof of concept

December 2026, JDK 28 EA (`28-ea+21`), TornadoVM `develop` (8.2.1-dev, `edda69947`), Apple M3 Pro
(OpenCL and Metal backends).

## Summary

- **JEP 401 (value classes and objects) is a preview feature in JDK 28.** A value object has no
  identity and its fields are final, so it *is* the tuple of its field values. That is exactly what a
  GPU kernel wants from a user-defined type.
- **TornadoVM's own compiler (TC) can follow Valhalla; a Graal-based TornadoVM could not.** JVMCI
  was removed from OpenJDK in JDK 27, and Graal has no value-class support. TC reads class files
  itself, so supporting value classes is a frontend change.
- **The POC compiles kernels that use value classes.** TC now accepts `value record` and `value class`
  types inside kernels: constructors (including `this(...)` delegation), fields (including nested
  value objects), instance and static helper methods, loop-carried values and `==`. Value objects are split into scalars right after
  inlining, so OpenCL, CUDA, Metal and HIP code generation is unchanged. A value-record Mandelbrot is
  **bit-identical** to the hand-written float version and runs at the same speed on OpenCL and Metal.
  Today the same code is rejected with `TC-E1011` ("allocating an object is not supported").
- **Value objects also work as task parameters, read-only and by value, with no runtime change.**
  TC's specialisation folds their fields into the kernel as constants, which is always sound for an
  immutable object.
- **On the host, value classes remove the allocations that escape analysis cannot.** When helpers
  are not inlined, today's `Float4` path allocates 96 B per element and a value record 0 B.
  `HalfFloat`-sized value arrays are flat in JDK 28 (4 B per element instead of 20).
- **Flat `Float4[]` arrays laid out like a GPU `float4[]` need the next Valhalla step.** That step is
  null-restricted types, still a draft JEP. Through JDK internals the POC shows such an array is
  16 B per element, exactly the `float4` layout.

## 1. Where Valhalla stands

| | Status (Dec 2026) |
|---|---|
| JEP 401 value classes and objects | Preview in JDK 28 (integrated 2026-07-31; GA March 2027). `javac --release 28 --enable-preview` |
| JEP 539 strict field initialisation | Preview in JDK 28 (fields set before `super()`) |
| Null-restricted value types (`Point!`) | Draft JEP; not in JDK 28. Internal API only (`jdk.internal.value.ValueClass`) |
| JVMCI | Removed in JDK 27 (JDK-8382582). No Graal support for value objects |
| Value classes in the JDK under preview | `Integer`, `Long`, `Float`, ..., `Optional*`, most of `java.time`. `jdk.incubator.vector.Float16` is still an identity (value-based) class |

What changes in the class file is small: a value class is a preview class file (minor version
`0xFFFF`) without `ACC_IDENTITY` (the bit that used to be `ACC_SUPER`). Its fields are
`ACC_STRICT_INIT` and final, and its constructor assigns them before `super()`. There are no new
bytecodes; `if_acmpeq`/`if_acmpne` now mean substitutability: same class and the same field bits.
Strict fields alone do not mark a value class, because under preview identity records have them too.

## 2. How Valhalla helps TornadoVM

### 2.1 User-defined types in kernels (the main win, implemented here)

TC has no escape analysis. An identity object can be aliased and changed through any reference, so
a kernel may not allocate one (`TC-E1011`). Users spell complex numbers, 3D vectors, rays and
quaternions out as separate floats. A value object cannot be aliased in any observable way and
cannot change after construction, so the compiler can always replace it with its fields, with no
analysis and no conditions:

```java
public value record Complex(float re, float im) {
    Complex add(Complex o)  { return new Complex(re + o.re, im + o.im); }
    Complex square()        { return new Complex(re * re - im * im, 2f * re * im); }
    float abs2()            { return re * re + im * im; }
}

public static void mandelbrot(IntArray out, int size, int maxIter) {
    for (@Parallel int i = 0; i < size; i++) {
        for (@Parallel int j = 0; j < size; j++) {
            Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
            Complex z = new Complex(0f, 0f);
            int n = 0;
            while (n < maxIter && z.abs2() <= 4f) {
                z = z.square().add(c);
                n++;
            }
            out.set(i * size + j, n);
        }
    }
}
```

The OpenCL C that TC generates (excerpt): `z` became `z_re` and `z_im`, and both `@Parallel` loops are kept.

```c
      n = 0;
      z_re = 0.0f;
      z_im = 0.0f;
      while (n < maxIter) {
        if (fma(z_re, z_re, z_im * z_im) <= 4.0f) {
          n = n + 1;
          tmp0 = z_re;
          z_re = tmp0 * tmp0 - z_im * z_im + v21;
          z_im = fma(tmp0, z_im, z_im * tmp0) + v14;
        } else {
          break;
        }
      }
```

### 2.2 Value objects as task parameters

A value-class task parameter is passed by value. The kernel reads it field by field, and it cannot
write it, because TC refuses any field store outside the class's own constructor. The existing
object-argument path (device copy plus field loads) carries it with no runtime change:
`FieldLayout.set` skips unchanged fields, so even a `transferToHost` of the parameter is a no-op.
TC's value specialisation then folds the fields into the kernel as constants. That is always sound
for a value object, because the host cannot change it behind the kernel's back.

The catch is the API model. TornadoVM binds arguments once and expects you to *mutate* them between
runs. A value object cannot be mutated, so a new camera means a new task graph. Valhalla argues for
an API that replaces a bound argument, for example
`plan.withArgument(oldCamera, newCamera)`.

### 2.3 TornadoVM's own types (`Float4`, `HalfFloat`, ...)

The API vector types are mutable identity classes over a heap `float[]` (`@Payload`), with setters,
`getArray()`/`asBuffer()` aliasing, and in-out kernel parameters written back in place. On the GPU
they are values, and TC carries workarounds for the difference:
- `Translator.rebind`, which makes a setter's change visible through every local that holds the vector;
- `TC-E1012`, which refuses a helper that changes a vector argument;
- `tornado.vector.store_param`, which writes changed vector parameters back.

Value-class versions (fields `x, y, z, w`, `withX` instead of `setX`) would remove that gap by
construction, but they break the API: setters, in-out vector parameters, `getArray()`, and
subclassing of the non-final `HalfFloat`. Preview class files also only run on the exact JDK they
target. The recommendation is to add value-class types in a separate JDK 28 preview module, not to
change the existing ones. Section 2.1 already lets users write their own types without waiting for
that.

### 2.4 Host-side cost (measured, `bench.sh`)

`VectorFloat4.get(i)` returns a new `Float4` over a new `float[4]`, and `HalfFloatArray.get(i)`
returns a new `HalfFloat`. JDK 28 EA, 4M elements, best of 8 runs, ns per element and bytes
allocated per element:

| workload | inlined: ns | inlined: B | helpers out of line: ns | helpers out of line: B |
|---|---:|---:|---:|---:|
| `Float4`: `VectorFloat4.get` + `add` + `dot` (API today) | 1.03 | 0 | 8.70 | 96 |
| `Float4`: identity record | 1.04 | 0 | 5.90 | 48 |
| `Float4`: **value record** | 1.04 | 0 | **4.59** | **0** |
| half: `HalfFloatArray.get` (API today) | 1.00 | 0 | 3.30 | 16 |
| half: identity record | 1.00 | 0 | 3.39 | 16 |
| half: **value record** | 1.07 | 0 | **2.63** | **0** |

When C2 inlines everything, escape analysis already removes every object, including today's API
objects, so value classes add nothing. When the helpers are compiled out of line (large methods,
deep call chains, `-XX:CompileCommand=dontinline`), identity objects are allocated. Value objects
stay in registers, because the scalarized calling convention passes and returns them as their
fields. Constructors must stay inlinable: an out-of-line value constructor has to build its object
on the heap.

### 2.5 Flat arrays and data movement (measured)

1M distinct objects, heap bytes per element, and whether the JVM stored the array flat:

| array | flat | B/elem |
|---|---|---:|
| `IFloat4[]` (identity record) | no | 28 |
| `VFloat4[]` (value record, 128 bits) | no | 36 |
| `VFloat2[]` (value record, 64 bits) | no | 28 |
| `HalfFloat[]` (API class today) | no | 20 |
| `VHalf[]` (value record, 16 bits) | **yes** | **4** |
| `VFloat4` null-restricted, non-atomic, loosely consistent (JDK internals) | **yes** | **16** |

JDK 28 flattens a nullable value only when the payload plus a null marker fits in 64 bits, so
half-precision values flatten today and 64- and 128-bit vectors do not. A null-restricted,
non-atomic 128-bit value (the draft JEP; only reachable through `jdk.internal` today) is stored in
16 bytes, which is the layout of an OpenCL or CUDA `float4[]`. That is the long-term route to
handing Java arrays of value objects to a device without copying. Even then, the JVM does not
guarantee or expose the layout, so TornadoVM's off-heap `TornadoNativeArray`/`MemorySegment` types
remain the right way to move data. Value records fit as typed, allocation-free views over those
segments (section 2.4).

### 2.6 What to watch

- **Identity-sensitive runtime code.** I audited it: there is no synchronisation on, weak reference
  to, or identity hash of task arguments. Equal-state value arguments may share a device copy,
  which is fine because they are read-only.
- **Language features compiled through `invokedynamic`.** Record `equals`, `hashCode` and `toString`
  are not compiled in kernels. Value objects used as `Object` or an interface, `null` value objects,
  arrays of value objects, abstract value superclasses and value classes that contain themselves are
  refused with clear diagnostics (`TC-E1015`, `TC-E1002`). Value objects nested in value objects are
  supported.
- **Boxes.** Under preview, `Integer` and friends are value classes. TC's null-aware cuDF device
  functions already model a box as a `(valid, value)` tuple, which is the same idea.

## 3. The proof of concept

### 3.1 Compiler changes (`tornado-compiler`)

| File | Change |
|---|---|
| `tc-frontend/.../classfile/ClassFile.java` | Keeps the minor version, class access flags and field list; `isValueClass()` |
| `tc-frontend/.../ValueClasses.java` (new) | Value-class lookup: field types (primitives, `HalfFloat`, vector types, enums, nested value classes); refuses abstract value classes, value superclasses and value classes that contain themselves |
| `tc-frontend/.../Translator.java` | `new` of a value class; a value constructor is translated as a function of its arguments that returns the object (`this` starts with zero fields, each `putfield` replaces it, `this(...)` delegates); `getfield`; instance and static calls with value receivers and arguments; `==`/`!=` compare the fields' bits; value-class kernel parameters read field by field; guards for `Object`-typed use and for changing a vector a value object holds |
| `tc-frontend/.../ValueObjects.java` (new) | Scalar replacement after inlining: each value becomes a tree of its fields, and each value block argument becomes one argument per scalar leaf (loop-carried and nested values; `@Parallel` induction-variable index remapped) |
| `tc-ir/.../Type.java`, `IrParser`, `IntrinsicRegistry`, `Verifier`, `ErrorCodes` | `value<pkg.C{re: f32, im: f32}>` type, `tornado.value.make/get/with`, illegal after ABI lowering, `TC-E1015` |
| `tc-runtime/.../TcCompiler.java` | `value-objects` step right after `inline` (and for the Java-level analyses) |

Nothing changed in code generation, ABI lowering, the drivers or the TornadoVM runtime. The modules
still compile at `--release 22`; the feature switches on only for preview class files.

### 3.2 Results on Apple M3 Pro (`run.sh`)

Best of 5 to 10 runs, including the output transfer. Java is the same method run sequentially on
the JVM.

| demo | OpenCL | Metal | check |
|---|---:|---:|---|
| Mandelbrot 2048², 256 iterations, `value record Complex` | 1.6-2.8 ms | 1.7-2.3 ms | bit-identical to the hand-written float kernel; within 2 iterations of Java on 99.9% of pixels (FMA contraction) |
| Mandelbrot, hand-written floats (today's style) | 1.6 ms | 1.8 ms | |
| N-body accelerations, 16384 bodies, `value class Vec3` | 3.3 ms | 2.2 ms | max relative error 1e-4 against Java |
| `value record Camera(Vec2 center, ...)` as task parameter (nested value record) | | | max abs error 4e-6 against Java |

Sequential Java takes 460 ms (Mandelbrot) and 650-690 ms (N-body).

### 3.3 Tests

- `tc-runtime` `ValhallaKernelsTest` (17 tests, run only on JDK 28 or later; skipped on JDK 25).
  It compiles value-class kernels from source in-process and runs them through TC for OpenCL, CUDA
  and Metal, checking that no object survives. Cases: loop-carried values, helper methods, `this(...)`,
  a constructor argument and a field assignment across branches, chained assignment, sub-int fields,
  `==` by bits, values merged at branches, `HalfFloat` and `Float4` fields, nested value records
  (`Ray(Vec3 origin, Vec3 dir)`, carried around a loop and compared with `==`). Refusals: identity
  record (`TC-E1011`), vector changed while a value holds it, value used as `Object`, value
  superclass, value class containing itself, record `equals` (`TC-E1015`).
- `tc-frontend` `ValueObjectsTest` (7 tests, IR text, any JDK): the split, back edges, `parallel<iv>`
  remapping, nested values, constructor chains, `select`, and refusals.
- All TC module tests pass (lit, codegen, runtime), and checkstyle is clean. For the full
  `tornado-test` suite, see section 5. CUDA and HIP output is checked as text only: there was no
  NVIDIA or AMD GPU to run it on.

## 4. Running it

```bash
sdk use java 28.ea.21-open            # a JDK 28 build with JEP 401
make jdk22plus BACKEND=opencl,metal   # from the repository root
source setvars.sh
valhalla-poc/run.sh                   # Mandelbrot, N-body, task parameter on device 0:0 (OpenCL)
valhalla-poc/run.sh ValhallaNBody 1:0 # one demo on Metal
PRINT_KERNEL=1 valhalla-poc/run.sh ValhallaMandelbrot
valhalla-poc/bench.sh                 # host benchmark and flat-array probe (no device)
```

## 5. Regression

`tornado-test --ea --quickPass`, OpenCL, JDK 28 EA, Apple M3 Pro, same SDK configuration
(`opencl,metal`):

| | ran | failed | unsupported |
|---|---:|---:|---:|
| `develop` (`edda69947`) | 2365 | 4 | 1311 |
| this POC | 2365 | 4 | 1311 |

The same four tests fail in both runs: `TestAtomics#testAtomic18_parallel_api_LongArray`,
`ComputeTests#testMandelbrot`, `ComputeTests#testJuliaSets` and
`TestConcurrentBackends#testTwoBackendsConcurrent`.

## 6. Next steps

1. Upstream the TC part behind the preview class-file check. It is inert for ordinary class files.
   Add a JDK 28 CI job.
2. Allow abstract value superclasses (dispatch over the known concrete classes) and `static final`
   value constants (read from the loaded class on the host). Nested value fields are done.
3. Add an API to replace a bound task argument, so immutable parameters can change between runs.
4. Prototype value-class vector types (`Float4V`, `HalfV`) in a separate preview module, mapped by
   TC to the existing vector intrinsics. Measure host-side code that uses them.
5. Prototype typed value-record views over `TornadoNativeArray` (`StructArray<Particle>`). Revisit
   flat `Float4![]` transfers when null-restricted types reach preview.
