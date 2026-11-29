.. _verification:

Compiler Verification
=====================

TornadoVM runs ordinary Java on the host JVM and compiles a restricted kernel
subset from Java class files to CUDA C, OpenCL C, Metal Shading Language or HIP
C++. Consequently, it cannot truthfully claim that one tool proves all of the
`Java Language Specification <https://docs.oracle.com/javase/specs/jls/se21/html/index.html>`_
(JLS), the `Java Virtual Machine Specification <https://docs.oracle.com/javase/specs/jvms/se21/html/index.html>`_
(JVMS), TornadoVM, and every target device compiler.

What is checked today
---------------------

``javac`` checks that TornadoVM's Java sources obey the selected Java language
level. The host JVM verifies the class-file inputs that TC consumes. The TC IR
verifier, compiler lit tests, JVM-oracle self-tests and GPU test suites then
check different stages of the offload pipeline. These are important checks, but
tests provide evidence for exercised executions rather than a proof for every
input.

The ``tornado-compiler/verification`` pilot adds a complementary proof gate:
Z3 proves selected optimisation rewrites over all values in an explicit SMT
model. It currently covers TC ``Canonicalizer`` rules whose semantics are
directly expressible as fixed-width bit vectors:

* signed, fixed-width integer identities and Java shift-count masking;
* Java's ``MIN_VALUE / -1`` integer-division result;
* signed-to-unsigned comparison rewriting by flipping the sign bit.

Floating-point identity folding is deliberately not in the pilot or the
optimiser. Arithmetic can quiet a signalling NaN, which is observable through
``Float.floatToRawIntBits`` and ``Double.doubleToRawLongBits``. Treating all
NaNs as interchangeable would make a weaker, non-Java model and conceal that
difference.

Run the proof obligations locally with:

.. code-block:: bash

   scripts/verify-tc-smt.py

Each SMT query is the *negation* of an optimiser equivalence; it must return
``unsat``. A satisfiable result exposes a counterexample and fails the command.
The proof files and contributor guidance are in
``tornado-compiler/verification``. The GitHub ``No-GPU tests`` workflow runs
the command on every relevant pull request.

Backend code generation
------------------------

The no-GPU TC code-generation lit suite emits and source-checks the same Java
semantics corpus for CUDA, OpenCL, Metal and HIP. It checks that each dialect
uses the required wrapping arithmetic, masked shifts, Java division/remainder
helpers, saturating conversions, NaN-aware comparisons and Java ``min``/``max``
helpers. Where the target compiler is installed, the emitted source is compiled
too.

Source checks cannot establish device behaviour, so every GPU CI SDK leg also
runs ``tornado-selftest --require --group java,strict-fp`` on every device that
backend exposes. These JVM-oracle kernels compare the generated code with the
same Java methods over division/overflow/shift boundaries, conversion and
``min``/``max`` edge cases, raw float bits (including NaN payloads), private-array
initialization, denormals, NaNs and signed zeros. ``--require`` turns a skipped or unsupported semantic check into
a CI failure. A backend without a CI device still receives the headless
all-dialect code-generation checks; it needs a device runner before it can make
the stronger runtime-equivalence claim.

Scope and non-goals
-------------------

The pilot proves only the explicitly named rewrite in its declared model. It
does not prove the parser, IR construction, pass sequencing, target code
generation, the Java memory model, scheduling, native drivers, or GPU/device
compiler behaviour. In particular, a JLS/JVMS proof cannot establish CUDA,
OpenCL, Metal or HIP memory-safety or numerical equivalence by itself.

For this reason, every proved rewrite keeps its lit/JUnit regression test. GPU
semantics continue to be checked with the JVM-oracle self-tests and the
deterministic ``tornado-fuzz`` fuzzer; CUDA ``compute-sanitizer`` runs are
appropriate for a scheduled GPU job, not a replacement for this no-GPU proof
gate.

Roadmap
-------

#. Add proof obligations for each new algebraic rewrite before enabling it.
#. Extend the proof model to constant conversions, CFG simplification and
   loop-transformation preconditions.
#. Add a versioned ``Tornado Kernel Java`` compatibility profile: every
   accepted construct will have a JLS/JVMS reference, a valid class-file
   fixture, an expected diagnostic or output, and JVM/device oracle coverage.
#. Keep large differential fuzzing and sanitizers on nightly GPU runners, with
   minimized failures retained as ordinary regression tests.
