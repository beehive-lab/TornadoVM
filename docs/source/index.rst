TornadoVM
===================================

.. image:: images/tornadovm-logo.png
  :width: 350
  :alt: TornadoVM logo
  :align: left

TornadoVM is a GPU programming framework for Java (JDK 21+, including JDK 21 and JDK 25) that JIT-compiles Java bytecode at runtime to **NVIDIA CUDA C, AMD HIP, OpenCL C, and Apple Metal (MSL)**.
It runs the same Java source on NVIDIA, AMD, Intel and Apple Silicon GPUs, integrated GPUs (Intel HD Graphics, Apple M1-M5, ARM Mali), and multi-core CPUs.
TornadoVM is a plug-in to OpenJDK and other JDK distributions (GraalVM, Red Hat Mandrel, Amazon Corretto, Microsoft OpenJDK, SAP, Azul Zulu); it does not replace your JVM, it complements it.

.. only:: html

   **Try the GPU demo.** `Render an image, watch a checked Java loop and compare first and warm timings <_static/gpu/index.html>`_.
   You can also `open the notebook in Colab <https://colab.research.google.com/github/beehive-lab/TornadoVM/blob/b78c00bfc4d90a6e7672781b98a52c25fdb000a9/docs/TornadoVM-GPU.ipynb>`_ with an NVIDIA GPU runtime.


TornadoVM provides four backends, and developers choose which one/s to install and run:
  - **OpenCL C**: dispatched through an OpenCL runtime.
  - **NVIDIA CUDA C**: dispatched through the NVIDIA driver API; emits CUDA C and compiles it to PTX via NVRTC at runtime.
  - **Apple Metal (MSL)**: dispatched on Apple Silicon GPUs.
  - **AMD HIP** (experimental): dispatched through ROCm; emits HIP C++ and compiles it with hipRTC for the GPU's own architecture at runtime.

On NVIDIA hardware, TornadoVM also calls directly into **cuBLAS, cuFFT and cuDNN**, and exposes Tensor Core ``mma.sync`` intrinsics from Java — see the :ref:`hybrid API guide <hybrid-api>`.


What is unique about TornadoVM?
--------------------------------

Beyond JIT-compiling Java bytecode to each backend, TornadoVM's runtime provides:

- **Live profiling:** utilities to profile and debug code on multiple platforms (see :ref:`dev-tools`).
- **Batch processing:** automatic split and batch processing for big-data applications.
- **Multi-device & multi-backend support:** offload and run multiple kernels concurrently across different accelerators and backends.
- **Multi-vendor:** NVIDIA, Intel, AMD, Apple, ARM, and RISC-V hardware accelerators.


.. toctree::
   :caption: Overview
   :hidden:

   introduction

.. toctree::
   :caption: Installation
   :hidden:

   installation
   docker
   cloud

.. toctree::
   :caption: TornadoVM Command & Examples
   :hidden:

   simple-start
   multi-device
   benchmarking
   flags

.. toctree::
   :caption: Core Programming & Unsupported Features
   :hidden:

   programming
   offheap-types
   unsupported

.. toctree::
   :caption: Integrate Native CUDA Libraries
   :hidden:

   hybrid-api

.. toctree::
   :caption: CUDA Tile Programming
   :hidden:

   tile-api

.. toctree::
   :caption: Dev Tools
   :hidden:

   dev-tools

.. toctree::
   :caption: Developer Guidelines (Contributing)
   :hidden:

   developer-guidelines
   ide-integration
   build-documentation

.. toctree::
   :caption: Resources
   :hidden:

   faq
   resources
   publications
   CHANGELOG
