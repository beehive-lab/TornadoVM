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
package uk.ac.manchester.tornado.runtime.common;

import java.lang.reflect.Member;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * A thread-safe map from methods or fields to values, for maps that live as long as the JVM. The entries are kept
 * by the class that declares the member and go away with it. In a plain static map they would keep the class
 * loader of the application alive after the application has been unloaded.
 */
public final class MemberMap<M extends Member, V> {

    private final ClassValue<Map<M, V>> values = new ClassValue<>() {
        @Override
        protected Map<M, V> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    /** The value of {@code member}, or null if it has none or is not a member. */
    public V get(Object member) {
        return member instanceof Member m ? values.get(m.getDeclaringClass()).get(m) : null;
    }

    public boolean containsKey(Object member) {
        return get(member) != null;
    }

    public void put(M member, V value) {
        values.get(member.getDeclaringClass()).put(member, value);
    }

    public void remove(M member) {
        values.get(member.getDeclaringClass()).remove(member);
    }

    public V computeIfAbsent(M member, Function<? super M, ? extends V> function) {
        return values.get(member.getDeclaringClass()).computeIfAbsent(member, function);
    }
}
