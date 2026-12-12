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
package uk.ac.manchester.tornado.api.types.mapped.internal;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.MappedSchemaException;
import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor;

/**
 * Host objects as {@link Proxy} instances whose handler reads and writes the memory at the offsets of the
 * layout. Indexed accessors are bounds-checked; default methods run.
 */
final class ProxyHostAccessors implements HostAccessors {

    static final ProxyHostAccessors INSTANCE = new ProxyHostAccessors();

    /** A struct's members are all in its one segment, at offsets from the struct's start. */
    private static final long[] STRUCT_BASES = { 0 };

    private ProxyHostAccessors() {
    }

    /**
     * The handler of a buffer or struct view: the memory, where this object starts in it, where each segment
     * of the buffer starts and the element count of each variable-length array.
     */
    private record Handler(PlannedLayout layout, Storage storage, long base, Map<Method, Accessor> table, long[] bases, long[] counts) implements InvocationHandler {

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            var a = table.get(method);
            if (a == null) {
                return objectMethod(proxy, method, args);
            }
            var member = a.member();
            long at = base + bases[member.segment()] + member.offset();
            var data = storage.data();
            return switch (member.access()) {
                case GET -> MemberTypes.read(a.type(), data, at);
                case SET -> {
                    if (member.role() == MemberDescriptor.Role.LENGTH) {
                        throw new UnsupportedOperationException(method.getName() + " is a length field of " + layout.root().getSimpleName() + ": it is set by allocate() and fixes the layout");
                    }
                    MemberTypes.write(a.type(), data, at, args[0]);
                    yield null;
                }
                case GET_AT -> MemberTypes.read(a.type(), data, element(a, at, (long) args[0]));
                case SET_AT -> {
                    MemberTypes.write(a.type(), data, element(a, at, (long) args[0]), args[1]);
                    yield null;
                }
                case VIEW -> view(a.type(), at);
                case VIEW_AT -> view(a.type(), element(a, at, (long) args[0]));
            };
        }

        private Object objectMethod(Object proxy, Method method, Object[] args) throws Throwable {
            return switch (method.getName()) {
                case "hashCode" -> System.identityHashCode(storage.data()) * 31 + Long.hashCode(base);
                case "equals" -> args[0] != null && handler(args[0]).filter(h -> h.storage.data() == storage.data() && h.base == base).isPresent();
                case "toString" -> method.getDeclaringClass() == Object.class ? layout.root().getSimpleName() + "@" + base : InvocationHandler.invokeDefault(proxy, method, args);
                default -> {
                    if (method.isDefault()) {
                        yield invokeDefault(proxy, method, args);
                    }
                    throw new UnsupportedOperationException(method.toString());
                }
            };
        }

        /**
         * Runs a default method. {@link InvocationHandler#invokeDefault} needs the interface to be accessible
         * here, which a package-private one is not; its package is then entered with a private lookup, which
         * works when the package is open to tornado.api (always so on the class path).
         */
        private static Object invokeDefault(Object proxy, Method method, Object[] args) throws Throwable {
            var declaring = method.getDeclaringClass();
            if (isPublic(declaring)) {
                return InvocationHandler.invokeDefault(proxy, method, args);
            }
            MethodHandle target;
            try {
                var lookup = MethodHandles.privateLookupIn(declaring, MethodHandles.lookup());
                target = lookup.findSpecial(declaring, method.getName(), MethodType.methodType(method.getReturnType(), method.getParameterTypes()), declaring);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(declaring.getName() + "." + method.getName() + " is a default method of an interface tornado.api cannot reach:"
                        + " make the interface public, or open its package to tornado.api", e);
            }
            var all = new Object[1 + (args == null ? 0 : args.length)];
            all[0] = proxy;
            if (args != null) {
                System.arraycopy(args, 0, all, 1, args.length);
            }
            return target.invokeWithArguments(all);
        }

        /** Whether {@code c} and every class enclosing it are public. */
        private static boolean isPublic(Class<?> c) {
            for (var e = c; e != null; e = e.getEnclosingClass()) {
                if (!Modifier.isPublic(e.getModifiers())) {
                    return false;
                }
            }
            return true;
        }

        private long element(Accessor a, long at, long index) {
            var member = a.member();
            Objects.checkIndex(index, member.length() == MemberDescriptor.VARIABLE ? counts[a.variable()] : member.length());
            return at + index * member.stride();
        }

        private Object view(Class<?> type, long at) {
            return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, new Handler(layout, storage, at, layout.accessors(type), STRUCT_BASES, counts));
        }
    }

    @Override
    public <T extends MappedBuffer> T buffer(PlannedLayout layout, Class<T> type, Storage storage) {
        var data = storage.data();
        // Segment by segment: a variable-length array's length fields are before it, so where they are is known.
        var variables = layout.variables();
        var counts = new long[variables.size()];
        var bases = new long[variables.size() + 1];
        var lengths = new long[layout.lengthFieldCount()];
        int k = 0;
        for (int j = 0; j < variables.size(); j++) {
            var v = variables.get(j);
            long count = v.unit();
            for (var field : v.lengthFields()) {
                long at = bases[field.member().segment()] + field.member().offset();
                if (at + field.member().type().byteSize() > data.byteSize()) {
                    throw new MappedSchemaException(data.byteSize() + " bytes are too few for " + type.getName() + ": its length field " + field.method().getName() + " is at byte " + at);
                }
                long n = readLength(field, data, at);
                if (n < 0) {
                    throw new MappedSchemaException(type.getName() + "." + field.method().getName() + " is " + n);
                }
                lengths[k++] = n;
                count = Math.multiplyExact(count, n);
            }
            counts[j] = count;
            bases[j + 1] = Math.addExact(bases[j] + v.offset(), Math.multiplyExact(count, v.elementBytes()));
        }
        long needed = layout.byteSize(lengths);
        if (data.byteSize() < needed) {
            throw new MappedSchemaException(data.byteSize() + " bytes are too few for " + type.getName() + " (" + needed + " needed)");
        }
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, new Handler(layout, storage, 0, layout.accessors(type), bases, counts)));
    }

    private static long readLength(Accessor field, MemorySegment data, long at) {
        return field.type() == int.class ? data.get(ValueLayout.JAVA_INT_UNALIGNED, at) : data.get(ValueLayout.JAVA_LONG_UNALIGNED, at);
    }

    private static Optional<Handler> handler(Object object) {
        if (object != null && Proxy.isProxyClass(object.getClass()) && Proxy.getInvocationHandler(object) instanceof Handler h) {
            return Optional.of(h);
        }
        return Optional.empty();
    }

    @Override
    public Optional<Storage> storage(Object object) {
        return handler(object).map(Handler::storage);
    }

    @Override
    public boolean isBuffer(Object object) {
        return object instanceof MappedBuffer && handler(object).filter(h -> h.base == 0 && h.table == h.layout.accessors(h.layout.root())).isPresent();
    }
}
