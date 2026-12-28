import uk.ac.manchester.tornado.runtime.TornadoBackendProvider;

module tornado.drivers.webgpu {
    requires transitive tornado.api;
    requires transitive tornado.runtime;
    requires tornado.drivers.common;

    exports uk.ac.manchester.tornado.drivers.webgpu;
    exports uk.ac.manchester.tornado.drivers.webgpu.ffm;
    exports uk.ac.manchester.tornado.drivers.webgpu.mm;
    exports uk.ac.manchester.tornado.drivers.webgpu.runtime;

    provides TornadoBackendProvider with uk.ac.manchester.tornado.drivers.webgpu.WebGpuTornadoDriverProvider;
}
