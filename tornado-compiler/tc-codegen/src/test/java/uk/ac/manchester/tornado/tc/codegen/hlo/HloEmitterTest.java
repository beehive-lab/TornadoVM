/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.tc.codegen.hlo;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;

public class HloEmitterTest {

    private static final String INCREMENT = """
            kernel @K.increment(%a: array<i8>, %i: i64) -> void {
            ^entry:
              %v = array.load %a[%i] : i8
              %one = const 1 : i8
              %w = add %v, %one : i8
              array.store %a[%i], %w
              ret
            }
            """;

    private static String increment(long length) {
        var one = new long[] { 1, 1, 1 };
        return HloEmitter.emit(IrParser.parseFunction(INCREMENT), "increment", one, one, null, HloArguments.of(Map.of(0, length)), true, HloTarget.XLA).text();
    }

    /** The index stays 64 bits wide where the array has elements that 32 bits do not reach. */
    @Test
    public void indicesOfALongArrayAreNotNarrowed() {
        assertFalse(increment((1L << 31) + 64).contains("s32"), increment((1L << 31) + 64));
        assertFalse(increment(1L << 31).contains("s32"));
        assertTrue(increment(1024).contains("s32"));
    }

    /** The lanes are a dimension in memory: whole vectors are read and written without an index for each element. */
    @Test
    public void vectorsAreDense() {
        var text = HloEmitter.emit(IrParser.parseFunction("""
                kernel @K.twice(%a: array<f32>, %b: array<f32>) -> void {
                ^entry:
                  %id = tornado.thread_id.global<dim = 0>() : i32
                  %four = const 4 : i32
                  %i = mul %id, %four : i32
                  %v = array.load %a[%i] : vec<4 x f32>
                  %w = fadd %v, %v : vec<4 x f32>
                  array.store %b[%i], %w
                  ret
                }
                """), "twice", new long[] { 16, 1, 1 }, new long[] { 16, 1, 1 }, null, HloArguments.of(Map.of(0, 64L, 1, 64L)), true, HloTarget.XLA).text();
        assertTrue(text.contains("f32[16,4]"), text);
        assertFalse(text.contains("gather") || text.contains("scatter") || text.contains("select") || text.contains("pad("), text);
    }

    /** A lane read back from the vector it was put in is the value itself. */
    @Test
    public void lanesOfAMadeVectorAreNotCopied() {
        var text = HloEmitter.emit(IrParser.parseFunction("""
                kernel @K.lanes(%a: array<f32>) -> void {
                ^entry:
                  %id = tornado.thread_id.global<dim = 0>() : i32
                  %x = array.load %a[%id] : f32
                  %y = fadd %x, %x : f32
                  %v = tornado.vector.make(%x, %y) : vec<2 x f32>
                  %one = const 1 : i32
                  %w = tornado.vector.insert_at(%v, %one, %x) : vec<2 x f32>
                  %l = tornado.vector.lane<lane = 1>(%w) : f32
                  %m = tornado.vector.lane_at(%v, %one) : f32
                  %z = fmul %l, %m : f32
                  array.store %a[%id], %z
                  ret
                }
                """), "lanes", new long[] { 16, 1, 1 }, new long[] { 16, 1, 1 }, null, HloArguments.of(Map.of(0, 16L)), true, HloTarget.XLA).text();
        assertFalse(text.contains("concatenate") || text.contains("slice"), text);
    }

    /** A value of one dimension is repeated along the other also where only a part of the grid stores. */
    @Test
    public void partsOfAnAxisAreTheSameAxis() {
        for (var target : HloTarget.values()) {
            var text = HloEmitter.emit(IrParser.parseFunction("""
                    kernel @K.repeat(%a: array<f32>, %b: array<f32>) -> void {
                    ^entry:
                      %x = tornado.thread_id.global<dim = 0>() : i32
                      %y = tornado.thread_id.global<dim = 1>() : i32
                      %six = const 6 : i32
                      %in = icmp.slt %x, %six : i1
                      cond_br %in, ^store, ^end
                    ^store:
                      %row = mul %y, %six : i32
                      %i = add %row, %x : i32
                      %v = array.load %a[%x] : f32
                      array.store %b[%i], %v
                      br ^end
                    ^end:
                      ret
                    }
                    """), "repeat", new long[] { 8, 4, 1 }, new long[] { 4, 4, 1 }, null, HloArguments.of(Map.of(0, 6L, 1, 24L)), true, target).text();
            assertFalse(text.contains("{-1}"), text);
        }
    }
}
