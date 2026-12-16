/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package uk.ac.manchester.tornado.portable.parquet;

import java.lang.module.Configuration;
import java.lang.module.ModuleFinder;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Picks the host tier's {@link HostReader}. An SDK carries Hardwood, its Snappy and Zstandard
 * codecs (JNI libraries) and the reader built on them in {@code share/java/tornado-parquet}, apart
 * from the modules every TornadoVM application runs with: they are defined in a module layer of
 * their own, on the first host read, so an application keeps whatever versions of those libraries
 * it brings itself. Without that directory (TornadoVM taken from Maven, say) the host tier reads
 * through parquet-java ({@link ParquetJavaReader}).
 */
final class HostReaders {

    /** The directory, beside {@code share/java/tornado}, that holds the layer's jars. */
    static final String LAYER_DIRECTORY = "tornado-parquet";
    static final String READER_MODULE = "tornado.portable.parquet.hardwood";
    static final String READER_CLASS = "uk.ac.manchester.tornado.portable.parquet.hardwood.HardwoodReader";
    /** Modules of the layer that call native code: the codecs, and Hardwood's libdeflate. */
    private static final List<String> NATIVE_MODULES = List.of("com.github.luben.zstd_jni", "snappy.java", "dev.hardwood.core");

    private HostReaders() {
    }

    private static final class Holder {
        static final HostReader READER = load();
    }

    /** The host tier's reader, chosen once. */
    static HostReader reader() {
        return Holder.READER;
    }

    private static HostReader load() {
        Optional<Path> directory = layerDirectory();
        if (directory.isEmpty()) {
            return new ParquetJavaReader();
        }
        try {
            return fromLayer(directory.get());
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("tier C: cannot load the Hardwood reader from " + directory.get(), e);
        }
    }

    /** {@code share/java/tornado-parquet}, found from where this class was loaded, if it is there. */
    static Optional<Path> layerDirectory() {
        try {
            CodeSource source = HostReaders.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return Optional.empty();
            }
            Path modules = Path.of(source.getLocation().toURI()).getParent();
            if (modules == null || modules.getParent() == null) {
                return Optional.empty();
            }
            Path directory = modules.resolveSibling(LAYER_DIRECTORY);
            return Files.isDirectory(directory) ? Optional.of(directory) : Optional.empty();
        } catch (URISyntaxException | IllegalArgumentException | SecurityException e) {
            return Optional.empty();
        }
    }

    private static HostReader fromLayer(Path directory) throws ReflectiveOperationException {
        Module self = HostReaders.class.getModule();
        ModuleLayer parent = self.getLayer() != null ? self.getLayer() : ModuleLayer.boot();
        ModuleFinder finder = ModuleFinder.of(directory);
        // zstd-jni is an explicit module nothing requires, so it is a root; the automatic modules
        // (the reader, Hardwood, snappy-java) are all resolved with the reader
        Configuration configuration = parent.configuration().resolve(finder, ModuleFinder.of(), Set.of(READER_MODULE, NATIVE_MODULES.get(0)));
        ModuleLayer.Controller controller = ModuleLayer.defineModulesWithOneLoader(configuration, List.of(parent), HostReaders.class.getClassLoader());
        enableNativeAccess(controller);
        ClassLoader loader = controller.layer().findLoader(READER_MODULE);
        Class<?> reader = Class.forName(READER_CLASS, true, loader);
        return (HostReader) reader.getDeclaredConstructor().newInstance();
    }

    /**
     * Lets the layer's native modules call native code without a warning: {@code Controller.enableNativeAccess}, from JDK
     * 22; on JDK 21 their native calls are not restricted.
     */
    private static void enableNativeAccess(ModuleLayer.Controller controller) throws IllegalAccessException {
        Method enable;
        try {
            enable = ModuleLayer.Controller.class.getMethod("enableNativeAccess", Module.class);
        } catch (NoSuchMethodException e) {
            return;
        }
        for (String name : NATIVE_MODULES) {
            Optional<Module> module = controller.layer().findModule(name);
            if (module.isPresent()) {
                try {
                    enable.invoke(controller, module.get());
                } catch (InvocationTargetException e) {
                    throw new IllegalStateException("tier C: cannot grant native access to " + name, e.getCause());
                }
            }
        }
    }
}
