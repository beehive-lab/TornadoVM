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
 * A union inside a {@link MappedBuffer}: a {@link MappedStruct} whose members all start at its first byte,
 * HAT's {@code Union}. It is as large as its largest member. Reading a member other than the one last
 * written reinterprets the bytes, as in C.
 */
public interface MappedUnion extends MappedStruct {
}
