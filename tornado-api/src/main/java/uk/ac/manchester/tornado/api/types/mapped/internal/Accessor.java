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

import java.lang.reflect.Method;

import uk.ac.manchester.tornado.api.types.mapped.layout.MemberDescriptor;

/**
 * An accessor method bound to its member.
 *
 * @param type
 *     the member's Java type: a value type, or the struct interface of a view
 * @param variable
 *     for a variable-length array, its position among the buffer's variable-length arrays; -1 otherwise
 */
public record Accessor(Method method, MemberDescriptor member, Class<?> type, int variable) {
}
