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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import uk.ac.manchester.tornado.api.types.mapped.MappedSchemaException;
import uk.ac.manchester.tornado.api.types.mapped.Schema;

/** Records a schema's declarations ({@link Nodes}) for one interface, checking each against its accessors. */
public final class SchemaBuilder implements Schema.Builder {

    private final Class<?> type;
    private final List<Nodes.Node> nodes = new ArrayList<>();

    public SchemaBuilder(Class<?> type) {
        this.type = type;
    }

    /** The declarations so far, in memory order. */
    public List<Nodes.Node> nodes() {
        return List.copyOf(nodes);
    }

    private boolean declared(String name) {
        return nodes.stream().anyMatch(n -> n instanceof Nodes.Field f && f.name().equals(name));
    }

    @Override
    public Schema.Builder field(String name) {
        nodes.add(valueField(name, false));
        return this;
    }

    private Nodes.Field valueField(String name, boolean atomic) {
        var memberType = AccessorMethods.memberType(type, name);
        if (!MemberTypes.isValue(memberType)) {
            throw new MappedSchemaException(type.getName() + "." + name + " is a struct: declare it with field(\"" + name + "\", s -> ...)");
        }
        return new Nodes.Field(name, memberType, atomic);
    }

    @Override
    public Schema.Builder fields(String... names) {
        for (var name : names) {
            field(name);
        }
        return this;
    }

    @Override
    public Schema.Builder atomic(String name) {
        var field = valueField(name, true);
        if (field.type() != int.class) {
            throw new MappedSchemaException(type.getName() + "." + name + " is declared atomic: it must be an int");
        }
        nodes.add(field);
        return this;
    }

    @Override
    public Schema.Builder field(String name, Consumer<Schema.Builder> struct) {
        nodes.add(structNode(name, struct));
        return this;
    }

    private Nodes.Struct structNode(String name, Consumer<Schema.Builder> members) {
        var memberType = AccessorMethods.memberType(type, name);
        if (MemberTypes.isValue(memberType)) {
            throw new MappedSchemaException(type.getName() + "." + name + " is a " + memberType.getSimpleName() + ", not a struct");
        }
        var inner = new SchemaBuilder(memberType);
        members.accept(inner);
        return new Nodes.Struct(name, memberType, inner.nodes);
    }

    @Override
    public Schema.Builder fields(String name1, String name2, Consumer<Schema.Builder> struct) {
        var first = structNode(name1, struct);
        var second = AccessorMethods.memberType(type, name2);
        if (!second.equals(first.type())) {
            throw new MappedSchemaException(type.getName() + ": fields " + name1 + " and " + name2 + " have different types (" + first.type().getSimpleName() + ", " + second.getSimpleName() + ")");
        }
        nodes.add(first);
        nodes.add(new Nodes.Struct(name2, second, first.members()));
        return this;
    }

    @Override
    public Schema.Builder pad(long bytes) {
        if (bytes <= 0) {
            throw new MappedSchemaException("pad(" + bytes + ")");
        }
        nodes.add(new Nodes.Pad(bytes));
        return this;
    }

    @Override
    public Schema.Builder array(String name, long length) {
        return addArray(name, length, List.of(), 1, null);
    }

    @Override
    public Schema.Builder array(String name, long length, Consumer<Schema.Builder> element) {
        return addArray(name, length, List.of(), 1, element);
    }

    private Schema.Builder addArray(String name, long length, List<String> lengthFields, long unit, Consumer<Schema.Builder> element) {
        if (length < 0 && length != Nodes.VARIABLE) {
            throw new MappedSchemaException("array length " + length);
        }
        var memberType = AccessorMethods.memberType(type, name);
        if (element == null && !MemberTypes.isValue(memberType)) {
            throw new MappedSchemaException(type.getName() + "." + name + " holds structs: declare it with array(\"" + name + "\", n, s -> ...)");
        }
        Nodes.Node elementNode = element == null ? new Nodes.Field(name, memberType, false) : structNode(name, element);
        nodes.add(new Nodes.Array(name, length, lengthFields, unit, elementNode));
        return this;
    }

    @Override
    public Schema.ArrayBuilder arrayLen(List<String> lengthFields) {
        for (var f : lengthFields) {
            var t = AccessorMethods.memberType(type, f);
            if (t != int.class && t != long.class) {
                throw new MappedSchemaException(type.getName() + "." + f + " is a length field: it must be int or long");
            }
            if (!declared(f)) {
                field(f);
            }
        }
        var fields = List.copyOf(lengthFields);
        return new Schema.ArrayBuilder() {
            private long unit = 1;

            @Override
            public Schema.ArrayBuilder stride(int k) {
                if (k <= 0) {
                    throw new MappedSchemaException("stride(" + k + ")");
                }
                unit = k;
                return this;
            }

            @Override
            public Schema.ArrayBuilder pad(long bytes) {
                SchemaBuilder.this.pad(bytes);
                return this;
            }

            @Override
            public Schema.Builder array(String name) {
                return addArray(name, Nodes.VARIABLE, fields, unit, null);
            }

            @Override
            public Schema.Builder array(String name, Consumer<Schema.Builder> element) {
                return addArray(name, Nodes.VARIABLE, fields, unit, element);
            }
        };
    }
}
