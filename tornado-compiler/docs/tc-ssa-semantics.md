# TC-SSA semantics

This page says what each TC-SSA instruction computes. The verifier (`Verifier.java`) checks that IR is
well formed: types, dominance, terminators. This page defines what well-formed IR *means*, so that two
versions of a function, before and after a pass, can be compared. The reference implementation is the
interpreter in `tc-ir/src/main/java/uk/ac/manchester/tornado/tc/ir/interp/`. Run it with
`tc-ir --run --arg=... file.tcir`; its lit tests are in `tc-ir/src/test/lit/Interp/`.

The rules are Java's (JLS §4.2, §5.1, §15). Where Java throws and a kernel cannot, the result is
**undefined**. The interpreter stops there with a *trap*: no pass may rely on a particular value, and
the per-pass check ignores inputs that trap before the pass.

## Values

| Type | Value | Interpreter representation |
|---|---|---|
| `i1`, `i8`, `i16`, `i32`, `i64` | two's-complement integer of that width (`i1` is 0 or 1) | `long`, sign-extended from the width |
| `f16`, `bf16`, `f32`, `f64` | IEEE 754 binary16, bfloat16, binary32, binary64 | `long` holding the raw bits |
| `vec<N x T>` | N lanes of T | `long[]` |
| `ptr<space>` | an address in an address space | block + byte offset |
| `array<T>` | a Java array: elements and a length (before ABI lowering only) | block + byte offset 0 |

There is no poison and no undef value. Every instruction that does not trap produces one defined value.

## Integers

- `add`, `sub`, `mul`, `neg`, `not`, `and`, `or`, `xor` wrap at the result's width.
- `div` and `rem` truncate toward zero, with `MIN / -1 == MIN` and `MIN % -1 == 0`. **A zero divisor is undefined** (trap).
- `shl`, `shr` (arithmetic) and `ushr` (logical) mask the count to 31, or to 63 for `i64`.
- `i8` and `i16` operations compute as Java `int` operations on the sign-extended operands, then wrap to the width. This is the same as the constant folder (`Canonicalizer.fold`).
- `icmp` predicates `slt` and the other `s*` predicates compare as signed numbers. The `u*` predicates compare the zero-extended bits.
- `sext` and `trunc` wrap the value to the target width. `sext` of an `i1` gives 0 or 1, not 0 or −1, because TC's `boolean` is Java's. `zext` takes the source's bits as unsigned.
- **`nsw`** (the attribute `NoWrapInference` puts on arithmetic whose operand ranges exclude overflow) is a promise that the signed result does not overflow. Emitters may use it, for example as C's signed-overflow assumption. If the promise is broken, the result is undefined, and the interpreter traps.

## Floating point

- `fadd`, `fsub`, `fmul`, `fdiv` and `frem` are IEEE 754 operations in the operand's precision, rounded to nearest even. `frem` is Java's `%` (a truncated remainder, not IEEE `remainder`).
- **f16 and bf16 arithmetic** widens both operands to `f32`, computes, and rounds back. Java has no half type, so this is the meaning `HalfFloat` gives. `NativeHalfArithmetic` relies on it giving the same bits as native half arithmetic for `+`, `-` and `*`.
- `fneg` flips the sign bit only. `math.abs` clears it only. Both keep a NaN's payload.
- `fcmp` predicates `o*` are false when either operand is NaN, and `u*` predicates are true. `ord` and `uno` test for NaN.
- `contract` on an instruction allows the emitter to fuse a multiply and an add (FMA). The interpreter computes them separately. A pass that adds or drops `contract` changes rounding only where the device fuses.
- `f2i.sat` is Java's `(int)` and `(long)`: it saturates at the range ends and maps NaN to 0. Narrower results are not defined.
- `i2f` rounds a signed integer to nearest. `fext` and `ftrunc` are Java's widening and narrowing casts, and to f16 or bf16 they round to nearest even.
- **NaN payloads.** A NaN that an instruction only moves keeps its bits. The moves are `const`, `bitcast`, `select`, block arguments, `load`, `store`, `array.load` and `array.store`, plus `fneg` and `abs`, which change only the sign. The payload of a NaN produced by arithmetic is not specified. Two runs that compare results treat any two NaNs as equal, and every other value bit for bit, so `-0.0` and `0.0` differ.
- An `f32` constant is the `f32` nearest to its literal. In IR text a NaN constant is written `nan`, which has no payload, so a constant that needs specific NaN bits must be written as a `bitcast` of an integer constant (TC-9).
- `bitcast` reinterprets the bytes. It works between scalars and vectors of the same size, with lanes in little-endian order.

## Memory

- Address spaces: `global` (task arguments), `shared` (one per work-group), `constant` (read only), `private` (one per thread). Kernel parameters may refer to the same memory, as Java arrays may; only the parameters a function's `noalias` attribute names are assumed not to overlap, and the runtime sets it only after checking at launch that their memory is disjoint. The interpreter gives every argument its own allocation, so it does not model aliasing parameters (a known gap). Allocations alias nothing.
- `alloca.private T[n]` makes a new array each time it executes, **zero-filled** (Java's `new T[n]`). A pass that hoists it out of a loop must keep that behaviour (TC-1). `alloca.shared` starts undefined on a device (KernelContext local arrays); the interpreter fills it with zeros.
- `array.load`, `array.store`: an index outside `[0, length)` is **undefined** (trap). Java would throw.
- `ptr.offset` adds bytes, and `ptr.index T` adds `index * sizeof(T)`. Neither checks anything. A `load` or `store` outside its allocation is **undefined** (trap), and so is a `store` to `constant` memory.
- `array.length` is the element count, wrapped to the result type.
- `tc.table` is a read-only constant array. Its elements are given as raw bits.

## Control flow

- Block arguments are bound together, as a parallel copy, when a branch is taken. `switch` takes the successor whose key equals the operand, or else the last one, which is the default. `unreachable` is undefined if it is executed.
- A `call` runs the callee in the same module. Recursion is rejected earlier, by TC-E1009.

## Threads

- `tornado.thread_id.global`/`.local`, `group_id`, `group_size.local`, `global_size` and `group_count` give the thread's position in the launch, per dimension (`dim` 0 to 2).
- `tornado.barrier.*` waits until every thread of the work-group has arrived. If only some threads reach it, the behaviour is undefined, typically a hang; the divergence check reports it as TC-W4020. Warp operations (`tornado.simd.*`) and tensor-core and fragment operations need every lane of their warp. `Interpreter.runGroup` runs the threads of one work-group: one at a time, each until it reaches a barrier or returns, in the order of their local index. This is one of the orders a device may choose, and it is the same in every run. A barrier that only some threads reach ends the run as trapped.

## What the interpreter does not model yet

These end a run as *unsupported* and are skipped by comparisons:

- object fields
- `AtomicInteger` counters (`tornado.atomic_int.*`)
- barriers in work-groups of more than one thread when a thread runs alone (`Interpreter.run`)
- warp, tensor-core, fragment, tile and dp4a operations
- device launches
- calls outside the module

Math intrinsics (`math.*`) are computed with `StrictMath` in double and rounded to the result type. This is a fixed reference for comparing a function with itself, not the device's library.
