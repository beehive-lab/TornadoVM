.. _changelog:

TornadoVM Changelog
===================

This file summarizes the new features and major changes for each *TornadoVM* version.

CHANGELOG

Unreleased
----------

Breaking Changes
~~~~~~~~~~~~~~~~

- `#1545 <https://github.com/beehive-lab/TornadoVM/pull/1545>`_: ``tornado`` passes everything after the main class, ``-m MODULE`` or ``-jar FILE`` to the application, as ``java`` does.
  Options of ``tornado`` such as ``--debug``, ``--printKernel`` or ``--help`` have to come before the application: after it, they no longer configure the launcher and reach the application as arguments, without a message.
  Only ``--jvm`` and ``--params`` right after the application are still options of ``tornado``. ``tornado Main x --params p`` used to pass only ``p``, and now passes ``x --params p``.

TornadoVM 8.3.1
---------------
20/12/26

Improvements
~~~~~~~~~~~~

- `#1446 <https://github.com/beehive-lab/TornadoVM/pull/1446>`_: [cuTile] MathDx Tile: cuSolverDx, cuBLASDx and cuFFTDx inside TileContext kernels, plus launch hints (CUDA 13.5)

Bug Fixes
~~~~~~~~~~~~

- `#1448 <https://github.com/beehive-lab/TornadoVM/pull/1448>`_: Skip build output in the repository-scanning tests (CI NoSuchFileException race)

Other Changes
~~~~~~~~~~~~

- `#1476 <https://github.com/beehive-lab/TornadoVM/pull/1476>`_: Fix the Windows release build failing in JvmEquivalenceTest
- `#1474 <https://github.com/beehive-lab/TornadoVM/pull/1474>`_: [HIP] Turn off loop strength reduction when compiling kernels
- `#1471 <https://github.com/beehive-lab/TornadoVM/pull/1471>`_: [ci] Remove the TornadoVM-Ray-Tracer regression step from the GPU CI
- `#1469 <https://github.com/beehive-lab/TornadoVM/pull/1469>`_: tornado-selftest: compile the IR checks with their array lengths
- `#1472 <https://github.com/beehive-lab/TornadoVM/pull/1472>`_: unittests: order the global-memory reductions with a global-memory barrier
- `#1468 <https://github.com/beehive-lab/TornadoVM/pull/1468>`_: TC: test NaN before OpenCL's float-to-int conversion too
- `#1464 <https://github.com/beehive-lab/TornadoVM/pull/1464>`_: TC: audit cleanups (stale Javadoc, unused error code, contract attribute, dynamic-shapes tests)
- `#1466 <https://github.com/beehive-lab/TornadoVM/pull/1466>`_: TC: Java's array bounds checks in kernels (-Dtornado.tc.bounds.check=true)
- `#1467 <https://github.com/beehive-lab/TornadoVM/pull/1467>`_: OpenCL: classify a device that reports several types by its most specific bit
- `#1454 <https://github.com/beehive-lab/TornadoVM/pull/1454>`_: TC: check that each pass keeps what the function computes (TC-E9004)
- `#1459 <https://github.com/beehive-lab/TornadoVM/pull/1459>`_: TC: compare test kernels with the JVM through the IR interpreter
- `#1453 <https://github.com/beehive-lab/TornadoVM/pull/1453>`_: TC: TC-SSA semantics and a reference IR interpreter
- `#1461 <https://github.com/beehive-lab/TornadoVM/pull/1461>`_: TC: Metal compare-and-swap retries a spurious weak failure
- `#1450 <https://github.com/beehive-lab/TornadoVM/pull/1450>`_: [metal] Emit precise::tanh for f32 tanh so it saturates under fast math
- `#1465 <https://github.com/beehive-lab/TornadoVM/pull/1465>`_: Restore matrix fragment caps on CUDA and HIP and the deferred CUDA graph wait
- `#1463 <https://github.com/beehive-lab/TornadoVM/pull/1463>`_: TC: a kernel that calls StrictMath compiles with strict floating point
- `#1457 <https://github.com/beehive-lab/TornadoVM/pull/1457>`_: TC: keep NaN constant payloads in IR text
- `#1456 <https://github.com/beehive-lab/TornadoVM/pull/1456>`_: TC: wrap i8 and i16 induction variables when counting full-unroll trips
- `#1462 <https://github.com/beehive-lab/TornadoVM/pull/1462>`_: TC: spell OpenCL NaN tests on the bits
- `#1458 <https://github.com/beehive-lab/TornadoVM/pull/1458>`_: Quantization DP4A kernels: reach every barrier from every thread
- `#1452 <https://github.com/beehive-lab/TornadoVM/pull/1452>`_: TC: report barriers and warp operations only some threads reach (TC-W4020)
- `#1455 <https://github.com/beehive-lab/TornadoVM/pull/1455>`_: tornado-test: --device selects the unit tests' device
- `#1449 <https://github.com/beehive-lab/TornadoVM/pull/1449>`_: Validate host buffers for cuVS all-neighbors
- `#1314 <https://github.com/beehive-lab/TornadoVM/pull/1314>`_: [runtime] One typed options API for every tornado.* flag; remove dead and unused flags
- `#1438 <https://github.com/beehive-lab/TornadoVM/pull/1438>`_: [tc] Index arrays as a[i] and declare typed kernel parameters
- `#1441 <https://github.com/beehive-lab/TornadoVM/pull/1441>`_: [build] Take mslcheck out of the Maven build
- `#1443 <https://github.com/beehive-lab/TornadoVM/pull/1443>`_: [fix] Keep the caller's directory off the generated argfile's module path
- `#1442 <https://github.com/beehive-lab/TornadoVM/pull/1442>`_: [api] Wrap read-only segments, and refuse to copy into them from the device
- `#1440 <https://github.com/beehive-lab/TornadoVM/pull/1440>`_: [cleanup] Remove the deprecated code feature extraction
- `#1318 <https://github.com/beehive-lab/TornadoVM/pull/1318>`_: Keep the test and example modules off the SDK runtime module path
- `#1439 <https://github.com/beehive-lab/TornadoVM/pull/1439>`_: Remove the virtual device as obsolete due to TC's headless compilation
- `#1372 <https://github.com/beehive-lab/TornadoVM/pull/1372>`_: [runtime] --printBytecodes: a table of the bytecodes, the old lines kept as a style
- `#1427 <https://github.com/beehive-lab/TornadoVM/pull/1427>`_: Remove the native-array header
- `#1417 <https://github.com/beehive-lab/TornadoVM/pull/1417>`_: [TC] Tiles: gather/scatter, tile-scalar operators, run-time fill values, permute
- `#1418 <https://github.com/beehive-lab/TornadoVM/pull/1418>`_: [TC][OpenCL] Align only the local arrays a 16-byte load reads (NVIDIA OpenCL rejects aligned local short arrays)
- `#1421 <https://github.com/beehive-lab/TornadoVM/pull/1421>`_: Order and transfer objects written on one device and read on another in a multi-device plan
- `#1435 <https://github.com/beehive-lab/TornadoVM/pull/1435>`_: Update the PR template: HIP, JDK SDKs, checkstyle and Leyden/native-image checks
- `#1422 <https://github.com/beehive-lab/TornadoVM/pull/1422>`_: [TC] Portable matrix fragments: keep A in FP16 until the multiply (168 -> 40 registers on NVIDIA OpenCL)
- `#1391 <https://github.com/beehive-lab/TornadoVM/pull/1391>`_: Keep a plan runnable after an out-of-memory allocation (fixes #1389; root cause of #1373's crash)
- `#1434 <https://github.com/beehive-lab/TornadoVM/pull/1434>`_: [cudf] readParquetColumns takes its row-group range from a holder
- `#1429 <https://github.com/beehive-lab/TornadoVM/pull/1429>`_: Fix Metal crash when one execution plan closes while another launches
- `#1433 <https://github.com/beehive-lab/TornadoVM/pull/1433>`_: [hip] Wait for graphs that copy from the host under async graph launch
- `#1432 <https://github.com/beehive-lab/TornadoVM/pull/1432>`_: Fix JVM crash when re-executing a plan after device out-of-memory
- `#1431 <https://github.com/beehive-lab/TornadoVM/pull/1431>`_: [portable] Use FFMSupport.sharedArena() in the Parquet reader, and reject direct Arena.ofShared() in checkstyle
- `#1420 <https://github.com/beehive-lab/TornadoVM/pull/1420>`_: [Metal] Map memory that several task graphs consume with one buffer
- `#1414 <https://github.com/beehive-lab/TornadoVM/pull/1414>`_: Update the README's LangChain4j and Quarkus docs links to the jitllm pages


TornadoVM 8.3.1
---------------
20/12/26

Improvements
~~~~~~~~~~~~

- `#1446 <https://github.com/beehive-lab/TornadoVM/pull/1446>`_: [cuTile] MathDx Tile: cuSolverDx, cuBLASDx and cuFFTDx inside TileContext kernels, plus launch hints (CUDA 13.5)

Bug Fixes
~~~~~~~~~~~~

- `#1448 <https://github.com/beehive-lab/TornadoVM/pull/1448>`_: Skip build output in the repository-scanning tests (CI NoSuchFileException race)

Other Changes
~~~~~~~~~~~~

- `#1474 <https://github.com/beehive-lab/TornadoVM/pull/1474>`_: [HIP] Turn off loop strength reduction when compiling kernels
- `#1471 <https://github.com/beehive-lab/TornadoVM/pull/1471>`_: [ci] Remove the TornadoVM-Ray-Tracer regression step from the GPU CI
- `#1469 <https://github.com/beehive-lab/TornadoVM/pull/1469>`_: tornado-selftest: compile the IR checks with their array lengths
- `#1472 <https://github.com/beehive-lab/TornadoVM/pull/1472>`_: unittests: order the global-memory reductions with a global-memory barrier
- `#1468 <https://github.com/beehive-lab/TornadoVM/pull/1468>`_: TC: test NaN before OpenCL's float-to-int conversion too
- `#1464 <https://github.com/beehive-lab/TornadoVM/pull/1464>`_: TC: audit cleanups (stale Javadoc, unused error code, contract attribute, dynamic-shapes tests)
- `#1466 <https://github.com/beehive-lab/TornadoVM/pull/1466>`_: TC: Java's array bounds checks in kernels (-Dtornado.tc.bounds.check=true)
- `#1467 <https://github.com/beehive-lab/TornadoVM/pull/1467>`_: OpenCL: classify a device that reports several types by its most specific bit
- `#1454 <https://github.com/beehive-lab/TornadoVM/pull/1454>`_: TC: check that each pass keeps what the function computes (TC-E9004)
- `#1459 <https://github.com/beehive-lab/TornadoVM/pull/1459>`_: TC: compare test kernels with the JVM through the IR interpreter
- `#1453 <https://github.com/beehive-lab/TornadoVM/pull/1453>`_: TC: TC-SSA semantics and a reference IR interpreter
- `#1461 <https://github.com/beehive-lab/TornadoVM/pull/1461>`_: TC: Metal compare-and-swap retries a spurious weak failure
- `#1450 <https://github.com/beehive-lab/TornadoVM/pull/1450>`_: [metal] Emit precise::tanh for f32 tanh so it saturates under fast math
- `#1465 <https://github.com/beehive-lab/TornadoVM/pull/1465>`_: Restore matrix fragment caps on CUDA and HIP and the deferred CUDA graph wait
- `#1463 <https://github.com/beehive-lab/TornadoVM/pull/1463>`_: TC: a kernel that calls StrictMath compiles with strict floating point
- `#1457 <https://github.com/beehive-lab/TornadoVM/pull/1457>`_: TC: keep NaN constant payloads in IR text
- `#1456 <https://github.com/beehive-lab/TornadoVM/pull/1456>`_: TC: wrap i8 and i16 induction variables when counting full-unroll trips
- `#1462 <https://github.com/beehive-lab/TornadoVM/pull/1462>`_: TC: spell OpenCL NaN tests on the bits
- `#1458 <https://github.com/beehive-lab/TornadoVM/pull/1458>`_: Quantization DP4A kernels: reach every barrier from every thread
- `#1452 <https://github.com/beehive-lab/TornadoVM/pull/1452>`_: TC: report barriers and warp operations only some threads reach (TC-W4020)
- `#1455 <https://github.com/beehive-lab/TornadoVM/pull/1455>`_: tornado-test: --device selects the unit tests' device
- `#1449 <https://github.com/beehive-lab/TornadoVM/pull/1449>`_: Validate host buffers for cuVS all-neighbors
- `#1314 <https://github.com/beehive-lab/TornadoVM/pull/1314>`_: [runtime] One typed options API for every tornado.* flag; remove dead and unused flags
- `#1438 <https://github.com/beehive-lab/TornadoVM/pull/1438>`_: [tc] Index arrays as a[i] and declare typed kernel parameters
- `#1441 <https://github.com/beehive-lab/TornadoVM/pull/1441>`_: [build] Take mslcheck out of the Maven build
- `#1443 <https://github.com/beehive-lab/TornadoVM/pull/1443>`_: [fix] Keep the caller's directory off the generated argfile's module path
- `#1442 <https://github.com/beehive-lab/TornadoVM/pull/1442>`_: [api] Wrap read-only segments, and refuse to copy into them from the device
- `#1440 <https://github.com/beehive-lab/TornadoVM/pull/1440>`_: [cleanup] Remove the deprecated code feature extraction
- `#1318 <https://github.com/beehive-lab/TornadoVM/pull/1318>`_: Keep the test and example modules off the SDK runtime module path
- `#1439 <https://github.com/beehive-lab/TornadoVM/pull/1439>`_: Remove the virtual device as obsolete due to TC's headless compilation
- `#1372 <https://github.com/beehive-lab/TornadoVM/pull/1372>`_: [runtime] --printBytecodes: a table of the bytecodes, the old lines kept as a style
- `#1427 <https://github.com/beehive-lab/TornadoVM/pull/1427>`_: Remove the native-array header
- `#1417 <https://github.com/beehive-lab/TornadoVM/pull/1417>`_: [TC] Tiles: gather/scatter, tile-scalar operators, run-time fill values, permute
- `#1418 <https://github.com/beehive-lab/TornadoVM/pull/1418>`_: [TC][OpenCL] Align only the local arrays a 16-byte load reads (NVIDIA OpenCL rejects aligned local short arrays)
- `#1421 <https://github.com/beehive-lab/TornadoVM/pull/1421>`_: Order and transfer objects written on one device and read on another in a multi-device plan
- `#1435 <https://github.com/beehive-lab/TornadoVM/pull/1435>`_: Update the PR template: HIP, JDK SDKs, checkstyle and Leyden/native-image checks
- `#1422 <https://github.com/beehive-lab/TornadoVM/pull/1422>`_: [TC] Portable matrix fragments: keep A in FP16 until the multiply (168 -> 40 registers on NVIDIA OpenCL)
- `#1391 <https://github.com/beehive-lab/TornadoVM/pull/1391>`_: Keep a plan runnable after an out-of-memory allocation (fixes #1389; root cause of #1373's crash)
- `#1434 <https://github.com/beehive-lab/TornadoVM/pull/1434>`_: [cudf] readParquetColumns takes its row-group range from a holder
- `#1429 <https://github.com/beehive-lab/TornadoVM/pull/1429>`_: Fix Metal crash when one execution plan closes while another launches
- `#1433 <https://github.com/beehive-lab/TornadoVM/pull/1433>`_: [hip] Wait for graphs that copy from the host under async graph launch
- `#1432 <https://github.com/beehive-lab/TornadoVM/pull/1432>`_: Fix JVM crash when re-executing a plan after device out-of-memory
- `#1431 <https://github.com/beehive-lab/TornadoVM/pull/1431>`_: [portable] Use FFMSupport.sharedArena() in the Parquet reader, and reject direct Arena.ofShared() in checkstyle
- `#1420 <https://github.com/beehive-lab/TornadoVM/pull/1420>`_: [Metal] Map memory that several task graphs consume with one buffer
- `#1414 <https://github.com/beehive-lab/TornadoVM/pull/1414>`_: Update the README's LangChain4j and Quarkus docs links to the jitllm pages


Unreleased
----------

Breaking Changes
~~~~~~~~~~~~~~~~

- `#1427 <https://github.com/beehive-lab/TornadoVM/pull/1427>`_: Native arrays are stored without a header, on the host and on the device: element 0 is at offset 0.
  ``fromSegmentShallow`` is replaced by ``wrap``; ``ARRAY_HEADER``, ``getSegmentWithHeader``, ``getNumBytesOfSegmentWithHeader`` and ``getNumBytesWithHeader`` are removed; ``TornadoMemorySegment`` loses its ``numElements`` and ``baseIndex`` arguments;
  ``-Dtornado.panama.objectHeader`` is ignored, and ``-Dtornado.cuda.payloadAlignment`` and ``-Dtornado.hip.payloadAlignment`` are removed.
  Prebuilt kernels receive a pointer to element 0, and kernels emitted by ``tc emit`` can take hidden trailing array-length parameters.
  See "Migrating from the array header" in :doc:`offheap-types`.
- `#1440 <https://github.com/beehive-lab/TornadoVM/pull/1440>`_: Remove the deprecated code feature extraction: ``-Dtornado.feature.extraction`` and ``-Dtornado.features.dump.dir`` are ignored, and ``TcKernels.compile`` no longer takes a device context.

TornadoVM 8.3.0
---------------
10/12/26

Bug Fixes
~~~~~~~~~~~~

- `#1411 <https://github.com/beehive-lab/TornadoVM/pull/1411>`_: Upload shared EVERY_EXECUTION inputs to every device of a multi-device plan on each run

Other Changes
~~~~~~~~~~~~

- `#1401 <https://github.com/beehive-lab/TornadoVM/pull/1401>`_: [hip] Align buffer payloads to 256 bytes by default
- `#1400 <https://github.com/beehive-lab/TornadoVM/pull/1400>`_: [cublas] gemmEx FP16->FP32 into a column block of a wider output
- `#1398 <https://github.com/beehive-lab/TornadoVM/pull/1398>`_: [KernelContext] Matrix fragments: portable FP16 tile multiply, on tensor cores and WMMA
- `#1399 <https://github.com/beehive-lab/TornadoVM/pull/1399>`_: [KernelContext] schedulingBarrier: keep the device scheduler from moving loads across a point
- `#1384 <https://github.com/beehive-lab/TornadoVM/pull/1384>`_: [KernelContext] Float and 16-bit cp.async, loadLocalFloat4 and FloatArray.setFloat4
- `#1385 <https://github.com/beehive-lab/TornadoVM/pull/1385>`_: [cuda] TF32 tensor-core MMA in KernelContext
- `#1386 <https://github.com/beehive-lab/TornadoVM/pull/1386>`_: [cuda] XOR-swizzled and paired MMA fragment loads
- `#1321 <https://github.com/beehive-lab/TornadoVM/pull/1321>`_: [cuda] Wait once per CUDA-graph plan instead of after every task-graph
- `#1396 <https://github.com/beehive-lab/TornadoVM/pull/1396>`_: [runtime] Skip redundant grid task name checks in withGraph
- `#1397 <https://github.com/beehive-lab/TornadoVM/pull/1397>`_: [runtime] Reuse EmptyProfiler and skip task-name registration when profiling is off
- `#1341 <https://github.com/beehive-lab/TornadoVM/pull/1341>`_: [tc] Divide by a power of two as a multiply, so strict OpenCL plans are not fused
- `#1404 <https://github.com/beehive-lab/TornadoVM/pull/1404>`_: Rebuild the TornadoVM AI connector after each release
- `#1394 <https://github.com/beehive-lab/TornadoVM/pull/1394>`_: Add a strict FP32 switch for cuDNN convolutions
- `#1382 <https://github.com/beehive-lab/TornadoVM/pull/1382>`_: [cuda] Place local arrays above 48 KB in dynamic shared memory
- `#1383 <https://github.com/beehive-lab/TornadoVM/pull/1383>`_: [cuda] Align array payloads to 128 bytes by default
- `#1390 <https://github.com/beehive-lab/TornadoVM/pull/1390>`_: [build] Publish the HIP driver (tornado-drivers-hip) to Maven Central
- `#1388 <https://github.com/beehive-lab/TornadoVM/pull/1388>`_: [runtime] Find the SDK's native libraries without java.library.path
- `#1387 <https://github.com/beehive-lab/TornadoVM/pull/1387>`_: [build] Drop the default implementation properties and java.naming from the launcher
- `#1381 <https://github.com/beehive-lab/TornadoVM/pull/1381>`_: [runtime] A graph with a reduction accepts untransferred intermediate arrays
- `#1380 <https://github.com/beehive-lab/TornadoVM/pull/1380>`_: [TC] Allow private HalfFloat[] arrays in kernels
- `#1378 <https://github.com/beehive-lab/TornadoVM/pull/1378>`_: [runtime] Copy-back leaves unchanged final fields alone (JDK 26 final-field mutation)
- `#1377 <https://github.com/beehive-lab/TornadoVM/pull/1377>`_: [build] Drop --add-opens java.base/java.lang from the launcher flags
- `#1376 <https://github.com/beehive-lab/TornadoVM/pull/1376>`_: [TC] CUDA: #pragma unroll on constant-trip loops too large for TC's unroller
- `#1379 <https://github.com/beehive-lab/TornadoVM/pull/1379>`_: [TC] CUDA: let a half product and sum contract into __hfma unless the plan is strict
- `#1375 <https://github.com/beehive-lab/TornadoVM/pull/1375>`_: Include the HIP backend in tornado-native-image
- `#1374 <https://github.com/beehive-lab/TornadoVM/pull/1374>`_: [CUDA] Fix JVM SIGSEGV when a plan is freed while it executes on another thread (#1373)
- `#1369 <https://github.com/beehive-lab/TornadoVM/pull/1369>`_: [runtime] Modernise TornadoVMInterpreter: decoded sealed instructions, clearer errors, four fixes
- `#1371 <https://github.com/beehive-lab/TornadoVM/pull/1371>`_: [CI] Build and test each SDK in one job, without artifact hand-over
- `#1367 <https://github.com/beehive-lab/TornadoVM/pull/1367>`_: [runtime] An SDK built for several vendors starts on a host with one
- `#1365 <https://github.com/beehive-lab/TornadoVM/pull/1365>`_: [portable] Parquet column reads decoded on the device, and read-prefetch hints
- `#1368 <https://github.com/beehive-lab/TornadoVM/pull/1368>`_: [libs] Native cuDF and cuVS claim only the AMD GPUs hipDF and hipVS have code for
- `#1364 <https://github.com/beehive-lab/TornadoVM/pull/1364>`_: [portable] The cuDF Parquet library tasks on the host with parquet-java
- `#1363 <https://github.com/beehive-lab/TornadoVM/pull/1363>`_: [portable] KernelContext library tasks for cuDF and cuVS, and a capability query
- `#1360 <https://github.com/beehive-lab/TornadoVM/pull/1360>`_: [runtime] Library providers may serve some functions of a library
- `#1359 <https://github.com/beehive-lab/TornadoVM/pull/1359>`_: [ROCm] Fused NHWC convolution on MIOpen with a libtornado-ck epilogue
- `#1370 <https://github.com/beehive-lab/TornadoVM/pull/1370>`_: [CI] Run the HIP legs for pull requests from forks
- `#1366 <https://github.com/beehive-lab/TornadoVM/pull/1366>`_: [test] Split TestCuDnn into CUDA-only TestCuDnn and HIP-only TestMIOpen
- `#1362 <https://github.com/beehive-lab/TornadoVM/pull/1362>`_: [CI] Run the HIP backend's regression tests on the amd-builder runner
- `#1358 <https://github.com/beehive-lab/TornadoVM/pull/1358>`_: [ROCm] Device views on the HIP backend
- `#1357 <https://github.com/beehive-lab/TornadoVM/pull/1357>`_: Move third-party notices into LICENSE and add a NOTICE file
- `#1354 <https://github.com/beehive-lab/TornadoVM/pull/1354>`_: Build and publish Linux HIP SDKs from an amd-builder runner
- `#1353 <https://github.com/beehive-lab/TornadoVM/pull/1353>`_: [TC] Run CudfTransformTest only with TC_CUDF_TEST=1
- `#1355 <https://github.com/beehive-lab/TornadoVM/pull/1355>`_: Pass only version and push_images to the docker-tornadovm dispatch


TornadoVM 8.2.0
---------------
24/11/26

Compatibility
~~~~~~~~~~~~

- `#1348 <https://github.com/beehive-lab/TornadoVM/pull/1348>`_: [build] Cache the CUTLASS checkout outside target/ and retry stalled fetches

Other Changes
~~~~~~~~~~~~

- `#1334 <https://github.com/beehive-lab/TornadoVM/pull/1334>`_: [API][TC] KernelContext.simdShuffle: read a value from any lane of the warp
- `#1325 <https://github.com/beehive-lab/TornadoVM/pull/1325>`_: [metal] Extend foreign device views API to Metal
- `#1350 <https://github.com/beehive-lab/TornadoVM/pull/1350>`_: Add channels-last cuDNN convolutions with a fused bias, residual and ReLU epilogue
- `#1349 <https://github.com/beehive-lab/TornadoVM/pull/1349>`_: [cublas] FP32 and TF32 cuBLASLt products with bias, GELU and ReLU epilogues
- `#1347 <https://github.com/beehive-lab/TornadoVM/pull/1347>`_: [tc] Run on Eclipse OpenJ9 / IBM Semeru: translate FdLibm for natively declared StrictMath functions
- `#1343 <https://github.com/beehive-lab/TornadoVM/pull/1343>`_: Use automatic arenas instead of shared arenas in a native image
- `#1345 <https://github.com/beehive-lab/TornadoVM/pull/1345>`_: [TC] Let a device function read a constant table, and probe CUDA once in the math test
- `#1344 <https://github.com/beehive-lab/TornadoVM/pull/1344>`_: [build] Publish the aggregator POMs with ${revision} resolved
- `#1342 <https://github.com/beehive-lab/TornadoVM/pull/1342>`_: Copy between Java arrays and native arrays in one bulk copy
- `#1336 <https://github.com/beehive-lab/TornadoVM/pull/1336>`_: [TC] Java-exact math (tc emit --java-math): StrictMath's functions bit-identical on the device
- `#1335 <https://github.com/beehive-lab/TornadoVM/pull/1335>`_: [TC] Device functions: null-aware rows and error codes for cudf::transform (tc emit --null-aware --errors)
- `#1333 <https://github.com/beehive-lab/TornadoVM/pull/1333>`_: [TC] Device-function output: compile a scalar Java method as a cudf::transform CUDA UDF (tc emit --device-fn)
- `#1332 <https://github.com/beehive-lab/TornadoVM/pull/1332>`_: [TC] tc emit --strict-fp, and CUDA source that stays strict under any compiler
- `#1331 <https://github.com/beehive-lab/TornadoVM/pull/1331>`_: [cuDF] Leave a host's RMM resource alone, drop the per-call sync, lock the regex cache
- `#1330 <https://github.com/beehive-lab/TornadoVM/pull/1330>`_: [docs] List the HIP backend and its flags
- `#1326 <https://github.com/beehive-lab/TornadoVM/pull/1326>`_: Let a task graph consume device buffers persisted by another execution plan
- `#1327 <https://github.com/beehive-lab/TornadoVM/pull/1327>`_: [ROCm] Add a HIP backend for AMD GPUs
- `#1329 <https://github.com/beehive-lab/TornadoVM/pull/1329>`_: [cuDF] Read and write INT8/INT16 Parquet columns; read files of differing writers together
- `#1328 <https://github.com/beehive-lab/TornadoVM/pull/1328>`_: [API][TC] KernelContext.mmaFragmentA/B: tensor-core fragments from registers (CUDA)


TornadoVM 8.1.0
---------------
06/11/26

Improvements
~~~~~~~~~~~~

- `#1319 <https://github.com/beehive-lab/TornadoVM/pull/1319>`_: [cuda] Bind a kernel argument to device memory another library owns 

Compatibility
~~~~~~~~~~~~

- `#1293 <https://github.com/beehive-lab/TornadoVM/pull/1293>`_: [release] glibc-compatible CUDA shims, build-platform-sdks.py, and a complete Maven Central deploy

Bug Fixes
~~~~~~~~~~~~

- `#1308 <https://github.com/beehive-lab/TornadoVM/pull/1308>`_: [runtime] Copies back on demand: from the task's device, and a partial range only once
- `#1303 <https://github.com/beehive-lab/TornadoVM/pull/1303>`_: [TC][OpenCL] Unroll loops that store into private memory at a variable address (NVIDIA 'unsupported operation')
- `#1305 <https://github.com/beehive-lab/TornadoVM/pull/1305>`_: [CUDA] Keep pinned host memory allocated until it is unregistered (cuMemcpyHtoDAsync INVALID_VALUE after dropped plans)

Other Changes
~~~~~~~~~~~~

- `#1323 <https://github.com/beehive-lab/TornadoVM/pull/1323>`_: Fill native arrays in bulk in init()
- `#1315 <https://github.com/beehive-lab/TornadoVM/pull/1315>`_: [API] TaskGraph.consumeFromUnifiedMemory: consume host arrays in place on unified-memory devices
- `#1322 <https://github.com/beehive-lab/TornadoVM/pull/1322>`_: [build] Wait for the OpenCL and Metal drivers on Maven Central before dispatching downstream
- `#1320 <https://github.com/beehive-lab/TornadoVM/pull/1320>`_: [build] Publish OpenCL and Metal drivers to Maven Central; run without an SDK
- `#1316 <https://github.com/beehive-lab/TornadoVM/pull/1316>`_: tc emit: every kernel of a file, CUDA target options, object parameters and compiler-style diagnostics
- `#1313 <https://github.com/beehive-lab/TornadoVM/pull/1313>`_: Pick the make build profile from JAVA_HOME so plain make works on JDK 22+
- `#1311 <https://github.com/beehive-lab/TornadoVM/pull/1311>`_: [API] TornadoExecutionPlan.initializeDeviceAsync: initialise the device while the program sets up
- `#1310 <https://github.com/beehive-lab/TornadoVM/pull/1310>`_: [Runtime] Create each backend the first time it is needed
- `#1299 <https://github.com/beehive-lab/TornadoVM/pull/1299>`_: Share TC kernels across array sizes with an opt-in dynamic shapes plan option
- `#1307 <https://github.com/beehive-lab/TornadoVM/pull/1307>`_: [build] Group library-task modules and their native shims under tornado-native-libs/
- `#1306 <https://github.com/beehive-lab/TornadoVM/pull/1306>`_: [TC][CUDA Tile] Masked loads and stores when the tile shape does not divide the tensor (partial tiles read past the edge)
- `#1294 <https://github.com/beehive-lab/TornadoVM/pull/1294>`_: CI: dispatch the TornadoVM version bump to tornadovm-benchmark-suite


TornadoVM 8.0.0
---------------
26/10/26

Compatibility
~~~~~~~~~~~~

- `#1268 <https://github.com/beehive-lab/TornadoVM/pull/1268>`_: CI: fast tests on PRs to develop (Linux + macOS), no tests on merge, nightly full run on develop
- `#1264 <https://github.com/beehive-lab/TornadoVM/pull/1264>`_: [docs] Fix the stale docs version and the release step that bumps it

Bug Fixes
~~~~~~~~~~~~

- `#1271 <https://github.com/beehive-lab/TornadoVM/pull/1271>`_: [cuda] Synchronize CUDADevice version and OpenCL-API query helpers

Other Changes
~~~~~~~~~~~~

- `#1277 <https://github.com/beehive-lab/TornadoVM/pull/1277>`_: [cuda] Add tornado.cuda.sched to choose how host threads wait
- `#1278 <https://github.com/beehive-lab/TornadoVM/pull/1278>`_: [build] Find Python modules pip just installed in a new user site
- `#1279 <https://github.com/beehive-lab/TornadoVM/pull/1279>`_: [runtime] Warn when a KernelContext task runs without a worker grid
- `#1283 <https://github.com/beehive-lab/TornadoVM/pull/1283>`_: [release] Fetch libcudf for the shim's CUDA and check the shims' glibc floor
- `#1290 <https://github.com/beehive-lab/TornadoVM/pull/1290>`_: [mlx] Report MLX unit tests as unsupported on every non-Metal backend
- `#1291 <https://github.com/beehive-lab/TornadoVM/pull/1291>`_: [runtime] Check the context slot, not the backend device index, when an interpreter opens its context
- `#1289 <https://github.com/beehive-lab/TornadoVM/pull/1289>`_: [cuda] Unpin host memory off the threads that run plans, so multi-GPU NCCL plans in one process cannot deadlock
- `#1288 <https://github.com/beehive-lab/TornadoVM/pull/1288>`_: [nccl] Overlap an all-reduce with other work on a side stream
- `#1287 <https://github.com/beehive-lab/TornadoVM/pull/1287>`_: Skip NaN comparisons in TestFloatBitsAndComparisons under OpenCL fast-relaxed math
- `#1281 <https://github.com/beehive-lab/TornadoVM/pull/1281>`_: [tc] Speed up the TC compiler on large kernels
- `#1285 <https://github.com/beehive-lab/TornadoVM/pull/1285>`_: [cublas][cudnn] BF16 GemmEx with an FP32 result, convolution gradients, attention on a packed QKV projection
- `#1280 <https://github.com/beehive-lab/TornadoVM/pull/1280>`_: [cuda] Load the newest CUDA library versions first
- `#1276 <https://github.com/beehive-lab/TornadoVM/pull/1276>`_: [cudf] Keep an eighth of the card in the memory pool between calls
- `#1275 <https://github.com/beehive-lab/TornadoVM/pull/1275>`_: Convert FP8 scalars through tile casts so FP8 scale and compare compile under CUDA Tile
- `#1272 <https://github.com/beehive-lab/TornadoVM/pull/1272>`_: Fix Windows/CUDA 13 portability issues in TC tests, example kernel, cuSPARSE and SDK packaging
- `#1274 <https://github.com/beehive-lab/TornadoVM/pull/1274>`_: CI: skip PR CI when a pull request only changes images
- `#1273 <https://github.com/beehive-lab/TornadoVM/pull/1273>`_: [chore] Update logo in README
- `#1270 <https://github.com/beehive-lab/TornadoVM/pull/1270>`_: [unittests] Fix TestVirtualDeviceKernel failing on every platform: compare kernels without source positions
- `#1269 <https://github.com/beehive-lab/TornadoVM/pull/1269>`_: CI: wait for Maven Central before dispatching downstream version bumps
- `#1267 <https://github.com/beehive-lab/TornadoVM/pull/1267>`_: [docs] Move fast start-up up in the README and refresh the Leyden/native image guide
- `#1249 <https://github.com/beehive-lab/TornadoVM/pull/1249>`_: Build: install only the Python modules the scripts use, and show why pip refused
- `#1266 <https://github.com/beehive-lab/TornadoVM/pull/1266>`_: Relicense TornadoVM under the Apache License, Version 2.0
- `#1265 <https://github.com/beehive-lab/TornadoVM/pull/1265>`_: [release] Build the CUDA SDK on Linux aarch64 in the release SDK workflow
- `#1228 <https://github.com/beehive-lab/TornadoVM/pull/1228>`_: [compiler] Replace the Graal compiler with TC, TornadoVM's own Java bytecode to kernel compiler
- `#1260 <https://github.com/beehive-lab/TornadoVM/pull/1260>`_: [Hybrid API][OpenCL] Add CLBlast library task support
- `#1263 <https://github.com/beehive-lab/TornadoVM/pull/1263>`_: Merge withCompilerFlags into the backend defaults on every backend, and add withCompilerFlags(flags)
- `#1261 <https://github.com/beehive-lab/TornadoVM/pull/1261>`_: [cudnn] Channels-last (NHWC) convolutions, FP32 and FP16
- `#1250 <https://github.com/beehive-lab/TornadoVM/pull/1250>`_: Build: cudnn-jni and cutlass-jni find JNI on a headless JDK
- `#1251 <https://github.com/beehive-lab/TornadoVM/pull/1251>`_: Build: skip the cuDNN shim without cuDNN instead of failing the CUDA backend
- `#1255 <https://github.com/beehive-lab/TornadoVM/pull/1255>`_: [cuda] Report prebuilt device-launch kernels as unsupported on a pre-CUDA-12 NVRTC
- `#1254 <https://github.com/beehive-lab/TornadoVM/pull/1254>`_: [cudnn] Report fused SDPA as unsupported when the device or build cannot run it
- `#1253 <https://github.com/beehive-lab/TornadoVM/pull/1253>`_: Fix stale Metal native-stream docs
- `#1238 <https://github.com/beehive-lab/TornadoVM/pull/1238>`_: Keep outgrown cuDNN workspaces until the context is destroyed
- `#1252 <https://github.com/beehive-lab/TornadoVM/pull/1252>`_: [cudnn] Add an FP16 convolution with tensor-core maths
- `#1245 <https://github.com/beehive-lab/TornadoVM/pull/1245>`_: Fix Maven Central deploy hang caused by concurrent GPG signing
- `#1244 <https://github.com/beehive-lab/TornadoVM/pull/1244>`_: [metal] Wait for MLX library work before host reads and writes under -Dtornado.mlx.async=true
- `#1243 <https://github.com/beehive-lab/TornadoVM/pull/1243>`_: Look up a task's device-local index once


TornadoVM 7.3.1
---------------
15/10/26

Other Changes
~~~~~~~~~~~~

- `#1240 <https://github.com/beehive-lab/TornadoVM/pull/1240>`_: Deploy tornado-mlx and tornado-nccl to Maven Central in the release pipeline


TornadoVM 7.3.0
---------------
14/10/26

Other Changes
~~~~~~~~~~~~

- `#1237 <https://github.com/beehive-lab/TornadoVM/pull/1237>`_: [mlx] Asynchronous MLX dispatch on Metal and cached-context attention
- `#1180 <https://github.com/beehive-lab/TornadoVM/pull/1180>`_: [nccl] Add tornado-nccl: NCCL collectives, send/recv, groups and plan-group steps on TornadoVM device buffers
- `#1128 <https://github.com/beehive-lab/TornadoVM/pull/1128>`_: Keep only the latest execution result by default, with an option to keep all
- `#1188 <https://github.com/beehive-lab/TornadoVM/pull/1188>`_: [mlx] Apple MLX library tasks on the Metal backend
- `#1235 <https://github.com/beehive-lab/TornadoVM/pull/1235>`_: Upgrade unit tests to JUnit 6.1.3, and make tornado-test fail on crashed test JVMs and on failures without -V
- `#1234 <https://github.com/beehive-lab/TornadoVM/pull/1234>`_: Move tornado-benchmarks to beehive-lab/tornadovm-benchmark-suite
- `#1178 <https://github.com/beehive-lab/TornadoVM/pull/1178>`_: [cuda] Abandon a CUDA-graph capture that fails part-way so later captures on the device work
- `#1187 <https://github.com/beehive-lab/TornadoVM/pull/1187>`_: [cuda] Follow the calling thread's stream in the CUDA library providers
- `#1230 <https://github.com/beehive-lab/TornadoVM/pull/1230>`_: [tests] Skip device-specific TestDevices cases and relax TestWarmUp timing bound
- `#1231 <https://github.com/beehive-lab/TornadoVM/pull/1231>`_: [tests] Fix KernelContext mxm and one-block reduction tests
- `#1179 <https://github.com/beehive-lab/TornadoVM/pull/1179>`_: [cuda] Give each GPU its own primary context instead of sharing GPU 0's
- `#1177 <https://github.com/beehive-lab/TornadoVM/pull/1177>`_: [cuda] Capture CUDA graphs in thread-local mode so plans on other threads can keep working
- `#1185 <https://github.com/beehive-lab/TornadoVM/pull/1185>`_: [cublas] Follow the calling thread's stream instead of the one the handle was created on
- `#1198 <https://github.com/beehive-lab/TornadoVM/pull/1198>`_: Add 32- and 64-bit word access to ByteArray
- `#1209 <https://github.com/beehive-lab/TornadoVM/pull/1209>`_: [cuda] Launch CUDA graphs without waiting when they copy nothing to the host
- `#1213 <https://github.com/beehive-lab/TornadoVM/pull/1213>`_: Import a graph's unnamed consumes from the previous graph when it also consumes by name
- `#1216 <https://github.com/beehive-lab/TornadoVM/pull/1216>`_: [metal] Encode kernels into shared command buffers and wait only where the host needs a result (6x LLM decode)
- `#1217 <https://github.com/beehive-lab/TornadoVM/pull/1217>`_: [metal] Resolve the Objective-C message-send handles once instead of on every send
- `#1225 <https://github.com/beehive-lab/TornadoVM/pull/1225>`_: [graal] Report the backends' DivNode as non-associative so loop reassociation skips nested divisions
- `#1226 <https://github.com/beehive-lab/TornadoVM/pull/1226>`_: [cuda] Reinterpret the bits in Float.float16ToFloat(short) instead of converting the integer value
- `#1224 <https://github.com/beehive-lab/TornadoVM/pull/1224>`_: [metal][cuda] Vector-width loads from FloatArray and HalfFloatArray
- `#1223 <https://github.com/beehive-lab/TornadoVM/pull/1223>`_: [metal] Half-precision, transposed and threadgroup-store SIMD-group matrix primitives
- `#1222 <https://github.com/beehive-lab/TornadoVM/pull/1222>`_: [cudf] Release SDKs build and ship libtornado-cudf.so
- `#1219 <https://github.com/beehive-lab/TornadoVM/pull/1219>`_: [cudf] Give the shim's memory pool a release threshold (TORNADO_CUDF_POOL_RELEASE_MB)
- `#1220 <https://github.com/beehive-lab/TornadoVM/pull/1220>`_: [cudf] readParquetColumns reads evolved schemas: absent columns as nulls, int and float widened
- `#1215 <https://github.com/beehive-lab/TornadoVM/pull/1215>`_: [cudf] DECIMAL columns read and written as unscaled INT64; FLOAT columns written
- `#1221 <https://github.com/beehive-lab/TornadoVM/pull/1221>`_: [cudf] writeParquetColumnsWithStrings: STRING columns gathered to the written rows inside the write
- `#1196 <https://github.com/beehive-lab/TornadoVM/pull/1196>`_: [cuda] Add a 16-byte cp.async copy to KernelContext
- `#1214 <https://github.com/beehive-lab/TornadoVM/pull/1214>`_: [metal] Report why a compute pipeline could not be created instead of exiting silently
- `#1201 <https://github.com/beehive-lab/TornadoVM/pull/1201>`_: [cuda] Unroll CUDA Tile k-loops per architecture, with tornado.cuda.tile.unrollKLoop to override
- `#1211 <https://github.com/beehive-lab/TornadoVM/pull/1211>`_: [cudf] readParquetColumns reads FLOAT32 columns widened to FP64
- `#1208 <https://github.com/beehive-lab/TornadoVM/pull/1208>`_: [runtime] Sketches built concurrently keep their own argument accesses
- `#1210 <https://github.com/beehive-lab/TornadoVM/pull/1210>`_: [cuda][metal] Full thread blocks for loop bounds with no usable divisor (up to 99x CUDA, 2.7x Metal)
- `#1206 <https://github.com/beehive-lab/TornadoVM/pull/1206>`_: [cudf] sortKeys: sort a key set once on the device, probe it with a kernel
- `#1207 <https://github.com/beehive-lab/TornadoVM/pull/1207>`_: [cudf] sortedOrderLongs, readParquetStringColumns, groupAggregateLongs
- `#1203 <https://github.com/beehive-lab/TornadoVM/pull/1203>`_: [runtime] Release the device buffers of device-only intermediates when a plan is freed
- `#1204 <https://github.com/beehive-lab/TornadoVM/pull/1204>`_: [cuda] Wait for the zero-fill of a recycled write-only buffer before handing it out
- `#1205 <https://github.com/beehive-lab/TornadoVM/pull/1205>`_: [cudf] writeParquetColumns: write device buffers to a Parquet file
- `#1200 <https://github.com/beehive-lab/TornadoVM/pull/1200>`_: [cudf] Typed, nullable Parquet reads and set membership, for lakehouse merge-on-read


TornadoVM 7.2.0
---------------
07/10/26

Other Changes
~~~~~~~~~~~~

- `#1183 <https://github.com/beehive-lab/TornadoVM/pull/1183>`_: Chain consumeFromDevice between graphs when a whole multi-graph plan executes
- `#1163 <https://github.com/beehive-lab/TornadoVM/pull/1163>`_: [api] Support native arrays with more than Integer.MAX_VALUE elements
- `#1195 <https://github.com/beehive-lab/TornadoVM/pull/1195>`_: Add KernelContext mmaLoadA/mmaLoadB fragment loads from global HalfFloatArray (CUDA)
- `#1194 <https://github.com/beehive-lab/TornadoVM/pull/1194>`_: [cuda] Keep CUDA Tile k-loops rolled instead of fully unrolling them
- `#1191 <https://github.com/beehive-lab/TornadoVM/pull/1191>`_: Remove the SNMP UPS power reader and the snmp4j dependency
- `#1173 <https://github.com/beehive-lab/TornadoVM/pull/1173>`_: Fix device index for tasks on identical GPUs
- `#1182 <https://github.com/beehive-lab/TornadoVM/pull/1182>`_: Fix --ea: disable assertions for the relocated tornado.graal package


TornadoVM 7.1.0
---------------
04/10/26

Compatibility
~~~~~~~~~~~~

- `#1170 <https://github.com/beehive-lab/TornadoVM/pull/1170>`_: Scope the device-reset flag to the execution plan that was reset

Bug Fixes
~~~~~~~~~~~~

- `#1132 <https://github.com/beehive-lab/TornadoVM/pull/1132>`_: [opencl] Handle LogicConstantNode in branch and loop conditions

Other Changes
~~~~~~~~~~~~

- `#1175 <https://github.com/beehive-lab/TornadoVM/pull/1175>`_: [cuda] Report driver dispatch time for kernel launches and data transfers
- `#1174 <https://github.com/beehive-lab/TornadoVM/pull/1174>`_: [test] Run PrebuiltTests on the device selected by tornado.unittests.device
- `#1169 <https://github.com/beehive-lab/TornadoVM/pull/1169>`_: [cudf] Bind STRING columns and cudf::strings::contains_re over them
- `#1168 <https://github.com/beehive-lab/TornadoVM/pull/1168>`_: [cudf] Bind cudf::io::read_parquet, so a column reaches the device without the host
- `#1167 <https://github.com/beehive-lab/TornadoVM/pull/1167>`_: [cudf] Allocate through an RMM pool instead of a raw cudaMalloc per call
- `#1165 <https://github.com/beehive-lab/TornadoVM/pull/1165>`_: [profiler] Record COPY_OUT_TIME for copy-outs when dependency tracking is off
- `#1164 <https://github.com/beehive-lab/TornadoVM/pull/1164>`_: [ci] Run Build & Test on every PR label event and the full sweep weekly
- `#1171 <https://github.com/beehive-lab/TornadoVM/pull/1171>`_: Make withCompilerFlags reach the compiler, and add TornadoExecutionPlan.withStrictFloatingPoint()
- `#1166 <https://github.com/beehive-lab/TornadoVM/pull/1166>`_: [unittests] Fix TestDynamicParallelism#testPendingLaunchCountMustBePositive on OpenCL and Metal
- `#1172 <https://github.com/beehive-lab/TornadoVM/pull/1172>`_: [cuda] Emit signed char for Java bytes so negative values survive on AArch64 hosts
- `#1162 <https://github.com/beehive-lab/TornadoVM/pull/1162>`_: Test task graphs at the initial capacity and growing twice
- `#1160 <https://github.com/beehive-lab/TornadoVM/pull/1160>`_: [cuda] Fix host-memory pinning across execution plans: keep live plans' pins, pin only per-execution transfers
- `#1159 <https://github.com/beehive-lab/TornadoVM/pull/1159>`_: [api] transferToHost on a multi-graph plan: only the graphs that take the object copy it out
- `#1158 <https://github.com/beehive-lab/TornadoVM/pull/1158>`_: [runtime][opencl][cuda][metal] Free every task-graph of a plan on close and ignore double frees of shared buffers
- `#1124 <https://github.com/beehive-lab/TornadoVM/pull/1124>`_: Skip String.format in TornadoLogger when logging is disabled
- `#1126 <https://github.com/beehive-lab/TornadoVM/pull/1126>`_: Replace streams and per-execution collections on the dispatch path with loops and a reused count array
- `#1127 <https://github.com/beehive-lab/TornadoVM/pull/1127>`_: Remove the hard-coded -XX:+UseParallelGC
- `#1136 <https://github.com/beehive-lab/TornadoVM/pull/1136>`_: [cuda] Dynamic Parallelism: launch kernels from device code with KernelContext.launch
- `#1140 <https://github.com/beehive-lab/TornadoVM/pull/1140>`_: [opencl][cuda][metal] Lower >>> as a logical shift
- `#1141 <https://github.com/beehive-lab/TornadoVM/pull/1141>`_: [opencl][cuda][metal] Support float bit reinterpretation and honour unordered float comparisons in branch conditions
- `#1143 <https://github.com/beehive-lab/TornadoVM/pull/1143>`_: Fix task graph hang when a task receives the same array in several written arguments
- `#1142 <https://github.com/beehive-lab/TornadoVM/pull/1142>`_: Let task graphs grow past 256 tasks and 1024 graph nodes
- `#1144 <https://github.com/beehive-lab/TornadoVM/pull/1144>`_: [opencl][cuda][metal] Fold binary math intrinsics of constants without aborting, and support constant branch conditions on Metal
- `#1145 <https://github.com/beehive-lab/TornadoVM/pull/1145>`_: [metal] Pass global sizes with setBytes and wait for command buffers on a shared event
- `#1155 <https://github.com/beehive-lab/TornadoVM/pull/1155>`_: [cuda] cuVS library provider: brute-force kNN, all-neighbors k-NN graph and k-means as library tasks
- `#1146 <https://github.com/beehive-lab/TornadoVM/pull/1146>`_: [opencl][cuda][metal] Publish the backend device list only after it is filled
- `#1138 <https://github.com/beehive-lab/TornadoVM/pull/1138>`_: [compiler] Fix 'if (A || B) {...} else {...}': else branch falling through (#1137)


TornadoVM 7.0.1
---------------
24/09/26

Other Changes
~~~~~~~~~~~~

- `#1116 <https://github.com/beehive-lab/TornadoVM/pull/1116>`_: Deploy the CUDA backend (cuTile) and all CUDA library bindings to Maven Central
- `#1117 <https://github.com/beehive-lab/TornadoVM/pull/1117>`_: Guard FloatAtomicFail on CUDA and drop a stray javac argfile
- `#1115 <https://github.com/beehive-lab/TornadoVM/pull/1115>`_: Fix the IntelliJ build path so it produces a runnable SDK


TornadoVM 7.0.0
---------------
22/09/26

Compatibility
~~~~~~~~~~~~

- `#1112 <https://github.com/beehive-lab/TornadoVM/pull/1112>`_: [docs] Document the TileContext API in the programming guide and rename the Kernel API section to KernelContext API

Bug Fixes
~~~~~~~~~~~~

- `#1098 <https://github.com/beehive-lab/TornadoVM/pull/1098>`_: [cuda] Let a converted half be read back as a value, not only stored

Other Changes
~~~~~~~~~~~~

- `#1092 <https://github.com/beehive-lab/TornadoVM/pull/1092>`_: Zero-initialize private arrays allocated with new T[n]
- `#1113 <https://github.com/beehive-lab/TornadoVM/pull/1113>`_: [metal] Read a half numerically for getFloat32(), not as its bit pattern
- `#1110 <https://github.com/beehive-lab/TornadoVM/pull/1110>`_: Add a cuDF library-task provider
- `#1111 <https://github.com/beehive-lab/TornadoVM/pull/1111>`_: Feature/readme
- `#1103 <https://github.com/beehive-lab/TornadoVM/pull/1103>`_: [metal] Let a converted half be read back as a value, not only stored (untested: needs a macOS run)
- `#1094 <https://github.com/beehive-lab/TornadoVM/pull/1094>`_: [cuda] Support constant-index reads of an MMA accumulator fragment
- `#1102 <https://github.com/beehive-lab/TornadoVM/pull/1102>`_: [opencl] Let a converted half be stored and read back as a value
- `#1107 <https://github.com/beehive-lab/TornadoVM/pull/1107>`_: Make recover.bailout off by default
- `#1109 <https://github.com/beehive-lab/TornadoVM/pull/1109>`_: [test] Register four unittest classes that tornado-test never ran
- `#1101 <https://github.com/beehive-lab/TornadoVM/pull/1101>`_: [cuda] In-kernel reads of int32 MMA accumulator elements and byte-offset int8 fragment loads
- `#1108 <https://github.com/beehive-lab/TornadoVM/pull/1108>`_: [cuda] Compile FP8 tile arithmetic through FP32
- `#1099 <https://github.com/beehive-lab/TornadoVM/pull/1099>`_: [cuda] Reinterpret the bits a HalfFloat(short) carries, instead of converting them
- `#1106 <https://github.com/beehive-lab/TornadoVM/pull/1106>`_: [ci] Stop pull requests queueing behind each other on the self-hosted runners
- `#1093 <https://github.com/beehive-lab/TornadoVM/pull/1093>`_: [cuda] Include cuda_fp16.h for kernels whose only fp16 use is a shared half tile
- `#1091 <https://github.com/beehive-lab/TornadoVM/pull/1091>`_: Fix signed integer conversion of unsigned intermediates
- `#1083 <https://github.com/beehive-lab/TornadoVM/pull/1083>`_: [cuTile] Java CUDA Tile (cuTile) execution path to the CUDA backend as TileContext  API
- `#1086 <https://github.com/beehive-lab/TornadoVM/pull/1086>`_: Fix CUDA_ERROR_LAUNCH_OUT_OF_RESOURCES on register-heavy 1D kernels
- `#1085 <https://github.com/beehive-lab/TornadoVM/pull/1085>`_: Add a Method-based task API so kernels generated at run time can be used


TornadoVM 6.1.0
---------------
10/09/26

Improvements
~~~~~~~~~~~~

- `#1022 <https://github.com/beehive-lab/TornadoVM/pull/1022>`_: [cuda] Skip the per-launch kernel stack-frame upload when the device copy is unchanged (~2x on short task graphs)

Bug Fixes
~~~~~~~~~~~~

- `#1073 <https://github.com/beehive-lab/TornadoVM/pull/1073>`_: Accept OCLDecompressedReadFieldNode as an address base for FP16 OpenCL devices

Other Changes
~~~~~~~~~~~~

- `#1075 <https://github.com/beehive-lab/TornadoVM/pull/1075>`_: [cublaslt] Add factories for the RELU, GELU and RELU_BIAS epilogues
- `#1074 <https://github.com/beehive-lab/TornadoVM/pull/1074>`_: [cusparse] Expose alpha and beta on SpMV and SpMM
- `#1077 <https://github.com/beehive-lab/TornadoVM/pull/1077>`_: [cublas] Bind the scalar-output level-1 routines using device pointer mode
- `#1081 <https://github.com/beehive-lab/TornadoVM/pull/1081>`_: [cuda] Skip stream synchronisation when nothing has been enqueued since the last drain (3 per execution to 1)
- `#1076 <https://github.com/beehive-lab/TornadoVM/pull/1076>`_: [cublas] Bind cublasDgemm for FP64 matrix multiply
- `#1079 <https://github.com/beehive-lab/TornadoVM/pull/1079>`_: Batch the global loads of a shared-memory staging sequence in the CUDA backend
- `#1055 <https://github.com/beehive-lab/TornadoVM/pull/1055>`_: [curand] Add a cuRAND library-task provider for device-side random number generation
- `#1068 <https://github.com/beehive-lab/TornadoVM/pull/1068>`_: [cuda] Rank NVRTC candidates by version so an older toolkit cannot shadow a newer one
- `#1066 <https://github.com/beehive-lab/TornadoVM/pull/1066>`_: [cuda] Align native array payload to 32 bytes to restore coalesced access
- `#1072 <https://github.com/beehive-lab/TornadoVM/pull/1072>`_: [test] Say which profiler counter was zero instead of failing with a null reason


TornadoVM 6.0.0
---------------
02/09/26

Improvements
~~~~~~~~~~~~

- `#1018 <https://github.com/beehive-lab/TornadoVM/pull/1018>`_: Expand unit-test coverage for Java language corner cases and compiler restrictions
- `#980 <https://github.com/beehive-lab/TornadoVM/pull/980>`_: Add TornadoVM contributor Claude skill (OpenCL/CUDA/Metal)
- `#952 <https://github.com/beehive-lab/TornadoVM/pull/952>`_: [feat] CUDA backend: native FP8 conversion + FP8/BF16 tensor-core MMA and cp.async copies
- `#962 <https://github.com/beehive-lab/TornadoVM/pull/962>`_: Packed half2 support for the CUDA backend
- `#928 <https://github.com/beehive-lab/TornadoVM/pull/928>`_: Add FP8 (E4M3/E5M2) support for the CUDA backend + fix NaN/Infinity float constants
- `#934 <https://github.com/beehive-lab/TornadoVM/pull/934>`_: Auto-disable intra-plan concurrency on serial task graphs
- `#936 <https://github.com/beehive-lab/TornadoVM/pull/936>`_: Stage large H2D transfers through a pinned host buffer ring
- `#919 <https://github.com/beehive-lab/TornadoVM/pull/919>`_: [cuda] NVTX instrumentation for library tasks + cuSPARSE hybrid provider (SpMV/SpMM)
- `#912 <https://github.com/beehive-lab/TornadoVM/pull/912>`_: [cuda] CUTLASS hybrid-API provider: FP32/FP16 GEMM + fused bias/ReLU/GELU epilogues as library tasks
- `#888 <https://github.com/beehive-lab/TornadoVM/pull/888>`_: [hybrid] Hybrid API: native library tasks with cuDNN provider
- `#887 <https://github.com/beehive-lab/TornadoVM/pull/887>`_: [hybrid] Hybrid API: native library tasks with cuFFT provider
- `#850 <https://github.com/beehive-lab/TornadoVM/pull/850>`_: [Metal] Add hardware matrix units (\`simdgroup_float8x8\`) for fast gemms to M-silicon

Compatibility
~~~~~~~~~~~~

- `#894 <https://github.com/beehive-lab/TornadoVM/pull/894>`_:  Remove dependency to JVMCI for JDK27+ backwards compatiblity for JDKs 21-26 
- `#1017 <https://github.com/beehive-lab/TornadoVM/pull/1017>`_: Correct the hybrid-API documentation against the code on develop
- `#938 <https://github.com/beehive-lab/TornadoVM/pull/938>`_: [docs] Revision of the documentation page for v5.0.0
- `#925 <https://github.com/beehive-lab/TornadoVM/pull/925>`_: [ci] Fix release pipeline triggers, rename pipeline stages, skip redundant CI

Bug Fixes
~~~~~~~~~~~~

- `#1054 <https://github.com/beehive-lab/TornadoVM/pull/1054>`_: [hotfix] Emit a switch statement for the table and hash switch lowerings instead of nothing
- `#1035 <https://github.com/beehive-lab/TornadoVM/pull/1035>`_: [runtime] Allocate every output of a batched graph instead of reusing another object's buffer
- `#1012 <https://github.com/beehive-lab/TornadoVM/pull/1012>`_: [bugfix] cuSPARSE native library is never packaged, so the provider is dead on Linux/macOS
- `#1007 <https://github.com/beehive-lab/TornadoVM/pull/1007>`_: Fix develop build: TestAtomicRmw references the removed SPIRV and PTX backend types
- `#945 <https://github.com/beehive-lab/TornadoVM/pull/945>`_: [fix] Restore cutlass-jni build on GCC 15+ hosts (-Wtemplate-body)
- `#932 <https://github.com/beehive-lab/TornadoVM/pull/932>`_: Fix vmDeps path to dispatch KernelContext/WorkerGrid kernels
- `#910 <https://github.com/beehive-lab/TornadoVM/pull/910>`_: [cuda] Fix misleading NVRTC compilation errors: memoized FP16 header resolution + explanatory driver/toolkit diagnostics
- `#877 <https://github.com/beehive-lab/TornadoVM/pull/877>`_: [hotfix] Resolving unit-tests failure in CUDA backend
- `#903 <https://github.com/beehive-lab/TornadoVM/pull/903>`_: Fix for stride-16 swizzled FP16 shared-memory load and store that caused segfault in tests
- `#874 <https://github.com/beehive-lab/TornadoVM/pull/874>`_: [hotfix] Multiple fixes after enabling CUDA backend into develop
- `#886 <https://github.com/beehive-lab/TornadoVM/pull/886>`_: Fix batch processing with a remainder chunk under device buffer reuse
- `#882 <https://github.com/beehive-lab/TornadoVM/pull/882>`_: Fix repeated execution of batched plans

Other Changes
~~~~~~~~~~~~

- `#1060 <https://github.com/beehive-lab/TornadoVM/pull/1060>`_: docs: add class-level Javadoc to examples #35
- `#1058 <https://github.com/beehive-lab/TornadoVM/pull/1058>`_: Replace JNI with the Java FFM API in the backends and library tasks
- `#1056 <https://github.com/beehive-lab/TornadoVM/pull/1056>`_: [docs] Bring the hybrid API guide up to date with the providers and execution-plan options on master
- `#1010 <https://github.com/beehive-lab/TornadoVM/pull/1010>`_: Pass CUDA compiler flags to NVRTC, and add named compile profiles (default|fast|debug|repro)
- `#1048 <https://github.com/beehive-lab/TornadoVM/pull/1048>`_: [profiler] Count copy-out bytes even when the transfer produced no event to time
- `#1049 <https://github.com/beehive-lab/TornadoVM/pull/1049>`_: [runtime] Fix silent zero output when a prebuiltTask follows a JIT task in the same graph
- `#1052 <https://github.com/beehive-lab/TornadoVM/pull/1052>`_: [docs] Remove stale planning notes left at the repository root
- `#1050 <https://github.com/beehive-lab/TornadoVM/pull/1050>`_: [release] Fix Windows release-SDK build/validate failures: argnd MAX_PATH, and jdk22plus JVMCI vendoring
- `#1036 <https://github.com/beehive-lab/TornadoVM/pull/1036>`_: [api] TornadoExecutionPlan.transferToDevice(): ad-hoc copy-in without running a kernel to force it
- `#1038 <https://github.com/beehive-lab/TornadoVM/pull/1038>`_: [docs] Add a tornadovm-perf-campaign skill: profiling recipes, probe harness and optimisation-pattern catalogue
- `#1027 <https://github.com/beehive-lab/TornadoVM/pull/1027>`_: [runtime] Clear only the written prefix of each wait-list row between executions (1.57x on dependency-tracked decode)
- `#1040 <https://github.com/beehive-lab/TornadoVM/pull/1040>`_: [runtime] Dispatch interpreter bytecodes through a switch over named handlers
- `#1039 <https://github.com/beehive-lab/TornadoVM/pull/1039>`_: [runtime] Replace the per-backend instanceof chains with one native-array layout table
- `#1029 <https://github.com/beehive-lab/TornadoVM/pull/1029>`_: [runtime] Read non-terminal copy-outs asynchronously instead of blocking on each one (1.27x on an 8-output graph)
- `#1025 <https://github.com/beehive-lab/TornadoVM/pull/1025>`_: [cuda] Propagate CUDA driver failures to Java instead of only logging them
- `#1020 <https://github.com/beehive-lab/TornadoVM/pull/1020>`_: Add CUDA-samples-derived compute examples with measured results (GEMM, N-body, binomial options, FDTD stencil)
- `#1045 <https://github.com/beehive-lab/TornadoVM/pull/1045>`_: [build] Validate the BACKEND variable in the Makefile against the supported backends
- `#1043 <https://github.com/beehive-lab/TornadoVM/pull/1043>`_: Fix emitter miscompile of nested short-circuit booleans
- `#984 <https://github.com/beehive-lab/TornadoVM/pull/984>`_: Add warp-vote intrinsics (simdAny, simdAll, simdBallot) to KernelContext on the CUDA backend
- `#1016 <https://github.com/beehive-lab/TornadoVM/pull/1016>`_: Add KernelContext coverage for globalBarrier, cp.async byte copies and flash attention
- `#1013 <https://github.com/beehive-lab/TornadoVM/pull/1013>`_: [bugfix] KernelContext operations a backend cannot intrinsify silently compute wrong results
- `#1014 <https://github.com/beehive-lab/TornadoVM/pull/1014>`_: [bugfix] CUDA: getFloat32() on a swizzle-loaded half float fails to compile
- `#1015 <https://github.com/beehive-lab/TornadoVM/pull/1015>`_: [bugfix] Library tasks can allocate device memory inside a CUDA-graph capture region
- `#1019 <https://github.com/beehive-lab/TornadoVM/pull/1019>`_: Fix atomicAdd on local-memory arrays with a runtime-computed index (CUDA backend)
- `#1002 <https://github.com/beehive-lab/TornadoVM/pull/1002>`_: Allocate wait-event lists on demand
- `#1008 <https://github.com/beehive-lab/TornadoVM/pull/1008>`_: Cache compiled CUDA modules on disk (re-land of #1000, which never reached develop)
- `#991 <https://github.com/beehive-lab/TornadoVM/pull/991>`_: [cuda] Add atomicCAS, atomicExchange, atomicMin and atomicMax on local arrays to KernelContext
- `#1004 <https://github.com/beehive-lab/TornadoVM/pull/1004>`_: Size the bytecode buffer for the graph: many-task graphs silently produce wrong results
- `#997 <https://github.com/beehive-lab/TornadoVM/pull/997>`_: Take fewer map and monitor operations on the interpreter's per-object hot path
- `#999 <https://github.com/beehive-lab/TornadoVM/pull/999>`_: Emit variable declarations in a deterministic order
- `#996 <https://github.com/beehive-lab/TornadoVM/pull/996>`_: Fix consumeFromDevice silently reading a stale buffer when the named producer is not the previously executed graph
- `#978 <https://github.com/beehive-lab/TornadoVM/pull/978>`_: Remove FPGA support (build infra, codegen, API, docs)
- `#951 <https://github.com/beehive-lab/TornadoVM/pull/951>`_: Remove the SPIR-V backend
- `#872 <https://github.com/beehive-lab/TornadoVM/pull/872>`_: Remove PTX backend in favour of the newly added CUDA backend
- `#908 <https://github.com/beehive-lab/TornadoVM/pull/908>`_: [metal][fix] Fix inflated Metal backend profiling metrics (#905)
- `#994 <https://github.com/beehive-lab/TornadoVM/pull/994>`_: Fix packed FP16 (Half2) support on the OpenCL backend and add cross-backend test coverage
- `#958 <https://github.com/beehive-lab/TornadoVM/pull/958>`_: Extend TaskGraph task/libraryTask arity to 20 for hybrid API
- `#947 <https://github.com/beehive-lab/TornadoVM/pull/947>`_: Add tornado-fuzz: differential + sanitizer fuzz tester for the CUDA backend
- `#967 <https://github.com/beehive-lab/TornadoVM/pull/967>`_: [cuda] BFloat16Array: first-class bfloat16 native array + JIT conversions + cuBLAS/CUTLASS bf16 GEMM
- `#963 <https://github.com/beehive-lab/TornadoVM/pull/963>`_: [cuda] Saturate CUTLASS provider: SiLU/Sigmoid/Tanh/HardSwish epilogues + batched FP16 GEMM
- `#969 <https://github.com/beehive-lab/TornadoVM/pull/969>`_: [cuda] Fix HalfFloat codegen for inline new HalfFloat(computedExpr) writes
- `#921 <https://github.com/beehive-lab/TornadoVM/pull/921>`_: [fix] Windows support for the CUDA backend (build, runtime DLL resolution, correctness)
- `#923 <https://github.com/beehive-lab/TornadoVM/pull/923>`_: [cleanup] remove deprecated files 
- `#915 <https://github.com/beehive-lab/TornadoVM/pull/915>`_: [docs] Complete hybrid API guide (HYBRID_API_GUIDE.md): all providers, examples, flags, custom-provider walkthrough
- `#864 <https://github.com/beehive-lab/TornadoVM/pull/864>`_: Update level-zero library version to v1.18.1
- `#893 <https://github.com/beehive-lab/TornadoVM/pull/893>`_: Fix CUDA-backend build on develop (cuFFT broken merge + cudnn SDPA)
- `#901 <https://github.com/beehive-lab/TornadoVM/pull/901>`_: Feat/update logo
- `#800 <https://github.com/beehive-lab/TornadoVM/pull/800>`_: [JDK21] Support for CUDA streams for overlapping data transfers with TaskGraph execution
- `#852 <https://github.com/beehive-lab/TornadoVM/pull/852>`_: Revise README to include latest TornadoVM updates
- `#879 <https://github.com/beehive-lab/TornadoVM/pull/879>`_: [hybrid] Hybrid API: native library tasks with cuBLAS/cuBLASLt provider
- `#861 <https://github.com/beehive-lab/TornadoVM/pull/861>`_: [cuda] Add CUDA C backend via NVRTC to complement the PTX backend
- `#890 <https://github.com/beehive-lab/TornadoVM/pull/890>`_: [hotfix][PTX] Align compileTask exception handling with other backends to preserve original exception on bailout-disabled path
- `#884 <https://github.com/beehive-lab/TornadoVM/pull/884>`_: [OpenCL] Fix pointer-to-ulong conversions rejected by strict OpenCL compilers (Intel iGPUs)
- `#848 <https://github.com/beehive-lab/TornadoVM/pull/848>`_:   Replace heuristic brace-placement with structured control-flow recovery (OpenCL + Metal)
- `#870 <https://github.com/beehive-lab/TornadoVM/pull/870>`_: Fix nested persisted-object list on task-graph reuse and empty consume


TornadoVM 5.2.0-jdk21
---------------------
23/07/26

Improvements
~~~~~~~~~~~~

- `#962 <https://github.com/beehive-lab/TornadoVM/pull/962>`_: Packed half2 support for the CUDA backend
- `#952 <https://github.com/beehive-lab/TornadoVM/pull/952>`_: [feat] CUDA backend: native FP8 conversion + FP8/BF16 tensor-core MMA and cp.async copies

Other Changes
~~~~~~~~~~~~

- `#947 <https://github.com/beehive-lab/TornadoVM/pull/947>`_: Add tornado-fuzz: differential + sanitizer fuzz tester for the CUDA backend
- `#967 <https://github.com/beehive-lab/TornadoVM/pull/967>`_: [cuda] BFloat16Array: first-class bfloat16 native array + JIT conversions + cuBLAS/CUTLASS bf16 GEMM
- `#963 <https://github.com/beehive-lab/TornadoVM/pull/963>`_: [cuda] Saturate CUTLASS provider: SiLU/Sigmoid/Tanh/HardSwish epilogues + batched FP16 GEMM
- `#969 <https://github.com/beehive-lab/TornadoVM/pull/969>`_: [cuda] Fix HalfFloat codegen for inline new HalfFloat(computedExpr) writes
- `#958 <https://github.com/beehive-lab/TornadoVM/pull/958>`_: Extend TaskGraph task/libraryTask arity to 20 for hybrid API


TornadoVM 5.1.0-jdk21
---------------------
17/07/26

Improvements
~~~~~~~~~~~~

- `#929 <https://github.com/beehive-lab/TornadoVM/pull/929>`_: Add FP8 (E4M3/E5M2) support for the CUDA backend + fix NaN/Infinity float constants
- `#928 <https://github.com/beehive-lab/TornadoVM/pull/928>`_: Add FP8 (E4M3/E5M2) support for the CUDA backend + fix NaN/Infinity float constants
- `#934 <https://github.com/beehive-lab/TornadoVM/pull/934>`_: Auto-disable intra-plan concurrency on serial task graphs
- `#937 <https://github.com/beehive-lab/TornadoVM/pull/937>`_: Stage large H2D transfers through a pinned host buffer ring
- `#936 <https://github.com/beehive-lab/TornadoVM/pull/936>`_: Stage large H2D transfers through a pinned host buffer ring
- `#935 <https://github.com/beehive-lab/TornadoVM/pull/935>`_: Auto-disable intra-plan concurrency on serial task graphs
- `#919 <https://github.com/beehive-lab/TornadoVM/pull/919>`_: [cuda] NVTX instrumentation for library tasks + cuSPARSE hybrid provider (SpMV/SpMM)
- `#912 <https://github.com/beehive-lab/TornadoVM/pull/912>`_: [cuda] CUTLASS hybrid-API provider: FP32/FP16 GEMM + fused bias/ReLU/GELU epilogues as library tasks

Compatibility
~~~~~~~~~~~~

- `#938 <https://github.com/beehive-lab/TornadoVM/pull/938>`_: [docs] Revision of the documentation page for v5.0.0
- `#925 <https://github.com/beehive-lab/TornadoVM/pull/925>`_: [ci] Fix release pipeline triggers, rename pipeline stages, skip redundant CI

Bug Fixes
~~~~~~~~~~~~

- `#945 <https://github.com/beehive-lab/TornadoVM/pull/945>`_: [fix] Restore cutlass-jni build on GCC 15+ hosts (-Wtemplate-body)
- `#932 <https://github.com/beehive-lab/TornadoVM/pull/932>`_: Fix vmDeps path to dispatch KernelContext/WorkerGrid kernels
- `#933 <https://github.com/beehive-lab/TornadoVM/pull/933>`_: Fix vmDeps path to dispatch KernelContext/WorkerGrid kernels
- `#910 <https://github.com/beehive-lab/TornadoVM/pull/910>`_: [cuda] Fix misleading NVRTC compilation errors: memoized FP16 header resolution + explanatory driver/toolkit diagnostics

Other Changes
~~~~~~~~~~~~

- `#946 <https://github.com/beehive-lab/TornadoVM/pull/946>`_: [fix] Restore cutlass-jni build on GCC 15+ hosts (-Wtemplate-body)
- `#921 <https://github.com/beehive-lab/TornadoVM/pull/921>`_: [fix] Windows support for the CUDA backend (build, runtime DLL resolution, correctness)
- `#943 <https://github.com/beehive-lab/TornadoVM/pull/943>`_: Backport Cuda windows to jdk25
- `#944 <https://github.com/beehive-lab/TornadoVM/pull/944>`_: Backport Docs to jdk25
- `#927 <https://github.com/beehive-lab/TornadoVM/pull/927>`_: Backport Nvtx cusparse to jdk25
- `#926 <https://github.com/beehive-lab/TornadoVM/pull/926>`_: Back port Hybrid cutlass to jdk25
- `#916 <https://github.com/beehive-lab/TornadoVM/pull/916>`_: [docs] Complete hybrid API guide (HYBRID_API_GUIDE.md): all providers, examples, flags, custom-provider walkthrough
- `#923 <https://github.com/beehive-lab/TornadoVM/pull/923>`_: [cleanup] remove deprecated files 
- `#924 <https://github.com/beehive-lab/TornadoVM/pull/924>`_: [cleanup] remove deprecated files 
- `#911 <https://github.com/beehive-lab/TornadoVM/pull/911>`_: [cuda] Fix misleading NVRTC compile-error logging and drop the cuda_fp16.h include dependency
- `#915 <https://github.com/beehive-lab/TornadoVM/pull/915>`_: [docs] Complete hybrid API guide (HYBRID_API_GUIDE.md): all providers, examples, flags, custom-provider walkthrough


TornadoVM 5.0.0-jdk21
---------------------
09/07/26

Improvements
~~~~~~~~~~~~

- `#888 <https://github.com/beehive-lab/TornadoVM/pull/888>`_: [hybrid] Hybrid API: native library tasks with cuDNN provider
- `#887 <https://github.com/beehive-lab/TornadoVM/pull/887>`_: [hybrid] Hybrid API: native library tasks with cuFFT provider
- `#869 <https://github.com/beehive-lab/TornadoVM/pull/869>`_: [JDK25][PTX] Tensor Core MMA intrinsics for FP16 and INT8
- `#850 <https://github.com/beehive-lab/TornadoVM/pull/850>`_: [Metal] Add hardware matrix units (\`simdgroup_float8x8\`) for fast gemms to M-silicon
- `#867 <https://github.com/beehive-lab/TornadoVM/pull/867>`_: [PTX][CUDA] Tensor Core MMA intrinsics for FP16 and INT8
- `#854 <https://github.com/beehive-lab/TornadoVM/pull/854>`_: [PTX] Add atan2 and asin math intrinsics and software atan implementation
- `#843 <https://github.com/beehive-lab/TornadoVM/pull/843>`_: [jdk25] Add swizzled local memory accessors for FP16 and INT8 on the PTX backend
- `#841 <https://github.com/beehive-lab/TornadoVM/pull/841>`_: Add swizzled local memory accessors for FP16 and INT8 on the PTX backend

Compatibility
~~~~~~~~~~~~

- `#857 <https://github.com/beehive-lab/TornadoVM/pull/857>`_: [ci] Automate multi-platform SDK release pipeline (+ Ray-Tracer/Metal CI and launcher exit-code fix)

Bug Fixes
~~~~~~~~~~~~

- `#903 <https://github.com/beehive-lab/TornadoVM/pull/903>`_: Fix for stride-16 swizzled FP16 shared-memory load and store that caused segfault in tests
- `#874 <https://github.com/beehive-lab/TornadoVM/pull/874>`_: [hotfix] Multiple fixes after enabling CUDA backend into develop
- `#886 <https://github.com/beehive-lab/TornadoVM/pull/886>`_: Fix batch processing with a remainder chunk under device buffer reuse
- `#883 <https://github.com/beehive-lab/TornadoVM/pull/883>`_: Fix repeated execution of batched plans
- `#882 <https://github.com/beehive-lab/TornadoVM/pull/882>`_: Fix repeated execution of batched plans
- `#877 <https://github.com/beehive-lab/TornadoVM/pull/877>`_: [hotfix] Resolving unit-tests failure in CUDA backend
- `#856 <https://github.com/beehive-lab/TornadoVM/pull/856>`_: [fix] Handle ObjectStamp compatibility for vector types in OpenCL, Metal and SPIRV backends
- `#844 <https://github.com/beehive-lab/TornadoVM/pull/844>`_: [fix] NPE when calling HalfFloat.getFloat32() on a value read from a local HalfFloat[]
- `#838 <https://github.com/beehive-lab/TornadoVM/pull/838>`_: [fix] Honour compile-time local work size in SPIR-V Level Zero launcher

Other Changes
~~~~~~~~~~~~

- `#904 <https://github.com/beehive-lab/TornadoVM/pull/904>`_: Fix for stride-16 swizzled FP16 shared-memory load and store that caused segfault in tests
- `#893 <https://github.com/beehive-lab/TornadoVM/pull/893>`_: Fix CUDA-backend build on develop (cuFFT broken merge + cudnn SDPA)
- `#901 <https://github.com/beehive-lab/TornadoVM/pull/901>`_: Feat/update logo
- `#897 <https://github.com/beehive-lab/TornadoVM/pull/897>`_: [JDK25] Support for CUDA streams for overlapping data transfers with TaskGraph execution
- `#800 <https://github.com/beehive-lab/TornadoVM/pull/800>`_: [JDK21] Support for CUDA streams for overlapping data transfers with TaskGraph execution
- `#902 <https://github.com/beehive-lab/TornadoVM/pull/902>`_: Feat/update logo
- `#852 <https://github.com/beehive-lab/TornadoVM/pull/852>`_: Revise README to include latest TornadoVM updates
- `#900 <https://github.com/beehive-lab/TornadoVM/pull/900>`_: Backport Cuda fixes to jdk25
- `#892 <https://github.com/beehive-lab/TornadoVM/pull/892>`_: Fix batch processing with a remainder chunk under device buffer reuse
- `#896 <https://github.com/beehive-lab/TornadoVM/pull/896>`_: Backport Readme to jdk25
- `#898 <https://github.com/beehive-lab/TornadoVM/pull/898>`_: Backport Hybrid API to jdk25
- `#879 <https://github.com/beehive-lab/TornadoVM/pull/879>`_: [hybrid] Hybrid API: native library tasks with cuBLAS/cuBLASLt provider
- `#861 <https://github.com/beehive-lab/TornadoVM/pull/861>`_: [cuda] Add CUDA C backend via NVRTC to complement the PTX backend
- `#885 <https://github.com/beehive-lab/TornadoVM/pull/885>`_: [OpenCL] Fix pointer-to-ulong conversions rejected by strict OpenCL compilers (Intel iGPUs)
- `#891 <https://github.com/beehive-lab/TornadoVM/pull/891>`_: [hotfix][PTX] Align compileTask exception handling with other backends to preserve original exception on bailout-disabled path
- `#890 <https://github.com/beehive-lab/TornadoVM/pull/890>`_: [hotfix][PTX] Align compileTask exception handling with other backends to preserve original exception on bailout-disabled path
- `#881 <https://github.com/beehive-lab/TornadoVM/pull/881>`_: Port the CUDA backend (CUDA C / NVRTC) from develop to jdk25
- `#884 <https://github.com/beehive-lab/TornadoVM/pull/884>`_: [OpenCL] Fix pointer-to-ulong conversions rejected by strict OpenCL compilers (Intel iGPUs)
- `#848 <https://github.com/beehive-lab/TornadoVM/pull/848>`_:   Replace heuristic brace-placement with structured control-flow recovery (OpenCL + Metal)
- `#849 <https://github.com/beehive-lab/TornadoVM/pull/849>`_: [jdk25] Replace CFG block visitors with structured control-flow recovery (OpenCL + Metal)
- `#870 <https://github.com/beehive-lab/TornadoVM/pull/870>`_: Fix nested persisted-object list on task-graph reuse and empty consume
- `#880 <https://github.com/beehive-lab/TornadoVM/pull/880>`_: Backport Persist obj to jdk25
- `#876 <https://github.com/beehive-lab/TornadoVM/pull/876>`_: Metal mma tiled jdk25
- `#866 <https://github.com/beehive-lab/TornadoVM/pull/866>`_: Update level-zero library version to v1.18.1
- `#864 <https://github.com/beehive-lab/TornadoVM/pull/864>`_: Update level-zero library version to v1.18.1
- `#834 <https://github.com/beehive-lab/TornadoVM/pull/834>`_: Release 4.0.1-jdk25


TornadoVM 4.0.1-jdk21
---------------------
29/04/26

Compatibility
~~~~~~~~~~~~

- `#832 <https://github.com/beehive-lab/TornadoVM/pull/832>`_: Adopt jdk21 version suffix on develop and update release workflows 
- `#827 <https://github.com/beehive-lab/TornadoVM/pull/827>`_: Bump org.apache.logging.log4j:log4j-core from 2.25.3 to 2.25.4

Bug Fixes
~~~~~~~~~~~~

- `#831 <https://github.com/beehive-lab/TornadoVM/pull/831>`_: [fix] F16 miscompilation for Metal, PTX, SPIR-V backends with JDK 25
- `#830 <https://github.com/beehive-lab/TornadoVM/pull/830>`_: [fix] Fix F16 miscompilation in PTX and Metal backends
- `#829 <https://github.com/beehive-lab/TornadoVM/pull/829>`_: [fix] Backport jdk25 OCL plugin fixes: 64-bit address arithmetic, node insertion, and atomics

Other Changes
~~~~~~~~~~~~

- `#823 <https://github.com/beehive-lab/TornadoVM/pull/823>`_: Update SDKMAN! versions for backend options
- `#825 <https://github.com/beehive-lab/TornadoVM/pull/825>`_: [feat] Add workflow to automatically create mirroring PRs for JDK25
- `#824 <https://github.com/beehive-lab/TornadoVM/pull/824>`_: Update master


TornadoVM 4.0.0
---------------
02/04/26

Improvements
~~~~~~~~~~~~

- `#811 <https://github.com/beehive-lab/TornadoVM/pull/811>`_: Add support for CUDA Graphs to replay bytecodes to reduce dispatch overhead

Bug Fixes
~~~~~~~~~~~~

- `#817 <https://github.com/beehive-lab/TornadoVM/pull/817>`_: [hotfix] Fix double-deletion of PiNode when multiple OffsetAddressNodes share the same PiNode

Other Changes
~~~~~~~~~~~~

- `#813 <https://github.com/beehive-lab/TornadoVM/pull/813>`_: Add SIMD Shuffle/Reduction Support to PTX Backend    
- `#814 <https://github.com/beehive-lab/TornadoVM/pull/814>`_: [docs] Update readme to inlcude metal
- `#819 <https://github.com/beehive-lab/TornadoVM/pull/819>`_: Sync master with develop
- `#818 <https://github.com/beehive-lab/TornadoVM/pull/818>`_: [fix] Make cmake to always set CMAKE_OSX_SYSROOT explicitly, making i…
- `#796 <https://github.com/beehive-lab/TornadoVM/pull/796>`_: [JDK21] Add \`Apple Metal\` backend  to run natively on Apple Silicon
- `#808 <https://github.com/beehive-lab/TornadoVM/pull/808>`_: Add TornadoVM developer skill (build, test, debug, Java 21+ idioms) for Claude
- `#806 <https://github.com/beehive-lab/TornadoVM/pull/806>`_: Release 3.0.0-jdk25
- `#807 <https://github.com/beehive-lab/TornadoVM/pull/807>`_: Post release minor fixes for mvn deploy and readme budges 


TornadoVM 3.0.0
---------------
24/02/26

Improvements
~~~~~~~~~~~~

- `#790 <https://github.com/beehive-lab/TornadoVM/pull/790>`_: [feat] Move --intellijinit from CLI to developer-only Makefile target with dynamic backend selection

Compatibility
~~~~~~~~~~~~

- `#804 <https://github.com/beehive-lab/TornadoVM/pull/804>`_: Refactor GH actions to split JDK21 and JDK25 testing, packaging and deployment 
- `#777 <https://github.com/beehive-lab/TornadoVM/pull/777>`_: Bump org.apache.logging.log4j:log4j-core from 2.17.1 to 2.25.3
- `#775 <https://github.com/beehive-lab/TornadoVM/pull/775>`_: [docs] Revise TornadoVM installation instructions
- `#776 <https://github.com/beehive-lab/TornadoVM/pull/776>`_: [feat] Add new action to push default tornadovm version

Bug Fixes
~~~~~~~~~~~~

- `#785 <https://github.com/beehive-lab/TornadoVM/pull/785>`_: [fix] Added scripts in dist directory to resolve issue with intellijinit

Other Changes
~~~~~~~~~~~~

- `#803 <https://github.com/beehive-lab/TornadoVM/pull/803>`_: Whitelist \`TestInheritedFields\` for non-OpenCL backends
- `#802 <https://github.com/beehive-lab/TornadoVM/pull/802>`_: [fix] Handle Windows CRLF line endings in virtual device tests and native tests & Update Makefile.mak
- `#801 <https://github.com/beehive-lab/TornadoVM/pull/801>`_: Add GitHub workflows for JDK 25 build, deployment, and release prepar…
- `#799 <https://github.com/beehive-lab/TornadoVM/pull/799>`_: Add JDK 25.0.2 release automation workflows
- `#787 <https://github.com/beehive-lab/TornadoVM/pull/787>`_: [refactor] Prepare compiler and API infrastructure for Jdk25 migration 
- `#781 <https://github.com/beehive-lab/TornadoVM/pull/781>`_: Fix OCLFieldBuffer to include inherited instance fields


TornadoVM 2.2.0
---------------
17/12/25

Improvements
~~~~~~~~~~~~

- `#765 <https://github.com/beehive-lab/TornadoVM/pull/765>`_: Add cross-platform SDK compatibility checks and fix launcher issues
- `#713 <https://github.com/beehive-lab/TornadoVM/pull/713>`_: [ptx] Support for CUDA JIT compiler flags

Compatibility
~~~~~~~~~~~~

- `#764 <https://github.com/beehive-lab/TornadoVM/pull/764>`_: [cicd] Prevent workflows from running on forks

Other Changes
~~~~~~~~~~~~

- `#773 <https://github.com/beehive-lab/TornadoVM/pull/773>`_: [build] Replace TORNADO_SDK with TORNADOVM_HOME 
- `#772 <https://github.com/beehive-lab/TornadoVM/pull/772>`_: [docs] Refactor license table in README.md for clarity and conciseness
- `#771 <https://github.com/beehive-lab/TornadoVM/pull/771>`_: [CI] Publish archives to sdkman action
- `#769 <https://github.com/beehive-lab/TornadoVM/pull/769>`_: Update README.md for TornadoVM version 2.1.0 for SDKs


TornadoVM 2.1.0
---------------
09/12/25

Improvements
~~~~~~~~~~~~

- `#754 <https://github.com/beehive-lab/TornadoVM/pull/754>`_: Support to express Q8_0 tensors as Tornado ByteArray

Compatibility
~~~~~~~~~~~~

- `#756 <https://github.com/beehive-lab/TornadoVM/pull/756>`_: [CI] Add night workflow to build and test all supported JDKs (Zulu, OpenJDK, GraalVM, Corretto, Mandrel etc) on Linux x64 runner
- `#755 <https://github.com/beehive-lab/TornadoVM/pull/755>`_: [docs] Refining README and simplifying instructions

Bug Fixes
~~~~~~~~~~~~

- `#753 <https://github.com/beehive-lab/TornadoVM/pull/753>`_: [hotfix] Fix Conversion Error from FP16 to FP32

Other Changes
~~~~~~~~~~~~

- `#752 <https://github.com/beehive-lab/TornadoVM/pull/752>`_: Update POM files: bump parent version to \`2.0.1-dev\` across all modules
- `#758 <https://github.com/beehive-lab/TornadoVM/pull/758>`_: [CI] Pre and post release workflows to automate release deployments


TornadoVM 2.0.0
---------------
02/12/25

Improvements
~~~~~~~~~~~~

- `#722 <https://github.com/beehive-lab/TornadoVM/pull/722>`_: Simplify running tornadovm with a Java argfile.
- `#732 <https://github.com/beehive-lab/TornadoVM/pull/732>`_: [types] Support for GPU-native Int8 types for PTX and OpenCL.
- `#736 <https://github.com/beehive-lab/TornadoVM/pull/736>`_: Implement support for compressed oops (coops).
- `#738 <https://github.com/beehive-lab/TornadoVM/pull/738>`_: [feat] Update TornadoVM to be packaged as SDK across multiple platforms.
- `#739 <https://github.com/beehive-lab/TornadoVM/pull/739>`_: [feat] Zero-copy TornadoNativeArray type instances with shallow memory segments.
- `#740 <https://github.com/beehive-lab/TornadoVM/pull/740>`_: Add support for byte and half-float arrays in local memory across all backends.
- `#748 <https://github.com/beehive-lab/TornadoVM/pull/748>`_: Support FP32 to FP16 conversion across all backends.


Compatibility
~~~~~~~~~~~~

- `#704 <https://github.com/beehive-lab/TornadoVM/pull/704>`_: Bump org.apache.commons:commons-lang3 from 3.12.0 to 3.18.0 in tornado-benchmark.
- `#709 <https://github.com/beehive-lab/TornadoVM/pull/709>`_: Fix Python dependency installation issues in installer.
- `#717 <https://github.com/beehive-lab/TornadoVM/pull/717>`_: [feat] Added streamlit python dependency for compatibility with TornadoViz.

Bug Fixes
~~~~~~~~~~~~

- `#705 <https://github.com/beehive-lab/TornadoVM/pull/705>`_: [fix] Support for ShortCircuits in OpenCL and PTX.
- `#706 <https://github.com/beehive-lab/TornadoVM/pull/706>`_: [fix] Codegen support for IntegerBelowNode & Fix of closing bracket in OpenCL.
- `#712 <https://github.com/beehive-lab/TornadoVM/pull/712>`_: [fix] Fix for Loop Partial Unroll Phase.
- `#714 <https://github.com/beehive-lab/TornadoVM/pull/714>`_: [fix] The differences CUDA 13 introduced to CUDA API cuCtxCreate.
- `#721 <https://github.com/beehive-lab/TornadoVM/pull/721>`_: [fix] Integer overflow in TornadoNativeArray implementations that caused IllegalArgumentException when allocating large arrays.
- `#723 <https://github.com/beehive-lab/TornadoVM/pull/723>`_: [fix] Prevent NullPointerException when trying to dump bytecodes during warm-up.
- `#746 <https://github.com/beehive-lab/TornadoVM/pull/746>`_: [fix] Remove @ prefix from inline Truffle export flags.

Refactors & Infrastructure
~~~~~~~~~~~~~~~~~~~~~~~~~~

- `#703 <https://github.com/beehive-lab/TornadoVM/pull/703>`_: Updated build instructions for using a single thread for maven.
- `#708 <https://github.com/beehive-lab/TornadoVM/pull/708>`_: [test] Mark unsupported tests for SPIRV.
- `#711 <https://github.com/beehive-lab/TornadoVM/pull/711>`_: Add mvn test configuration to ease unit-testing when porting TornadoVM to third-party projects.
- `#716 <https://github.com/beehive-lab/TornadoVM/pull/716>`_: [build-infra] Add missing checksums and script to generate checksum files for TornadoVM Maven artifacts.
- `#720 <https://github.com/beehive-lab/TornadoVM/pull/720>`_: Increase default memory size on device.
- `#725 <https://github.com/beehive-lab/TornadoVM/pull/725>`_: [refactor] Move Dynamic Reconfiguration to research features
- `#730 <https://github.com/beehive-lab/TornadoVM/pull/730>`_: [build] Revamp build infrastructure by adding Maven wrapper mvnw.
- `#733 <https://github.com/beehive-lab/TornadoVM/pull/733>`_: Move argfile generation to python from bash.
- `#742 <https://github.com/beehive-lab/TornadoVM/pull/742>`_: [CI] Migrate build & test workflows (OpenCL, PTX, SPIR-V) to GitHub Actions for Linux (x64) and macOs(arm64).
- `#737 <https://github.com/beehive-lab/TornadoVM/pull/737>`_: [tests] Marked Quantization Tests as whitelisted due to NVIDIA driver issues.
- `#743 <https://github.com/beehive-lab/TornadoVM/pull/743>`_: [build] Use shared export‑list files instead of verbose inline --add-exports in pom.xml.
- `#744 <https://github.com/beehive-lab/TornadoVM/pull/744>`_: Add licences in pom files - prep work for migrating release to maven central.
- `#745 <https://github.com/beehive-lab/TornadoVM/pull/745>`_: [deploy] Add release profile in maven to prepare maven central release.
- `#747 <https://github.com/beehive-lab/TornadoVM/pull/747>`_: [CI] Add deploy-maven-central workflow for deploying artifacts to Maven central.
- `#749 <https://github.com/beehive-lab/TornadoVM/pull/749>`_: [CI] Add GPG key configuration and Maven settings to deploy-maven-central.


TornadoVM 1.1.1
---------------
07/07/25

Improvements
~~~~~~~~~~~~

- `#657 <https://github.com/beehive-lab/TornadoVM/pull/657>`_: Optimize to reuse the allocated buffers for batch processing.
- `#659 <https://github.com/beehive-lab/TornadoVM/pull/659>`_: Fixed object state to be the one from the last executed TaskGraph.
- `#660 <https://github.com/beehive-lab/TornadoVM/pull/660>`_: New ``PERSIST`` bytecode to improve object lifecycle tracking.
- `#661 <https://github.com/beehive-lab/TornadoVM/pull/661>`_: Saving the TornadoVM Bytecodes in a log file.
- `#660 <https://github.com/beehive-lab/TornadoVM/pull/669>`_: Distinguish the data transfer mode when logging the execution of the ``TRANSFER_TO_DEVICE_ONCE`` Bytecode.
- `#667 <https://github.com/beehive-lab/TornadoVM/pull/667>`_: Update documentation of the TornadoVM flags.
- `#670 <https://github.com/beehive-lab/TornadoVM/pull/670>`_: Refactoring of the ``Matrix4x4Float`` type.
- `#674 <https://github.com/beehive-lab/TornadoVM/pull/674>`_: Updated project links in ``README``.
- `#675 <https://github.com/beehive-lab/TornadoVM/pull/675>`_: Avoid rescheduling ``IfNodes`` used for loop-bound evaluation.
- `#676 <https://github.com/beehive-lab/TornadoVM/pull/676>`_: Added unit-tests for Transformer Compute Kernels.
- `#679 <https://github.com/beehive-lab/TornadoVM/pull/679>`_: Added Matrix-Vector Row-Major compute example.
- `#683 <https://github.com/beehive-lab/TornadoVM/pull/683>`_: Mark flash attention unittest unsupported for SPIR-V.
- `#684 <https://github.com/beehive-lab/TornadoVM/pull/684>`_: Performance improvements for processing with Dynamic Reconfiguration.
- `#685 <https://github.com/beehive-lab/TornadoVM/pull/685>`_: Dynamic reconfiguration refactored.
- `#686 <https://github.com/beehive-lab/TornadoVM/pull/686>`_: New API Functions for warmup.
- `#693 <https://github.com/beehive-lab/TornadoVM/pull/693>`_: Disabling fast math to support FMA in PTX.
- `#695 <https://github.com/beehive-lab/TornadoVM/pull/695>`_: Update ``tornadovm-installer`` script to be interactive.
- `#696 <https://github.com/beehive-lab/TornadoVM/pull/696>`_:  Increase sizes for auxiliary data structures related with the number of Tasks in a TaskGraph.
- `#697 <https://github.com/beehive-lab/TornadoVM/pull/697>`_: Added auto-deps mode in ``tornadovm-installer`` and restored backend and jdk console arguments.
- `#698 <https://github.com/beehive-lab/TornadoVM/pull/698>`_: Update tornadovm-installer changes in README.


Compatibility
~~~~~~~~~~~~
- `#668 <https://github.com/beehive-lab/TornadoVM/pull/668>`_: Updated build instructions for RISC-V systems.


Bug Fixes
~~~~~~~~~~~~

- `#664 <https://github.com/beehive-lab/TornadoVM/pull/664>`_:  Fix kernel name in PTX with sanitizer check.
- `#666 <https://github.com/beehive-lab/TornadoVM/pull/666>`_: Fix GridScheduler for execution plans that have multiple TaskGraphs.
- `#671 <https://github.com/beehive-lab/TornadoVM/pull/671>`_: Fix ANSI espace characters for logging TornadoVM Bytecodes.
- `#677 <https://github.com/beehive-lab/TornadoVM/pull/677>`_: Fix 1.0/sqrt(x) replacement with native rsqrt(x) function.
- `#678 <https://github.com/beehive-lab/TornadoVM/pull/678>`_: Fix profiling on macOS systems, regarding accessing UPS metrics.
- `#681 <https://github.com/beehive-lab/TornadoVM/pull/681>`_: Fix closing bracket for flash attention.
- `#688 <https://github.com/beehive-lab/TornadoVM/pull/688>`_: Fix state after warmup phase.

TornadoVM 1.1.0
---------------
31/03/25

Improvements
~~~~~~~~~~~~

- `#620 <https://github.com/beehive-lab/TornadoVM/pull/620>`_: Support of computation with mixed precision ``FP16`` to  ``FP32`` for matrix operations.
- `#622 <https://github.com/beehive-lab/TornadoVM/pull/622>`_: New API to allow buffer mapping between two different buffers on the hardware accelerator.
- `#624 <https://github.com/beehive-lab/TornadoVM/pull/624>`_: Enhanced TornadoVM profiler with correct information for the ``UNDER_DEMAND`` transfer to host data.
- `#627 <https://github.com/beehive-lab/TornadoVM/pull/627>`_: New feature to persist data on the hardware accelerator, and consume data already allocated on the hardware accelerator.
- `#630 <https://github.com/beehive-lab/TornadoVM/pull/630>`_: Support for atomics using the kernel API for OpenCL and PTX backends.
- `#636 <https://github.com/beehive-lab/TornadoVM/pull/636>`_: TornadoVM bytecode logging improved.
- `#642 <https://github.com/beehive-lab/TornadoVM/pull/642>`_: Math functions extended: ``acosh`` and ``asinh`` supported for OpenCL and SPIR-V.
- `#645 <https://github.com/beehive-lab/TornadoVM/pull/645>`_: Memory deallocations improved. Action by default when closing the ``TornadoExecutionPlan`` resource.


Compatibility
~~~~~~~~~~~~

- `#625 <https://github.com/beehive-lab/TornadoVM/pull/625>`_: Documentation to build on RISC-V updated.
- `#632 <https://github.com/beehive-lab/TornadoVM/pull/632>`_: Add maven build with Single thread.
- `#633 <https://github.com/beehive-lab/TornadoVM/pull/633>`_: Add tests for running multiple task graphs with different grid schedulers.
- `#638 <https://github.com/beehive-lab/TornadoVM/pull/638>`_: Add tests to check force copy in buffers and persist buffers on the hardware accelerator.
- `#640 <https://github.com/beehive-lab/TornadoVM/pull/640>`_: Rename XPUFuffer to FieldBuffer for all backends.
- `#649 <https://github.com/beehive-lab/TornadoVM/pull/649>`_: Update the fast mode to live mode for testing.
- `#654 <https://github.com/beehive-lab/TornadoVM/pull/654>`_: Add loop condition test in white list.


Bug Fixes
~~~~~~~~~~~~

- `#626 <https://github.com/beehive-lab/TornadoVM/pull/626>`_: Fix data accessors when using the ``UNDER_DEMAND`` transfer to host innovation from the task-graph.
- `#628 <https://github.com/beehive-lab/TornadoVM/pull/628>`_: Device filtering API fixed to use device type and device names.
- `#635 <https://github.com/beehive-lab/TornadoVM/pull/635>`_: Update nodes for local memory to be subtype of ``ValueNode`` instead of ``ConstantNode`` in the TornadoVM IR.
- `#639 <https://github.com/beehive-lab/TornadoVM/pull/639>`_: Fix subgraph execution when combining with the ``GridScheduler``.
- `#644 <https://github.com/beehive-lab/TornadoVM/pull/644>`_: Fix TornadoVM execution frame setter.
- `#646 <https://github.com/beehive-lab/TornadoVM/pull/646>`_: Fix shared memory buffers across task-graphs when no new allocation is present as new parameters for the following task-graphs.
- `#647 <https://github.com/beehive-lab/TornadoVM/pull/647>`_: Fix ``UNDER_DEMAND`` invocation for the batch processor mode and read-write arrays.
- `#651 <https://github.com/beehive-lab/TornadoVM/pull/651>`_: Fix memory mapping regions for the PTX Backend.
- `#653 <https://github.com/beehive-lab/TornadoVM/pull/653>`_: Object repetition with shared buffers on ``ON_DEVICE`` bytecodes.


TornadoVM 1.0.10
---------------
31/01/25

Improvements
~~~~~~~~~~~~

- `#608 <https://github.com/beehive-lab/TornadoVM/pull/608>`_: Selective execution with multiple SPIR-V runtimes (either OpenCL, Intel Level Zero, or both) to unlock execution on RISC-V systems.
- `#611 <https://github.com/beehive-lab/TornadoVM/pull/611>`_: Support of ``HalfFloat`` for Matrix Types (``FP16`` -> ``FP16``).

Compatibility
~~~~~~~~~~~~

- `#607 <https://github.com/beehive-lab/TornadoVM/pull/607>`_: WSL installation and configuration updated for WSL Ubuntu 24 LTS and Windows 11.
- `#609 <https://github.com/beehive-lab/TornadoVM/pull/609>`_: Documentation and patch for RISC-V64 updated.
- `#610 <https://github.com/beehive-lab/TornadoVM/pull/610>`_: Maven dependency updated
- `#612 <https://github.com/beehive-lab/TornadoVM/pull/612>`_: Re-enable colours in maven builds on Linux.

Bug Fixes
~~~~~~~~~~~~

- `#606 <https://github.com/beehive-lab/TornadoVM/pull/606>`_: Fix data sizes in benchmark suite.
- `#613 <https://github.com/beehive-lab/TornadoVM/pull/613>`_: Fix code formatter.
- `#614 <https://github.com/beehive-lab/TornadoVM/pull/614>`_: Fix flags for the benchmark pipeline in Jenkins.
- `#615 <https://github.com/beehive-lab/TornadoVM/pull/615>`_: Fix code style based on the formatter.
- `#616 <https://github.com/beehive-lab/TornadoVM/pull/616>`_: Fix atomics for the Kernel API and the OpenCL backend.


TornadoVM 1.0.9
---------------
20th December 2024

Improvements
~~~~~~~~~~~~

- `#573 <https://github.com/beehive-lab/TornadoVM/pull/573>`_: Enhanced output of unit-tests with a summary  of pass-rates and fail-rates.
- `#576 <https://github.com/beehive-lab/TornadoVM/pull/576>`_: Extended support for 3D matrices.
- `#580 <https://github.com/beehive-lab/TornadoVM/pull/580>`_: Extended debug information for execution plans.
- `#584 <https://github.com/beehive-lab/TornadoVM/pull/584>`_: Added helper menu for the ``tornado`` launcher script when no arguments are passed.
- `#589 <https://github.com/beehive-lab/TornadoVM/pull/589>`_: Enable partial loop unrolling for all backends.
- `#594 <https://github.com/beehive-lab/TornadoVM/pull/594>`_: Added RISC-V 64 CPU port support to run OpenCL with vector instructions RVV 1.0 (using the Codeplay OCK Toolkit).
- `#598 <https://github.com/beehive-lab/TornadoVM/pull/598>`_: OpenCL low-level buffers tagged as read, write and read/write based on the data dependency analysis.
- `#601 <https://github.com/beehive-lab/TornadoVM/pull/601>`_: Feature to select an immutable task graph to execute from a multi-task graph execution plan.


Compatibility
~~~~~~~~~~~~~

- `#570 <https://github.com/beehive-lab/TornadoVM/pull/570>`_:  Extended timeout for all suite of unit-tests.
- `#579 <https://github.com/beehive-lab/TornadoVM/pull/579>`_: Removed legacy JDK 8 and JDK11 build options from the TornadoVM installer.
- `#582 <https://github.com/beehive-lab/TornadoVM/pull/582>`_: Restored tornado runner scripts for IntellIJ.
- `#583 <https://github.com/beehive-lab/TornadoVM/pull/583>`_: Automatic generation of IDE IntelliJ configuration runner files from the TornadoVM command.
- `#597 <https://github.com/beehive-lab/TornadoVM/pull/597>`_: Updated white-list of unit-test and checkstyle improved.


Bug Fixes
~~~~~~~~~

- `#571 <https://github.com/beehive-lab/TornadoVM/pull/571>`_: Fix issues with bracket closing for if/loops conditions.
- `#572 <https://github.com/beehive-lab/TornadoVM/pull/572>`_: Fix for printing default execution plans (execution plans with default parameters).
- `#575 <https://github.com/beehive-lab/TornadoVM/pull/575>`_: Fix the Level Zero version used for building the SPIR-V backend.
- `#577 <https://github.com/beehive-lab/TornadoVM/pull/577>`_: Fix checkstyle.
- `#587 <https://github.com/beehive-lab/TornadoVM/pull/587>`_: Fix thread scheduler for new NVIDIA Drivers.
- `#592 <https://github.com/beehive-lab/TornadoVM/pull/592>`_: Fix ``Float.POSITIVE_INFINITY`` and ``Float.NEGATIVE_INFINITIVE`` constants for the OpenCL, CUDA and SPIR-V backends.
- `#596 <https://github.com/beehive-lab/TornadoVM/pull/596>`_: Fix extra closing bracket during the code-generation for the FPGAs.
- Remove the intermediate CUDA pinned memory regions in the JNI code: `link <https://github.com/beehive-lab/TornadoVM/commit/9c3f8ce7eb917f30788710b390c07a072ecc49fb>`_
- Fix bitwise negation operations for the PTX backend:  `link <https://github.com/beehive-lab/TornadoVM/commit/0db1cd3e7fd90accd737ca2bfd6d2450c40f3713>`_
- ``GetBackendImpl::getAllDevices`` thread-safe: `link <https://github.com/beehive-lab/TornadoVM/commit/0d4425264ffe0633ea79c8aba91233591059d3fd>`_
- Check size elements for memory segments: `link <https://github.com/beehive-lab/TornadoVM/commit/4360385156236bb2397debeea65fedea349c6bca>`_.


TornadoVM 1.0.8
---------------
30th September 2024

Improvements
~~~~~~~~~~~~

- `#565 <https://github.com/beehive-lab/TornadoVM/pull/565>`_: New API call in the Execution Plan to log/trace the executed configuration plans.
- `#563 <https://github.com/beehive-lab/TornadoVM/pull/563>`_: Expand the TornadoVM profiler with Level Zero Sysman Energy Metrics.
- `#559 <https://github.com/beehive-lab/TornadoVM/pull/559>`_: Refactoring Power Metric handlers for PTX and OpenCL.
- `#548 <https://github.com/beehive-lab/TornadoVM/pull/548>`_: Benchmarking improvements.
- `#549 <https://github.com/beehive-lab/TornadoVM/pull/549>`_: Prebuilt API tests added using multiple backend-setup.
- Add internal tests for monitoring memory management `(link) <https://github.com/beehive-lab/TornadoVM/commit/0644225a641bd859372743b59d46c6c9a4613337>`_.

Compatibility
~~~~~~~~~~~~~
- `#561 <https://github.com/beehive-lab/TornadoVM/pull/561>`_: Build for OSx 14.6 and OSx 15 fixed.

Bug Fixes
~~~~~~~~~

- `#564 <https://github.com/beehive-lab/TornadoVM/pull/564>`_: Jenkins configuration fixed to run KFusion per backend.
- `#562 <https://github.com/beehive-lab/TornadoVM/pull/562>`_: Warmup action from the Execution Plan fixed to run with correct internal IDs.
- `#557 <https://github.com/beehive-lab/TornadoVM/pull/557>`_: Shared Execution Plans Context fixed.
- `#553 <https://github.com/beehive-lab/TornadoVM/pull/553>`_: OpenCL compiler flags for Intel Integrated GPUs fixed.
- `#552 <https://github.com/beehive-lab/TornadoVM/pull/552>`_: Fixed runtime to select any device among multiple SPIR-V devices.
- Fixed zero extend arithmetic operations: `link <https://github.com/beehive-lab/TornadoVM/commit/ea7b60263072ba0299da205cb920d0c68b3d1749>`_


TornadoVM 1.0.7
----------------
30th August 2024

Improvements
~~~~~~~~~~~~

- `#468 <https://github.com/beehive-lab/TornadoVM/pull/468>`_: Cleanup Abstract Metadata Class.
- `#473 <https://github.com/beehive-lab/TornadoVM/pull/473>`_: Add maven plugin to build TornadoVM source for the releases.
- `#474 <https://github.com/beehive-lab/TornadoVM/pull/474>`_: Refactor <X>TornadoDevice to place common methods in the ``TornadoXPUInterface``.
- `#482 <https://github.com/beehive-lab/TornadoVM/pull/482>`_: Help messages improved when an out-of-memory exception is raised.
- `#484 <https://github.com/beehive-lab/TornadoVM/pull/484>`_: Double-type for the trigonometric functions added in the ``TornadoMath`` class.
- `#487 <https://github.com/beehive-lab/TornadoVM/pull/487>`_: Prebuilt API simplified.
- `#494 <https://github.com/beehive-lab/TornadoVM/pull/494>`_: Add test to trigger unsupported features related to direct use of Memory Segments.
- `#509 <https://github.com/beehive-lab/TornadoVM/pull/509>`_: Add a quick pass configuration to skip the heavy tests during active development.
- `#532 <https://github.com/beehive-lab/TornadoVM/pull/532>`_: Improve thread scheduler to support RISC-V Accelerators from Codeplay.
- `#533 <https://github.com/beehive-lab/TornadoVM/pull/533>`_: Support for scalar values to be passed via lambda expressions as tasks.
- `#538 <https://github.com/beehive-lab/TornadoVM/pull/538>`_: ``README`` file updated.
- `#539 <https://github.com/beehive-lab/TornadoVM/pull/539>`_: Refactor core classes and add new API methods to pass compilation flags to the low-level driver compilers (OpenCL, PTX and Level Zero).
- `#542 <https://github.com/beehive-lab/TornadoVM/pull/542>`_: Tagged LevelZero JNI and Beehive Toolkit dependencies added in the build and installer.

Compatibility
~~~~~~~~~~~~~

- `#465 <https://github.com/beehive-lab/TornadoVM/pull/465>`_: Support for JDK 22 and GraalVM 24.0.2.
- `#486 <https://github.com/beehive-lab/TornadoVM/pull/486>`_: Temurin for Windows added in the list of supported JDKs.
- `#525 <https://github.com/beehive-lab/TornadoVM/pull/525>`_: Revert usage of String Templates in preparation for JDK 23.
- `#527 <https://github.com/beehive-lab/TornadoVM/pull/527>`_: SPIR-V version parameter added. TornadoVM may run previous SPIR-V versions (e.g., ComputeAorta from Codeplay).
- `#513 <https://github.com/beehive-lab/TornadoVM/pull/531>`_: LevelZero JNI Library updated to v0.1.4.

Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#470 <https://github.com/beehive-lab/TornadoVM/pull/470>`_: README documentation fixed.
- `#478 <https://github.com/beehive-lab/TornadoVM/pull/478>`_: Fix the test names that are present in the white list.
- `#488 <https://github.com/beehive-lab/TornadoVM/pull/488>`_: FP64 Kind for radian operations and the PTX backend fixed.
- `#493 <https://github.com/beehive-lab/TornadoVM/pull/493>`_: Tests Whitelist for PTX backend fixed.
- `#502 <https://github.com/beehive-lab/TornadoVM/pull/502>`_: Fix barrier type in the documentation regarding programmability of reductions.
- `#514 <https://github.com/beehive-lab/TornadoVM/pull/514>`_: Installer script fixed.
- `#540 <https://github.com/beehive-lab/TornadoVM/pull/540>`_: Fix  issue with clean-up execution IDs function.
- `#541 <https://github.com/beehive-lab/TornadoVM/pull/541>`_: Fix Data Accessors for the prebuilt API.
- `#543 <https://github.com/beehive-lab/TornadoVM/pull/543>`_: Fix checkstyle condition and FP16 error message improved.



TornadoVM 1.0.6
----------------
27th June 2024

Improvements
~~~~~~~~~~~~~~~~~~

- `#442 <https://github.com/beehive-lab/TornadoVM/pull/442>`_: Support for multiple SPIR-V device versions (>= 1.2).
- `#444 <https://github.com/beehive-lab/TornadoVM/pull/444>`_: Enabling automatic device memory clean-up after each run from the execution plan.
- `#448 <https://github.com/beehive-lab/TornadoVM/pull/448>`_: API extension to query device memory consumption at the TaskGraph granularity.
- `#451 <https://github.com/beehive-lab/TornadoVM/pull/451>`_: Option to select the default SPIR-V runtime.
- `#455 <https://github.com/beehive-lab/TornadoVM/pull/455>`_: Refactoring the API and documentation updated.
- `#460 <https://github.com/beehive-lab/TornadoVM/pull/460>`_: Refactoring all examples to use try-with-resources execution plans by default.
- `#462 <https://github.com/beehive-lab/TornadoVM/pull/462>`_: Support for copy array references from private to private memory on the hardware accelerator.


Compatibility
~~~~~~~~~~~~~~~~~~

- `#438 <https://github.com/beehive-lab/TornadoVM/pull/438>`_: No writes for intermediate files to avoid permissions issues with Jenkins.
- `#440 <https://github.com/beehive-lab/TornadoVM/pull/440>`_: Update Jenkinsfile  for CI/CD testing.
- `#443 <https://github.com/beehive-lab/TornadoVM/pull/443>`_: Level Zero and OpenCL runtimes for SPIR-V included in the Jenkins CI/CD.
- `#450 <https://github.com/beehive-lab/TornadoVM/pull/450>`_: TornadoVM benchmark script improved to report dimensions and sizes.
- `#453 <https://github.com/beehive-lab/TornadoVM/pull/453>`_: Update Jenkinsfile with regards to the runtime for SPIR-V.


Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#434 <https://github.com/beehive-lab/TornadoVM/pull/434>`_: Fix for building TornadoVM on OSx after integration with SPIR-V binaries for OpenCL.
- `#441 <https://github.com/beehive-lab/TornadoVM/pull/441>`_: Fix PTX unit-tests.
- `#446 <https://github.com/beehive-lab/TornadoVM/pull/446>`_: Fix NVIDIA thread-block scheduler for new GPU drivers.
- `#447 <https://github.com/beehive-lab/TornadoVM/pull/447>`_: Fix recompilation when batch processing is not triggered.
- `#463 <https://github.com/beehive-lab/TornadoVM/pull/463>`_: Fix unit-tests for CPU virtual devices.


TornadoVM 1.0.5
----------------
26th May 2024

Improvements
~~~~~~~~~~~~~~~~~~

- `#402 <https://github.com/beehive-lab/TornadoVM/pull/402>`_: Support for TornadoNativeArrays from FFI buffers.
- `#403 <https://github.com/beehive-lab/TornadoVM/pull/403>`_: Clean-up and refactoring for the code analysis of the loop-interchange.
- `#405 <https://github.com/beehive-lab/TornadoVM/pull/405>`_: Disable Loop-Interchange for CPU offloading..
- `#407 <https://github.com/beehive-lab/TornadoVM/pull/407>`_: Debugging OpenCL Kernels builds improved.
- `#410 <https://github.com/beehive-lab/TornadoVM/pull/410>`_: CPU block scheduler disabled by default and option to switch between different thread-schedulers added.
- `#418 <https://github.com/beehive-lab/TornadoVM/pull/418>`_: TornadoOptions and TornadoLogger improved.
- `#423 <https://github.com/beehive-lab/TornadoVM/pull/423>`_: MxM using ns instead of ms to report performance.
- `#425 <https://github.com/beehive-lab/TornadoVM/pull/425>`_: Vector types for ``Float<Width>`` and ``Int<Width>`` supported.
- `#429 <https://github.com/beehive-lab/TornadoVM/pull/429>`_: Documentation of the installation process updated and improved.
- `#432 <https://github.com/beehive-lab/TornadoVM/pull/432>`_: Support for SPIR-V code generation and dispatcher using the TornadoVM OpenCL runtime.


Compatibility
~~~~~~~~~~~~~~~~~~

- `#409 <https://github.com/beehive-lab/TornadoVM/pull/409>`_: Guidelines to build the documentation.
- `#411 <https://github.com/beehive-lab/TornadoVM/pull/411>`_: Windows installer improved.
- `#412 <https://github.com/beehive-lab/TornadoVM/pull/412>`_: Python installer improved to check download all Python dependencies before the main installer.
- `#413 <https://github.com/beehive-lab/TornadoVM/pull/413>`_: Improved documentation for installing all configurations of backends and OS.
- `#424 <https://github.com/beehive-lab/TornadoVM/pull/424>`_: Use Generic GPU Scheduler for some older NVIDIA Drivers for the OpenCL runtime.
- `#430 <https://github.com/beehive-lab/TornadoVM/pull/430>`_: Improved the installer by checking  that the TornadoVM environment is loaded upfront.

Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#400 <https://github.com/beehive-lab/TornadoVM/pull/400>`_: Fix batch computation when the global thread indexes are used to compute the outputs.
- `#414 <https://github.com/beehive-lab/TornadoVM/pull/414>`_: Recover Test-Field unit-tests using Panama types.
- `#415 <https://github.com/beehive-lab/TornadoVM/pull/415>`_: Check style errors fixed.
- `#416 <https://github.com/beehive-lab/TornadoVM/pull/416>`_: FPGA execution with multiple tasks in a task-graph fixed.
- `#417 <https://github.com/beehive-lab/TornadoVM/pull/417>`_: Lazy-copy out fixed for Java fields.
- `#420 <https://github.com/beehive-lab/TornadoVM/pull/420>`_: Fix Mandelbrot example.
- `#421 <https://github.com/beehive-lab/TornadoVM/pull/421>`_: OpenCL 2D thread-scheduler fixed for NVIDIA GPUs.
- `#422 <https://github.com/beehive-lab/TornadoVM/pull/422>`_: Compilation for NVIDIA Jetson Nano fixed.
- `#426 <https://github.com/beehive-lab/TornadoVM/pull/426>`_: Fix Logger for all backends.
- `#428 <https://github.com/beehive-lab/TornadoVM/pull/428>`_: Math cos/sin operations supported for vector types.
- `#431 <https://github.com/beehive-lab/TornadoVM/pull/431>`_: Jenkins files fixed.



TornadoVM 1.0.4
----------------
30th April 2024

Improvements
~~~~~~~~~~~~~~~~~~

- `#369 <https://github.com/beehive-lab/TornadoVM/pull/369>`_: Introduction of Tensor types in TornadoVM API and interoperability with ONNX Runtime.
- `#370 <https://github.com/beehive-lab/TornadoVM/pull/370>`_ : Array concatenation operation for TornadoVM native arrays.
- `#371 <https://github.com/beehive-lab/TornadoVM/pull/371>`_: TornadoVM installer script ported for Windows 10/11.
- `#372 <https://github.com/beehive-lab/TornadoVM/pull/372>`_: Add support for ``HalfFloat`` (``Float16``) in vector types.
- `#374 <https://github.com/beehive-lab/TornadoVM/pull/374>`_: Support for TornadoVM array concatenations from the constructor-level.
- `#375 <https://github.com/beehive-lab/TornadoVM/pull/375>`_: Support for TornadoVM native arrays using slices from the Panama API.
- `#376 <https://github.com/beehive-lab/TornadoVM/pull/376>`_: Support for lazy copy-outs in the batch processing mode.
- `#377 <https://github.com/beehive-lab/TornadoVM/pull/377>`_: Expand the TornadoVM profiler with power metrics for NVIDIA GPUs (OpenCL and PTX backends).
- `#384 <https://github.com/beehive-lab/TornadoVM/pull/384>`_: Auto-closable Execution Plans for automatic memory management.

Compatibility
~~~~~~~~~~~~~~~~~~

- `#386 <https://github.com/beehive-lab/TornadoVM/issues/386>`_: OpenJDK 17 support removed.
- `#390 <https://github.com/beehive-lab/TornadoVM/pull/390>`_: SapMachine OpenJDK 21 supported.
- `#395 <https://github.com/beehive-lab/TornadoVM/issues/395>`_: OpenJDK 22 and GraalVM 22.0.1 supported.
- TornadoVM tested with Apple M3 chips.

Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#367 <https://github.com/beehive-lab/TornadoVM/pull/367>`_: Fix for Graal/Truffle languages in which some Java modules were not visible.
- `#373 <https://github.com/beehive-lab/TornadoVM/pull/373>`_: Fix for data copies of the ``HalfFloat`` types for all backends.
- `#378 <https://github.com/beehive-lab/TornadoVM/pull/378>`_: Fix free memory markers when running multi-thread execution plans.
- `#379 <https://github.com/beehive-lab/TornadoVM/pull/379>`_: Refactoring package of vector api unit-tests.
- `#380 <https://github.com/beehive-lab/TornadoVM/pull/380>`_: Fix event list sizes to accommodate profiling of large applications.
- `#385 <https://github.com/beehive-lab/TornadoVM/pull/385>`_: Fix code check style.
- `#387 <https://github.com/beehive-lab/TornadoVM/pull/387>`_: Fix TornadoVM internal events in OpenCL, SPIR-V and PTX for running multi-threaded execution plans.
- `#388 <https://github.com/beehive-lab/TornadoVM/pull/388>`_: Fix of expected and actual values of tests.
- `#392 <https://github.com/beehive-lab/TornadoVM/pull/392>`_: Fix installer for using existing JDKs.
- `#389 <https://github.com/beehive-lab/TornadoVM/pull/389>`_: Fix ``DataObjectState`` for multi-thread execution plans.
- `#396 <https://github.com/beehive-lab/TornadoVM/pull/396>`_: Fix JNI code for the CUDA NVML library access with OpenCL.


TornadoVM 1.0.3
----------------
27th March 2024

Improvements
~~~~~~~~~~~~~~~~~~

- `#344 <https://github.com/beehive-lab/TornadoVM/pull/344>`_: Support for Multi-threaded Execution Plans.
- `#347 <https://github.com/beehive-lab/TornadoVM/pull/347>`_: Enhanced examples.
- `#350 <https://github.com/beehive-lab/TornadoVM/pull/350>`_: Obtain internal memory segment for the Tornado Native Arrays without the object header.
- `#357 <https://github.com/beehive-lab/TornadoVM/pull/357>`_: API extensions to query and apply filters to backends and devices from the ``TornadoExecutionPlan``.
- `#359 <https://github.com/beehive-lab/TornadoVM/pull/359>`_: Support Factory Methods for FFI-based array collections to be used/composed in TornadoVM Task-Graphs.

Compatibility
~~~~~~~~~~~~~~~~~~

- `#351 <https://github.com/beehive-lab/TornadoVM/pull/351>`_: Compatibility of TornadoVM Native Arrays with the Java Vector API.
- `#352 <https://github.com/beehive-lab/TornadoVM/pull/352>`_: Refactor memory limit to take into account primitive types and wrappers.
- `#354 <https://github.com/beehive-lab/TornadoVM/pull/354>`_: Add DFT-sample benchmark in FP32.
- `#356 <https://github.com/beehive-lab/TornadoVM/pull/356>`_: Initial support for Windows 11 using Visual Studio Development tools.
- `#361 <https://github.com/beehive-lab/TornadoVM/pull/361>`_: Compatibility with the SPIR-V toolkit v0.0.4.
- `#366 <https://github.com/beehive-lab/TornadoVM/pull/363>`_: Level Zero JNI Dependency updated to 0.1.3.

Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#346 <https://github.com/beehive-lab/TornadoVM/pull/346>`_: Computation of local-work group sizes for the Level Zero/SPIR-V backend fixed.
- `#360 <https://github.com/beehive-lab/TornadoVM/pull/358>`_: Fix native tests to check the JIT compiler for each backend.
- `#355 <https://github.com/beehive-lab/TornadoVM/pull/355>`_: Fix custom exceptions when a driver/device is not found.


TornadoVM 1.0.2
----------------
29/02/2024

Improvements
~~~~~~~~~~~~~~~~~~

- `#323 <https://github.com/beehive-lab/TornadoVM/pull/323>`_: Set Accelerator Memory Limit per Execution Plan at the API level
- `#328 <https://github.com/beehive-lab/TornadoVM/pull/328>`_: Javadoc API to run with concurrent devices and memory limits
- `#340 <https://github.com/beehive-lab/TornadoVM/pull/340>`_: New API calls to enable ``threadInfo`` and ``printKernel`` from the Execution Plan API.
- `#334 <https://github.com/beehive-lab/TornadoVM/pull/334>`_: Dynamically enable/disable profiler after first run

Compatibility
~~~~~~~~~~~~~~~~~~

- `#337 <https://github.com/beehive-lab/TornadoVM/pull/337>`_ : Initial support for Graal and JDK 21.0.2

Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#322 <https://github.com/beehive-lab/TornadoVM/pull/322>`_: Fix duplicate thread-info debug message when the debug option is also enabled.
- `#325 <https://github.com/beehive-lab/TornadoVM/pull/325>`_: Set/Get accesses for the ``MatrixVectorFloat4`` type fixed
- `#326 <https://github.com/beehive-lab/TornadoVM/pull/326>`_: Fix installation script for running with Python >= 3.12
- `#327 <https://github.com/beehive-lab/TornadoVM/pull/327>`_: Fix Memory Limits for all supported Panama off-heap types.
- `#329 <https://github.com/beehive-lab/TornadoVM/pull/329>`_: Fix timers for the dynamic reconfiguration policies
- `#330 <https://github.com/beehive-lab/TornadoVM/pull/330>`_: Fix the profiler logs when silent mode is enabled
- `#332 <https://github.com/beehive-lab/TornadoVM/pull/332>`_: Fix Batch processing when having multiple task-graphs in a single execution plan.


TornadoVM 1.0.1
----------------
30/01/2024

Improvements
~~~~~~~~~~~~~~~~~~

- `#305 <https://github.com/beehive-lab/TornadoVM/pull/305>`_: Under-demand data transfer for custom data ranges.
- `#313 <https://github.com/beehive-lab/TornadoVM/pull/313>`_: Initial support for Half-Precision (FP16) data types.
- `#311 <https://github.com/beehive-lab/TornadoVM/pull/311>`_: Enable Multi-Task Multiple Device (MTMD) model from the ``TornadoExecutionPlan`` API:
- `#315 <https://github.com/beehive-lab/TornadoVM/pull/315>`_: Math ``Ceil`` function added


Compatibility/Integration
~~~~~~~~~~~~~~~~~~~~~~~~~~~

- `#294 <https://github.com/beehive-lab/TornadoVM/pull/294>`_: Separation of the OpenCL Headers from the code base.
- `#297 <https://github.com/beehive-lab/TornadoVM/pull/297>`_: Separation of the LevelZero JNI API in a separate repository.
- `#301 <https://github.com/beehive-lab/TornadoVM/pull/301>`_: Temurin configuration supported.
- `#304 <https://github.com/beehive-lab/TornadoVM/pull/304>`_: Refactor of the common phases for the JIT compiler.
- `#316 <https://github.com/beehive-lab/TornadoVM/pull/316>`_: Beehive SPIR-V Toolkit version updated.

Bug Fixes
~~~~~~~~~~~~~~~~~~

- `#298 <https://github.com/beehive-lab/TornadoVM/pull/298>`_: OpenCL Codegen fixed open-close brackets.
- `#300 <https://github.com/beehive-lab/TornadoVM/pull/300>`_: Python Dependencies fixed for AWS
- `#308 <https://github.com/beehive-lab/TornadoVM/pull/308>`_: Runtime check for Grid-Scheduler names
- `#309 <https://github.com/beehive-lab/TornadoVM/pull/309>`_: Fix check-style to support STR templates
- `#314 <https://github.com/beehive-lab/TornadoVM/pull/314>`_: emit Vector16 Capability for 16-width vectors


TornadoVM 1.0
----------------
05/12/2023

Improvements
~~~~~~~~~~~~~~~~~~

- Brand-new API for allocating off-heap objects and array collections using the Panama Memory Segment API.
  - New Arrays, Matrix and Vector type objects are allocated using the Panama API.
  - Migration of existing applications to use the new Panama-based types: https://tornadovm.readthedocs.io/en/latest/offheap-types.html
- Handling of the TornadoVM's internal bytecode improved to avoid write-only copies from host to device.
- ``cospi`` and ``sinpi`` math operations supported for OpenCL, PTX and SPIR-V.
- Vector 16 data types supported for ``float``, ``double`` and ``int``.
- Support for Mesa's ``rusticl``.
- Device default ordering improved based on maximum thread size.
- Move all the installation and configuration scripts from Bash to Python.
- The installation process has been improved for Linux and OSx with M1/M2 chips.
- Documentation improved.
- Add profiling information for the testing scripts.


Compatibility/Integration
~~~~~~~~~~~~~~~~~~~~~~~~~

- Integration with the Graal 23.1.0 JIT Compiler.
- Integration with OpenJDK 21.
- Integration with Truffle Languages (Python, Ruby and Javascript) using Graal 23.1.0.
- TornadoVM API Refactored.
- Backport bug-fixes for branch using OpenJDK 17: ``master-jdk17``


Bug fixes:
~~~~~~~~~~~~~~~~~

- Multiple SPIR-V Devices fixed.
- Runtime Exception when no SPIR-V devices are present.
- Issue with the kernel context API when invoking multiple kernels fixed.
- MTMD mode is fixed when running multiple backends on the same device.
- ``long`` type as a constant parameter for a kernel fixed.
- FPGA Compilation and Execution fixed for AWS and Xilinx devices.
- Batch processing fixed for different data types of the same size.



TornadoVM 0.15.2
----------------
26/07/2023

Improvements
~~~~~~~~~~~~~~~~~~

- Initial Support for Multi-Tasks on Multiple Devices (MTMD): This mode enables the execution of multiple independent tasks on more than one hardware accelerators. Documentation in link: https://tornadovm.readthedocs.io/en/latest/multi-device.html
- Support for trigonometric ``radian``, ``cospi`` and ``sinpi`` functions for the OpenCL/PTX and SPIR-V backends.
- Clean-up Java modules not being used and TornadoVM core classes refactored.


Compatibility/Integration
~~~~~~~~~~~~~~~~~~~~~~~~~

- Initial integration with ComputeAorta (part of the Codeplay's oneAPI Construction Kit for RISC-V) to run on RISC-V with Vector Instructions (OpenCL backend) in emulation mode.
- Beehive SPIR-V Toolkit dependency updated.
- Tests for prebuilt SPIR-V kernels fixed to dispatch SPIR-V binaries through the Level Zero and OpenCL runtimes.
- Deprecated ``javac.py`` script removed.


Bug fixes:
~~~~~~~~~~~~~~~~~

- TornadoVM OpenCL Runtime throws an exception when the detected hardware does not support FP64.
- Fix the installer for the older Apple with the x86 architecture using AMD GPUs.
- Installer for ARM based systems fixed.
- Installer fixed for Microsoft WSL and NVIDIA GPUs.
- OpenCL code generator fixed to avoid using the reserved OpenCL keywords from Java function parameters.
- Dump profiler option fixed.



TornadoVM 0.15.1
----------------
15/05/2023

Improvements
~~~~~~~~~~~~~~~~~~

- Introduction of a device selection heuristic based on the computing capabilities of devices. TornadoVM selects, as the default device, the fastest device based on its computing capability.
- Optimisation of removing redundant data copies for Read-Only and Write-Only buffers from between the host (CPU) and the device (GPU) based on the Tornado Data Flow Graph.
- New installation script for TornadoVM.
- Option to dump the TornadoVM bytecodes for the unit tests.
- Full debug option improved. Use ``--fullDebug``.


Compatibility/Integration
~~~~~~~~~~~~~~~~~~~~~~~~~~~~

- Integration and compatibility with the Graal 22.3.2 JIT Compiler.
- Improved compatibility with Apple M1 and Apple M2 through the OpenCL Backend.
- GraalVM/Truffle programs integration improved. Use ``--truffle`` in the ``tornado`` script to run guest programs with Truffle.
  Example: ``tornado --truffle python myProgram.py``
  Full documentation: https://tornadovm.readthedocs.io/en/latest/truffle-languages.html

Bug fixes:
~~~~~~~~~~~~~~~~~

- Documentation that resets the device's memory: https://github.com/beehive-lab/TornadoVM/blob/master/tornado-api/src/main/java/uk/ac/manchester/tornado/api/TornadoExecutionPlan.java#L282
- Append the Java ``CLASSPATH`` to the ``cp`` option from the ``tornado`` script.
- Dependency fixed for the ``cmake-maven`` plugin fixed for ARM-64 arch.
- Fixed the automatic installation for Apple M1/M2 and ARM-64 and NVIDIA Jetson nano computing systems.
- Integration with IGV fixed. Use the  ``--igv`` option for the ``tornado`` and ``tornado-test`` scripts.



TornadoVM 0.15
----------------
27/01/2023

Improvements
~~~~~~~~~~~~~~~~~~

- New TornadoVM API:

   - API refactoring (``TaskSchedule`` has been renamed to ``TaskGraph``)

   - Introduction of the Immutable ``TaskGraphs``

   - Introduction of the TornadoVM Execution Plans: (``TornadoExecutionPlan``)

   - The documentation of migration of existing TornadoVM applications to the new API can be found here: https://tornadovm.readthedocs.io/en/latest/programming.html#migration-to-tornadovm-v0-15

- Launch a new website https://tornadovm.readthedocs.io/en/latest/ for the documentation
- Improved documentation
- Initial support for Intel ARC discrete GPUs.
- Improved TornadoVM installer for Linux
- ImprovedTornadoVM launch script with optional parameters
- Support of large buffer allocations with Intel Level Zero. Use: ``tornado.spirv.levelzero.extended.memory=True``


Bug fixes:
~~~~~~~~~~~~~~~~~

- Vector and Matrix types
- TornadoVM Floating Replacement compiler phase fixed
- Fix ``CMAKE`` for Intel ARC GPUs
- Device query tool fixed for the PTX backend
- Documentation for Windows 11 fixed


TornadoVM 0.14.1
----------------

29/09/2022

Improvements
~~~~~~~~~~~~~~~~~~~~~

-  The tornado command is replaced from a Bash to a Python script.

   -  Use ``tornado --help`` to check the new options and examples.

-  Support of native tests for the SPIR-V backend.
-  Improvement of the OpenCL and PTX tests of the internal APIs.

Compatibility/Integration
~~~~~~~~~~~~~~~~~~~~~~~~~~~~

-  Integration and compatibility with the Graal 22.2.0 JIT Compiler.
-  Compatibility with JDK 18 and JDK 19.
-  Compatibility with Apple M1 Pro using the OpenCL backend.

Bug Fixes
~~~~~~~~~~~~~~~~~~~~~

-  CUDA PTX generated header fixed to target NVIDIA 30xx GPUs and CUDA
   11.7.
-  The signature of generated PTX kernels fixed for NVIDIA driver >= 510
   and 30XX GPUs when using the TornadoVM Kernel API.
-  Tests of virtual OpenCL devices fixed.
-  Thread deployment information for the OpenCL backend is fixed.
-  ``TornadoVMRuntimeCI`` moved to ``TornadoVMRutimeInterface``.

TornadoVM 0.14
--------------

15/06/2022

New Features
~~~~~~~~~~~~

-  New device memory management for addressing the memory allocation
   limitations of OpenCL and enabling pinned memory of device buffers.

   -  The execution of task-schedules will still automatically
      allocate/deallocate memory every time a task-schedule is executed,
      unless lock/unlock functions are invoked explicitly at the
      task-schedule level.
   -  One heap per device has been replaced with a device buffer per
      input variable.
   -  A new API call has been added for releasing memory:
      ``unlockObjectFromMemory``
   -  A new API call has been added for locking objects to the device:
      ``lockObjectInMemory`` This requires the user to release memory by
      invoking ``unlockObjectFromMemory`` at the task-schedule level.

-  Enhanced Live Task migration by supporting multi-backend execution
   (PTX <-> OpenCL <-> SPIR-V).

.. _compatibilityintegration-1:

Compatibility/Integration
~~~~~~~~~~~~~~~~~~~~~~~~~

-  Integration with the Graal 22.1.0 JIT Compiler
-  JDK 8 deprecated
-  Azul Zulu JDK supported
-  OpenCL 2.1 as a default target for the OpenCL Backend
-  Single Docker Image for Intel XPU platforms, including the SPIR-V
   backend (using the Intel Integrated Graphics), and OpenCL (using the
   Intel Integrated Graphics, Intel CPU and Intel FPGA in emulation
   mode). Image:
   https://github.com/beehive-lab/docker-tornado#intel-integrated-graphics

Improvements/Bug Fixes
~~~~~~~~~~~~~~~~~~~~~~

-  ``SIGNUM`` Math Function included for all three backends.
-  SPIR-V optimizer enabled by default (3x reduce in binary size).
-  Extended Memory Mode enabled for the SPIR-V Backend via Level Zero.
-  Phi instructions fixed for the SPIR-V Backend.
-  SPIR-V Vector Select instructions fixed.
-  Duplicated IDs for Non-Inlined SPIR-V Functions fixed.
-  Refactoring of the TornadoVM Math Library.
-  FPGA Configuration files fixed.
-  Bitwise operations for OpenCL fixed.
-  Code Generation Times and Backend information are included in the
   profiling info.


TornadoVM 0.13
--------------

21/03/2022

-  Integration with JDK 17 and Graal 21.3.0

   -  JDK 11 is the default version and the support for the JDK 8 has
      been deprecated

-  Support for extended intrinsics regarding math operations
-  Native functions are enabled by default
-  Support for 2D arrays for PTX and SPIR-V backends:

   -  https://github.com/beehive-lab/TornadoVM/commit/2ef32ca97941410672720f9dfa15f0151ae2a1a1

-  Integer Test Move operation supported:

   -  https://github.com/beehive-lab/TornadoVM/pull/177

-  Improvements in the SPIR-V Backend:

   -  Experimental SPIR-V optimizer. Binary size reduction of up to 3x

      -  https://github.com/beehive-lab/TornadoVM/commit/394ca94dcdc3cb58d15a17046e1d22c6389b55b7

   -  Fix malloc functions for Level-Zero
   -  Support for pre-built SPIR-V binary modules using the TornadoVM
      runtime for OpenCL
   -  Performance increase due to cached buffers on GPUs by default
   -  Disassembler option for SPIR-V binary modules. Use
      ``--printKernel``

-  Improved Installation:

   -  Full automatic installer script integrated

-  Documentation about the installation for Windows 11
-  Refactoring and several bug fixes

   -  https://github.com/beehive-lab/TornadoVM/commit/57694186b42ec28b16066fb549ab8fcf9bff9753
   -  Vector types fixed:

      -  https://github.com/beehive-lab/TornadoVM/pull/181/files
      -  https://github.com/beehive-lab/TornadoVM/commit/004d61d6d26945b45ebff66641b60f90f00486be

   -  Fix AtomicInteger get for OpenCL:

      -  https://github.com/beehive-lab/TornadoVM/pull/177

-  Dependencies for Math3 and Lang3 updated


TornadoVM 0.12
--------------

17/11/2021

-  New backend: initial support for SPIR-V and Intel Level Zero

   -  Level-Zero dispatcher for SPIR-V integrated
   -  SPIR-V Code generator framework for Java

-  Benchmarking framework improved to accommodate all three backends
-  Driver metrics, such as kernel time and data transfers included in
   the benchmarking framework
-  TornadoVM profiler improved:

   -  Command line options added: ``--enableProfiler <silent|console>``
      and ``--dumpProfiler <jsonFile>``
   -  Logging improve for debugging purposes. JIT Compiler, JNI calls
      and code generation

-  New math intrinsincs operations supported
-  Several bug fixes:

   -  Duplicated barriers removed. TornadoVM BARRIER bytecode fixed when
      running multi-context
   -  Copy in when having multiple reductions fixed
   -  TornadoVM profiler fixed for multiple context switching (device
      switching)

-  Pretty printer for device information


TornadoVM 0.11
--------------

29/09/2021

-  TornadoVM JIT Compiler upgrade to work with Graal 21.2.0 and JDK 8
   with JVMCI 21.2.0
-  Refactoring of the Kernel Parallel API for Heterogeneous Programming:

   -  Methods ``getLocalGroupSize(index)`` and ``getGlobalGroupSize``
      moved to public fields to keep consistency with the rest of the
      thread properties within the ``KernelContext`` class.

      -  Changeset:
         https://github.com/beehive-lab/TornadoVM/commit/e1ebd66035d0722ca90eb0121c55dbc744840a74

-  Compiler update to register the global number of threads:
   https://github.com/beehive-lab/TornadoVM/pull/133/files
-  Simplification of the TornadoVM events handler:
   https://github.com/beehive-lab/TornadoVM/pull/135/files
-  Renaming the Profiler API method from ``event.getExecutionTime`` to
   ``event.getElapsedTime``:
   https://github.com/beehive-lab/TornadoVM/pull/134
-  Deprecating ``OCLWriteNode`` and ``PTXWriteNode`` and fixing stores
   for bytes: https://github.com/beehive-lab/TornadoVM/pull/131
-  Refactoring of the FPGA IR extensions, from the high-tier to the
   low-tier of the JIT compiler

   -  Utilizing the FPGA Thread-Attributes compiler phase for the FPGA
      execution
   -  Using the ``GridScheduler`` object (if present) or use a default
      value (e.g., 64, 1, 1) for defining the FPGA OpenCL local
      workgroup

-  Several bugs fixed:

   -  Codegen for sequential kernels fixed
   -  Function parameters with non-inlined method calls fixed


TornadoVM 0.10
--------------

29/06/2021

-  TornadoVM JIT Compiler sync with Graal 21.1.0
-  Experimental support for OpenJDK 16
-  Tracing the TornadoVM thread distribution and device information with
   a new option ``--threadInfo`` instead of ``--debug``
-  Refactoring of the new API:

   -  ``TornadoVMExecutionContext`` renamed to ``KernelContext``
   -  ``GridTask`` renamed to ``GridScheduler``

-  AWS F1 AMI version upgraded to 1.10.0 and automated the generation of
   AFI image
-  Xilinx OpenCL backend expanded with:

   - a) Initial integration of Xilinx OpenCL attributes for loop
         pipelining in the TornadoVM compiler

   - b) Support for multiple compute units

-  Logging FPGA compilation option added to dump FPGA HLS compilation to
   a file
-  TornadoVM profiler enhanced for including data transfers for the
   stack-frame and kernel dispatch time
-  Initial support for 2D Arrays added
-  Several bug fixes and stability support for the OpenCL and PTX
   backends


TornadoVM 0.9
-------------

15/04/2021

-  Expanded API for expressing kernel parallelism within Java. It can
   work with the existing loop parallelism in TornadoVM.

   -  Direct access to thread-ids, OpenCL local memory (PTX shared
      memory), and barriers

   -  ``TornadoVMContext`` added:

      See
      https://github.com/beehive-lab/TornadoVM/blob/5bcd3d6dfa2506032322c32d72b7bbd750623a95/tornado-api/src/main/java/uk/ac/manchester/tornado/api/TornadoVMContext.java

   -  Code examples:

      -  https://github.com/beehive-lab/TornadoVM/tree/master/examples/src/main/java/uk/ac/manchester/tornado/examples/tornadovmcontext

   -  Documentation:

      -  https://github.com/beehive-lab/TornadoVM/blob/master/assembly/src/docs/21_TORNADOVM_CONTEXT.md

-  Profiler integrated with Chrome debug:

   -  Use flags:
      ``-Dtornado.chrome.event.tracer.enabled=True -Dtornado.chrome.event.tracer.filename=userFile.json``
   -  See https://github.com/beehive-lab/TornadoVM/pull/41

-  Added support for Windows 10:

   -  See
      https://github.com/beehive-lab/TornadoVM/blob/develop/assembly/src/docs/20_INSTALL_WINDOWS_WITH_GRAALVM.md

-  TornadoVM running with Windows JDK 11 supported (Linux & Windows)
-  Xilinx FPGAs workflow supported for Vitis 2020.2
-  Pre-compiled tasks for Xilinx/Intel FPGAs fixed
-  Slambench fixed when compiling for PTX and OpenCL backends
-  Several bug fixes for the runtime, JIT compiler and data management.

--------------

TornadoVM 0.8
-------------

19/11/2020

-  Added PTX backend for NVIDIA GPUs

   -  Build TornadoVM using ``make BACKEND=ptx,opencl`` to obtain the
      two supported backends.

-  TornadoVM JIT Compiler aligned with Graal 20.2.0
-  Support for other JDKs:

   -  Red Hat Mandrel 11.0.9
   -  Amazon Coretto 11.0.9
   -  GraalVM LabsJDK 11.0.8
   -  OpenJDK 11.0.8
   -  OpenJDK 12.0.2
   -  OpenJDK 13.0.2
   -  OpenJDK 14.0.2

-  Support for hybrid (CPU-GPU) parallel reductions
-  New API for generic kernel dispatch. It introduces the concept of
   ``WorkerGrid`` and ``GridTask``

   -  A ``WorkerGrid`` is an object that stores how threads are
      organized on an OpenCL device:
      ``java       WorkerGrid1D worker1D = new WorkerGrid1D(4096);``
   -  A ``GridTask`` is a map that relates a task-name with a
      worker-grid.
      ``java       GridTask gridTask = new GridTask();       gridTask.set("s0.t0", worker1D);``
   -  A TornadoVM Task-Schedule can be executed using a ``GridTask``:
      ``java     ts.execute(gridTask);``
   -  More info:
      `link <https://github.com/beehive-lab/TornadoVM/commit/6191720fd947d3102e784dade9e576ed8af11068>`__

-  TornadoVM profiler improved

   -  Profiler metrics added
   -  Code features per task-graph

-  Lazy device initialisation moved to early initialisation of PTX and
   OpenCL devices
-  Initial support for Atomics (OpenCL backend)

   -  `Link to
      examples <https://github.com/beehive-lab/TornadoVM/blob/master/unittests/src/main/java/uk/ac/manchester/tornado/unittests/atomics/TestAtomics.java>`__

-  Task Schedules with 11-14 parameters supported
-  Documentation improved
-  Bug fixes for code generation, numeric promotion, basic block
   traversal, Xilinx FPGA compilation.

--------------

TornadoVM 0.7
-------------

22/06/2020

-  Support for ARM Mali GPUs.
-  Support parallel reductions on FPGAs
-  Agnostic FPGA vendor compilation via configuration files (Intel & Xilinx)
-  Support for AWS on Xilinx FPGAs
-  Recompilation for different input data sizes supported
-  New TornadoVM API calls:

   a) Update references for re-compilation:
      ``taskSchedule.updateReferences(oldRef, newRef);``
   b) Use the default OpenCL scheduler:
      ``taskSchedule.useDefaultThreadScheduler(true);``

-  Use of JMH for benchmarking
-  Support for Fused Multiply-Add (FMA) instructions
-  Easy-selection of different devices for unit-tests
   ``tornado-test.py -V --debug -J"-Dtornado.unittests.device=0:1"``
-  Bailout mechanism improved from parallel to sequential
-  Improve thread scheduling
-  Support for private memory allocation
-  Assertion mode included
-  Documentation improved
-  Several bug fixes


TornadoVM 0.6
-------------

21/02/2020

-  TornadoVM compatible with GraalVM 19.3.0 using JDK 8 and JDK 11
-  TornadoVM compiler update for using Graal 19.3.0 compiler API
-  Support for dynamic languages on top of Truffle

   -  `examples <https://github.com/beehive-lab/TornadoVM/tree/master/examples/src/main/java/uk/ac/manchester/tornado/examples/polyglot>`__

-  Support for multiple tasks per task-schedule on FPGAs (Intel and
   Xilinx)
-  Support for OSX Mojave and Catalina
-  Task-schedule name handling for FPGAs improved
-  Exception handling improved
-  Reductions for ``long`` type supported
-  Bug fixes for ternary conditions, reductions and code generator
-  Documentation improved


TornadoVM 0.5
-------------

16/12/2019

-  Initial support for Xilinx FPGAs
-  TornadoVM API classes are now ``Serializable``
-  Initial support for local memory for reductions
-  JVMCI built with local annotation patch removed. Now TornadoVM
   requires unmodified JDK8 with JVMCI support
-  Support of multiple reductions within the same ``task-schedules``
-  Emulation mode on Intel FPGAs is fixed
-  Fix reductions on Intel Integrated Graphics
-  TornadoVM driver OpenCL initialization and OpenCL code cache improved
-  Refactoring of the FPGA execution modes (full JIT and emulation modes
   improved).


TornadoVM 0.4
-------------

14/10/2019

-  Profiler supported

   -  Use ``-Dtornado.profiler=True`` to enable profiler
   -  Use ``-Dtornado.profiler=True -Dtornado.profiler.save=True`` to
      dump the profiler logs

-  Feature extraction added

   -  Use ``-Dtornado.feature.extraction=True`` to enable code
      extraction features

-  Mac OSx support
-  Automatic reductions composition (map-reduce) within the same
   task-schedule
-  Bug related to a memory leak when running on GPUs solved
-  Bug fixes and stability improvements



TornadoVM 0.3
-------------

22/07/2019

-  New Matrix 2D and Matrix 3D classes with type specializations.
-  New API-call ``TaskSchedule#batch`` for batch processing. It allows
   programmers to run with more data than the maximum capacity of the
   accelerator by creating batches of executions.
-  FPGA full automatic compilation pipeline.
-  FPGA options simplified:

   -  ``-Dtornado.precompiled.binary=<binary>`` for loading the
      bitstream.
   -  ``-Dtornado.opencl.userelative=True`` for using relative
      addresses.
   -  ``-Dtornado.opencl.codecache.loadbin=True`` *removed*.

-  Reductions support enhanced and fully automated on GPUs and CPUs.
-  Initial support for reductions on FPGAs.
-  Initial API for profiling tasks integrated.


TornadoVM 0.2
-------------

25/02/2019

-  Rename to TornadoVM
-  Device selection for better performance (CPU, multi-core, GPU, FPGA)
   via an API for Dynamic Reconfiguration

   -  Added methods ``executeWithProfiler`` and
      ``executeWithProfilerSequential`` with an input policy.
   -  Policies: ``Policy.PERFORMANCE``, ``Policy.END_2_END``, and
      ``Policy.LATENCY`` implemented.

-  Basic heuristic for predicting the highest performing target device
   with Dynamic Reconfiguration
-  Initial FPGA integration for Altera FPGAs:

   -  Full JIT compilation mode
   -  Ahead of time compilation mode
   -  Emulation/debug mode

-  FPGA JIT compiler specializations
-  Added support for Java reductions:

   -  Compiler specializations for CPU and GPU reductions

-  Performance and stability fixes


Tornado 0.1.0
-------------

07/09/2018

-  Initial Implementation of the Tornado compiler
-  Initial GPU/CPU code generation for OpenCL
-  Initial support in the runtime to execute OpenCL programs generated
   by the Tornado JIT compiler
-  Initial Tornado-API release (``@Parallel`` Java annotation and ``TaskSchedule`` API)
-  Multi-GPU enabled through multiple tasks-schedules
