/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2013-2022, 2024, APT Group, Department of Computer Science,
 * The University of Manchester. All rights reserved.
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
package uk.ac.manchester.tornado.runtime.common;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import uk.ac.manchester.tornado.api.TornadoSetting;
import uk.ac.manchester.tornado.api.internal.options.OptionRegistry;
import uk.ac.manchester.tornado.api.internal.options.OptionResolver;
import uk.ac.manchester.tornado.api.internal.options.PropertiesFileSource;
import uk.ac.manchester.tornado.api.options.Option;

/**
 * Access to TornadoVM's configuration through {@link uk.ac.manchester.tornado.api.runtime.TornadoRuntimeProvider}. Reads
 * the way every option is read, through {@link OptionResolver#global()}: {@code -D} system properties first, then
 * {@code $TORNADOVM_HOME/etc/tornado.properties}.
 */
public final class Tornado implements TornadoSetting {

    /**
     * Root directory for TornadoVM's settings file and on-disk caches. Resolved from the
     * {@code tornado.home} system property, then the {@code TORNADOVM_HOME} environment variable (set
     * by the SDK), and finally {@code ~/.tornadovm}, so that an application using TornadoVM purely as
     * Maven dependencies, with no SDK installed, still gets a valid location.
     */
    public static String getTornadoHome() {
        return OptionResolver.tornadoHome();
    }

    @Override
    public void setTornadoProperty(String key, String value) {
        OptionRegistry.catalog().checkSetAtRunTime(key, value).ifPresent(OptionResolver::warn);
        System.setProperty(key, value);
    }

    @Override
    public String getTornadoProperty(String key) {
        return lookup(key).orElse(null);
    }

    @Override
    public String getTornadoProperty(String key, String defaultValue) {
        return lookup(key).orElse(defaultValue);
    }

    /**
     * The text of a key. For an option, also under its former names, the way the option itself is read.
     */
    private static Optional<String> lookup(String key) {
        OptionResolver resolver = OptionResolver.global();
        return OptionRegistry.catalog().find(key).<Optional<String>> map(resolver::text).orElseGet(() -> resolver.source().lookup(key));
    }

    /**
     * Adds the properties of a file that are not already set, as if they had been given with {@code -D}. An option
     * already set with {@code -D} under any of its names keeps that setting.
     */
    @Override
    public void loadTornadoProperty(String filename) {
        PropertiesFileSource file = PropertiesFileSource.load(Path.of(filename), OptionResolver::warn);
        OptionRegistry registry = OptionRegistry.catalog();
        for (String key : file.keys()) {
            List<String> names = registry.find(key).map(Tornado::names).orElse(List.of(key));
            if (names.stream().allMatch(name -> System.getProperty(name) == null)) { // check-flags: allow options-file plumbing
                file.lookup(key).ifPresent(value -> System.setProperty(key, value)); // check-flags: allow options-file plumbing
            }
        }
    }

    private static List<String> names(Option<?> option) {
        List<String> names = new ArrayList<>();
        names.add(option.key());
        option.deprecations().forEach(deprecated -> names.add(deprecated.key()));
        return names;
    }
}
