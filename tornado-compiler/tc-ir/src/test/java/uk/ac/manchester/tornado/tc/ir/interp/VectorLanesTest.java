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
package uk.ac.manchester.tornado.tc.ir.interp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.ir.IrParser;

/** The interpreter reads and replaces the lanes of a vector, and traps when the index is not one of its lanes. */
public class VectorLanesTest {

    private static final String READ = "  %r = tornado.vector.lane_at(%v, %i) : i32\n";
    private static final String REPLACE = "  %w = tornado.vector.insert_at(%v, %i, %c) : vec<4 x i32>\n  %r = tornado.vector.lane_at(%w, %i) : i32\n";

    @Test
    public void testLanesOfTheVector() {
        for (long lane = 0; lane < 4; lane++) {
            assertEquals(new Interpreter.Outcome.Returned(10 + lane), run(READ, lane));
            assertEquals(new Interpreter.Outcome.Returned(99L), run(REPLACE, lane));
        }
    }

    @Test
    public void testOtherLanesTrap() {
        for (long lane : new long[] { -1, 4, 15, 16, Integer.MAX_VALUE, Integer.MIN_VALUE }) {
            assertInstanceOf(Interpreter.Outcome.Trapped.class, run(READ, lane), "read lane " + lane);
            assertInstanceOf(Interpreter.Outcome.Trapped.class, run(REPLACE, lane), "replace lane " + lane);
        }
    }

    private static Interpreter.Outcome run(String body, long lane) {
        var text = "device @f(%i: i32) -> i32 {\n^entry:\n  %a = const 10 : i32\n  %b = const 11 : i32\n  %d = const 12 : i32\n  %e = const 13 : i32\n  %c = const 99 : i32\n"
                + "  %v = tornado.vector.make(%a, %b, %d, %e) : vec<4 x i32>\n" + body + "  ret %r\n}\n";
        var thread = Interpreter.Thread.of(new long[] { 0, 0, 0 }, new long[] { 1, 1, 1 }, new long[] { 1, 1, 1 });
        return new Interpreter().run(IrParser.parseModule(text).functions().get(0), new ArrayList<>(List.of(lane)), thread, 100);
    }
}
