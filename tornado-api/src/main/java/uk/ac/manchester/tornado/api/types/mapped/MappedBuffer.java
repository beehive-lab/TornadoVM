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
package uk.ac.manchester.tornado.api.types.mapped;

/**
 * Device data declared as a Java interface: its accessor methods name the members, and a {@link Schema}
 * gives their layout in one block of off-heap memory. An object of the interface is an allocation, made
 * by {@link Schema#allocate}; pass it to tasks and transfers like any TornadoVM array.
 *
 * <p>Accessors follow HAT's conventions: {@code T x()} and {@code void x(T)} for a member, {@code T x(long)}
 * and {@code void x(long, T)} for an element of an array member, and a getter returning a
 * {@link MappedStruct} interface for a nested struct (a view; structs have no setters).
 */
public interface MappedBuffer {
}
