Thank you for contributing to TornadoVM. This template provides checkpoints before opening PR, and a template to be filled when submitting a PR on GitHub.

## IMPORTANT: Before submitting the PR

At first, **please check our code style and guidelines** for contributing to the project.

* Guidelines: [link](https://github.com/beehive-lab/TornadoVM/blob/master/CONTRIBUTING.md)

All PRs must be open to merge into the `develop` branch of TornadoVM. Please, do not push the PR into `master`.

The code must pass Checkstyle (the CI checks it on every PR):

```bash
$ make checkstyle
```

All unittests must pass. Note that some unittests may fail depending on the driver and runtime used. 
They are listed in a white-list in the `tornado-test` script. 

```bash
$ make tests          ## or `make fast-tests` for a quicker pass
```

If the changes touch the TC compiler, `tornado-api` or `tornado-runtime`, also run the tests that need no GPU:

```bash
$ make test-nogpu
```

TornadoVM supports multiple backends. When possible, please check that the new changes do not break any backend.

```bash
## Pass Unittests using the OpenCL backend
$ make BACKEND=opencl
$ make tests

## If the changes are also applicable to the CUDA backend: 
## Pass unittests using the CUDA backend
$ make BACKEND=cuda
$ make tests

## If the changes are also applicable to the HIP backend (AMD GPUs): 
$ make BACKEND=hip
$ make tests

## If the changes are also applicable to the Metal backend (Apple Silicon): 
$ make BACKEND=metal,opencl
$ make tests
```

TornadoVM builds two SDKs: `jdk21` (JDK 21, with `--enable-preview`) and `jdk22plus` (JDK 22 and newer).
A plain `make` picks one from `JAVA_HOME`. If the changes use JDK APIs or language features that differ between them, please build and test both.

If the changes touch start-up, class loading, reflection, service loading (`ServiceLoader`), resources or FFM downcalls, please check that a
Project Leyden AOT cache (JDK 25+) and a GraalVM native image still work. CI does not test these modes.
See [LEYDEN_GRAALVM_NATIVE_IMAGE.md](https://github.com/beehive-lab/TornadoVM/blob/master/LEYDEN_GRAALVM_NATIVE_IMAGE.md):

```bash
## Leyden AOT cache (JDK 25+): the first run trains and writes the cache, the second starts from it
$ tornado --aotCache app.aot --classpath app.jar com.example.Main
$ tornado --aotCache app.aot --classpath app.jar com.example.Main

## GraalVM native image (GraalVM for JDK 25+, jdk22plus SDK)
$ tornado-native-image -cp app.jar -o app com.example.Main
$ ./app
```

Once all unit-tests pass, please fill the following template for the Pull Request:

----------------------------------------------------------------------------

## Template to be used in the PR description (remove this part when submitted the PR)

#### Description

Describe the patch. What does it enhance? What does it fix?

#### Problem description

If the patch provides a fix for a bug, please describe what was the issue and how to reproduce the issue.

#### Backend/s tested

Mark the backends affected by this PR.

- [ ] OpenCL
- [ ] CUDA
- [ ] HIP
- [ ] Metal

#### OS tested

Mark the OS where this PR is tested.

- [ ] Linux
- [ ] macOS
- [ ] Windows

#### JDK/s tested

Mark the SDKs where this PR is tested.

- [ ] `jdk21` (JDK 21)
- [ ] `jdk22plus` (JDK 22+)

#### Start-up modes tested

Mark the modes where this PR is tested, if it affects them (see above).

- [ ] JVM (default)
- [ ] Leyden AOT cache (`tornado --aotCache`, JDK 25+)
- [ ] GraalVM native image (`tornado-native-image`)

#### How to test the new patch?

Provide instructions about how to test the new patch. 

#### AI-generated contributions

Declare whether AI was used to generate any part of this PR (code, tests, documentation). Mark one.

- [ ] AI was used.
- [ ] AI was not used.

----------------------------------------------------------------------------
