# Provenance of the TC compiler

TC replaced TornadoVM's Graal-based compiler in October 2026 (#1228). This page says which rules it was written under, what checks them, and what the checks found. The [original policy](https://github.com/mikepapadim/tornado-compiler-spec/blob/main/compiler-replacement/provenance.md), with the published source of each algorithm and the record of design decisions, is in the design repository.

## Rules

1. No code, comments, class structure or identifiers are copied from other compilers (Graal, OpenJDK Babylon/HAT, LLVM and others). They may inform concepts only.
2. Every non-trivial algorithm cites its published source.
3. The author of a TC component does not consult the corresponding Graal class. Graal's behaviour and generated kernels may be compared as a black box.
4. Tables of intrinsics come from the vendors' specifications.

## What checks them

| Check | When |
|---|---|
| No imports of Graal, JVMCI, GraalVM SDK or ASM classes; a licence header on every source file (`SourceRules`) | every build |
| Similarity scan against Graal and HAT, below | by hand, before a release |

The original policy also planned scans at three points during development (gates C4, C6 and C8). No reports of those were published.

## AI tools

Claude, by Anthropic, was the only AI tool used to write TC. The commit history does not show the full extent: 11 of the 330 commits that touch `tornado-compiler` name it in a trailer. New commits must name the tool they used; see [CONTRIBUTING.md](../CONTRIBUTING.md).

## Similarity scan of 31 December 2026

| | |
|---|---|
| TornadoVM | `66c67bdf90`: 196 Java files of `tornado-compiler`, tests included |
| Graal | `vm-23.1.0`, `compiler/src`: 3,473 Java files |
| HAT | OpenJDK Babylon `dc10b57875ae`, `hat/core`: 109 Java files |
| Tool | JPlag 6.3.0, Java, minimum match of 12 tokens, each file compared with each file |

Module and package declarations are left out. JPlag skipped 140 files with fewer than 12 tokens, four of them TC's.

**Token similarity.** JPlag compares the structure of code and ignores names. Of 643,200 TC-Graal pairs, 296 have an average similarity of 0.3 or more, and 32 of 0.5 or more. Of 18,240 TC-HAT pairs, 17 and 1 do. The highest is 0.64, between `JdkCallees` (test kernels that each call one JDK method) and Graal's `UnsignedMath` (one-line comparisons). The next are eight copies of the 36-line `SourceRulesTest`. We read the highest pair side by side and found only the shape in common; the others at 0.5 or more have not been read.

**Identical lines.** Of TC's 14,066 lines of 30 characters or more, without comments and imports, 75 also occur in Graal or HAT. They are 36 different lines, all common Java such as `} catch (InterruptedException e) {`.

### Files that carried an Oracle notice

Seven files outside TC carried Oracle's copyright notice until October 2026. The audit in #1266 found that their content was TornadoVM's own and that the notice came with a copied header. They were revised at the same time (`a678a06dc8`), some of them lightly. JPlag's average similarity between the version before that commit and today's:

| File | Similarity |
|---|---|
| `CUDATileCompiler` | 0.83 |
| `MMwithBytes` | 0.82 |
| `FieldLayout` | 0.63 |
| `CUDAInstalledCode` | 0.19 |
| `OCLInstalledCode` | 0.15 |

JPlag found no match for `TornadoVMConfigAccess` (0.00). `MetalInstalledCode`, which never carried the notice, shares structure with the earlier `OCLInstalledCode` (0.69) and `CUDAInstalledCode` (0.62).

**`JavaKind` was removed in [#1559](https://github.com/beehive-lab/TornadoVM/pull/1559).** It had the name and most of the methods of JVMCI's `jdk.vm.ci.meta.JavaKind` in the JDK, which is GPLv2: 11 of its 41 code lines were identical, all of them declarations and simple getters. Its similarity to the version before the revision was 0.54.

### Java code outside TC

The same scan of the 1,318 Java files outside `tornado-compiler` against Graal and JVMCI, 3,673 files. JPlag skipped 210 files that were too short to compare.

A first run, at `89ac2d1108`, put one file above the rest. `TornadoInternalError` followed JVMCI's `JVMCIError`, which is GPLv2: 16 of its 38 code lines were the same once the class name was swapped. It was rewritten in [#1563](https://github.com/beehive-lab/TornadoVM/pull/1563). In the current run no file stands out: we ranked the files by the lines they share with three or fewer Graal or JVMCI files, and the seven files at the top share only everyday Java.

### Limits

A scan can find copied code. It cannot prove that code was written independently, and it says nothing about sources it was not given.

### Repeating it

Put TC's files in `new` and the files of Graal and HAT in `old`, each under a unique name in one flat directory:

```bash
java -jar jplag-6.3.0-jar-with-dependencies.jar -l java -M RUN -t 12 --cluster-skip --csv-export -r result -new new -old old
```

Check the log for `submissions were skipped`. When a whole project is passed as one submission, JPlag 6.3.0 fails to parse Graal, skips it and still exits with 0.
