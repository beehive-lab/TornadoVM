Installation & Configuration
#############################

.. _installation:

Quick Install (recommended)
****************************

Most users do not need to build TornadoVM from source. Prebuilt SDKs (OpenCL, CUDA, Metal or HIP) are available from the official website:

`tornadovm.org/downloads <https://www.tornadovm.org/downloads>`__

Via SDKMAN!:

.. code-block:: bash

   sdk install tornadovm                              # default: latest version, JDK 21, OpenCL backend
   sdk install tornadovm <version>-<jdk-version>-<backend>
   # e.g.:
   sdk install tornadovm 8.3.1-jdk21-cuda
   sdk install tornadovm 8.3.1-jdk22plus-metal
   sdk install tornadovm 8.3.1-jdk22plus-opencl

To install a specific JDK and/or backend combination, pass the candidate version as ``<version>-<jdk-version>-<backend>`` (``<backend>`` is ``opencl``, ``cuda``, ``metal``, or ``hip``). Run ``sdk list tornadovm`` to see all available combinations.

There are two SDK families, and ``<jdk-version>`` selects between them:

.. list-table::
   :header-rows: 1
   :widths: 20 20 60

   * - ``<jdk-version>``
     - Runs on
     - Notes
   * - ``jdk21``
     - JDK 21 only
     - Compiled with ``--enable-preview``, which pins the class files to exactly JDK 21.
   * - ``jdk22plus``
     - JDK 22 and newer
     - One SDK for every JDK from 22 up, including 27. No preview features, so the class files stay forward compatible.

Only the JDK 21 SDK is tied to a single JDK. The ``jdk22plus`` SDK is built once and runs unchanged on any JDK from 22 onwards — switching JDK needs no reinstall and no rebuild, only ``tornado --generate-argfile`` if you launch via the argfile rather than the ``tornado`` command.

TornadoVM is also published on Maven Central, so you can add it directly to an existing Java project without installing the SDK at all. The artifact version's suffix must match the JDK family you run on: ``-jdk21`` or ``-jdk22plus``. Add ``tornado-runtime`` plus at least one backend driver: ``tornado-drivers-opencl``, ``tornado-drivers-metal``, ``tornado-drivers-cuda`` or ``tornado-drivers-hip``. The OpenCL and Metal drivers are on Maven Central from the release after 8.0.0, and the HIP driver from the release after 8.2.0. The HIP driver needs ROCm installed on the machine, but not the TornadoVM SDK.

.. code-block:: xml

   <!-- JDK 21 -->
   <dependency>
      <groupId>io.github.beehive-lab</groupId>
      <artifactId>tornado-runtime</artifactId>
      <version>8.3.1-jdk21</version>
   </dependency>
   <dependency>
      <groupId>io.github.beehive-lab</groupId>
      <artifactId>tornado-drivers-opencl</artifactId>
      <version>8.3.1-jdk21</version>
   </dependency>

   <!-- JDK 22 and newer, including 27 -->
   <dependency>
      <groupId>io.github.beehive-lab</groupId>
      <artifactId>tornado-runtime</artifactId>
      <version>8.3.1-jdk22plus</version>
   </dependency>
   <dependency>
      <groupId>io.github.beehive-lab</groupId>
      <artifactId>tornado-drivers-opencl</artifactId>
      <version>8.3.1-jdk22plus</version>
   </dependency>

Every backend binds its native library through ``java.lang.foreign``, so these jars are a complete runtime on the plain classpath. Run with:

- ``--enable-native-access=ALL-UNNAMED``, which silences the restricted-method warning.
- ``--enable-preview``, for ``-jdk21`` artifacts only. The compiler needs it too (``javac --enable-preview --release 21``).
- ``-Dtornado.enabled.backends=opencl`` (or ``metal``, ``cuda``, ``hip``), to pick a backend when several are on the classpath.

Settings and code-cache dumps go to ``$TORNADOVM_HOME`` if it is set, otherwise to ``~/.tornadovm``. Override this with ``-Dtornado.home=<dir>``.

From the release after 8.3.1, ``tornado-bom`` sets one version for all TornadoVM artifacts:

.. code-block:: xml

   <dependencyManagement>
      <dependencies>
         <dependency>
            <groupId>io.github.beehive-lab</groupId>
            <artifactId>tornado-bom</artifactId>
            <version>...</version>
            <type>pom</type>
            <scope>import</scope>
         </dependency>
      </dependencies>
   </dependencyManagement>

In Gradle: ``implementation platform("io.github.beehive-lab:tornado-bom:...")``.

A program that is a Java module requires the runtime, and opens the packages that build its task graphs and the packages of its kernels, which TornadoVM reads through reflection:

.. code-block:: java

   module com.example.app {
      requires tornado.runtime;
      opens com.example.app;
      opens com.example.app.kernels;
   }

On the module path, use ``--enable-native-access=tornado.runtime`` instead of ``ALL-UNNAMED``.
A ``jlink`` image also needs the backend, which no module requires: ``jlink --add-modules com.example.app,tornado.drivers.opencl ...``.

With `JBang <https://www.jbang.dev>`_:

.. code-block:: java

   //JAVA 25
   //DEPS io.github.beehive-lab:tornado-runtime:8.3.1-jdk22plus
   //DEPS io.github.beehive-lab:tornado-drivers-opencl:8.3.1-jdk22plus
   //RUNTIME_OPTIONS --enable-native-access=ALL-UNNAMED

For ``-jdk21`` artifacts use ``//JAVA 21`` and add ``//PREVIEW``.

Docker images and cloud (AWS) images are also available; see :ref:`docker` and :ref:`cloud`.

If you want to **build TornadoVM from source** — to contribute to the project, run the latest ``develop`` branch, or build a custom backend combination — see :ref:`build-from-source` in the Developer Guidelines.
