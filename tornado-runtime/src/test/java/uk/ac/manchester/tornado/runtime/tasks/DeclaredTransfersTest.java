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
package uk.ac.manchester.tornado.runtime.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.api.common.Access;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;

public class DeclaredTransfersTest {

    @Test
    public void accessFollowsTheDirectionOfTheCopies() {
        DeclaredTransfers transfers = new DeclaredTransfers();
        int[] in = new int[1];
        int[] out = new int[1];
        int[] both = new int[1];
        transfers.addInput(DataTransferMode.FIRST_EXECUTION, in);
        transfers.addInput(DataTransferMode.EVERY_EXECUTION, both);
        assertEquals(Access.READ_ONLY, transfers.accessOf(both));

        transfers.addOutput(DataTransferMode.EVERY_EXECUTION, both);
        transfers.addOutput(DataTransferMode.EVERY_EXECUTION, out);
        assertEquals(Access.READ_ONLY, transfers.accessOf(in));
        assertEquals(Access.WRITE_ONLY, transfers.accessOf(out));
        assertEquals(Access.READ_WRITE, transfers.accessOf(both));
        assertEquals(Access.NONE, transfers.accessOf(new int[1]));
    }

    @Test
    public void accessIsFoundForAnEqualObject() {
        DeclaredTransfers transfers = new DeclaredTransfers();
        transfers.addInput(DataTransferMode.FIRST_EXECUTION, List.of(1, 2));
        assertEquals(Access.READ_ONLY, transfers.accessOf(List.of(1, 2)));
        assertFalse(transfers.declares(List.of(1, 2)), "declares() compares instances");
    }

    @Test
    public void onlyTheModesThatCopyOnTheirOwnAreStreamed() {
        DeclaredTransfers transfers = new DeclaredTransfers();
        transfers.addInput(DataTransferMode.FIRST_EXECUTION, "first");
        transfers.addInput(DataTransferMode.EVERY_EXECUTION, "every");
        transfers.addInput(DataTransferMode.UNDER_DEMAND, "demandIn");
        transfers.addOutput(DataTransferMode.EVERY_EXECUTION, "out");
        transfers.addOutput(DataTransferMode.UNDER_DEMAND, "demandOut");

        assertEquals(List.of("every"), transfers.streamIn());
        assertEquals(List.of("out"), transfers.streamOut());
        assertEquals(List.of("demandIn", "demandOut"), transfers.underDemand());
        assertTrue(transfers.isCopiedOutUnderDemand("demandOut"));
        assertFalse(transfers.isCopiedOutUnderDemand("demandIn"));
    }

    @Test
    public void aSnapshotCannotBeChanged() {
        DeclaredTransfers transfers = new DeclaredTransfers();
        transfers.addInput(DataTransferMode.FIRST_EXECUTION, "in");
        DeclaredTransfers snapshot = transfers.snapshot();
        assertEquals(Access.READ_ONLY, snapshot.accessOf("in"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.addInput(DataTransferMode.FIRST_EXECUTION, "other"));
    }
}
