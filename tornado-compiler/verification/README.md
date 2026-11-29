# TC verification pilot

This directory contains proof obligations for semantics-preserving TC compiler
rewrites. Each SMT-LIB query asserts the *negation* of one rewrite. Z3 returning
`unsat` means it could find no counterexample in the model.

Run every obligation from the repository root:

```bash
scripts/verify-tc-smt.py
```

The first obligations cover the exact integer identities and sign-flipped
comparisons in `tc-opt`'s `Canonicalizer`. Floating-point identity rewrites are
intentionally out of scope: a signalling NaN can be quietened by arithmetic and
that difference is observable through `floatToRawIntBits`.

This is not a proof of the Java Language Specification, the Java Virtual
Machine Specification, the full compiler pipeline, or a device compiler. The
scope and the roadmap for extending the pilot are documented in
[`docs/source/verification.rst`](../../docs/source/verification.rst).

When adding an obligation:

1. Link its comment to the implementation rule it proves.
2. Negate the equivalence, so a passing query is `unsat`.
3. Add both widths when the Java rule exists for `int` and `long`.
4. Keep a conventional lit/JUnit regression test as well; SMT proof does not
   exercise parser, IR construction, or code generation.
