open module tornado.coreai {
    requires transitive tornado.api;
    requires tornado.runtime;

    exports uk.ac.manchester.tornado.coreai;
    exports uk.ac.manchester.tornado.coreai.provider;

    provides uk.ac.manchester.tornado.runtime.library.spi.TornadoLibraryProvider with //
            uk.ac.manchester.tornado.coreai.provider.CoreAILibraryProvider;
}
