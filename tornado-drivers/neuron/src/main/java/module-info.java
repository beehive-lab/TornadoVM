import uk.ac.manchester.tornado.runtime.TornadoBackendProvider;

module tornado.drivers.neuron {
    requires transitive tornado.api;
    requires transitive tornado.runtime;
    requires tornado.drivers.common;

    exports uk.ac.manchester.tornado.drivers.neuron;
    exports uk.ac.manchester.tornado.drivers.neuron.ffm;
    exports uk.ac.manchester.tornado.drivers.neuron.runtime;

    provides TornadoBackendProvider with uk.ac.manchester.tornado.drivers.neuron.NeuronTornadoDriverProvider;
}
