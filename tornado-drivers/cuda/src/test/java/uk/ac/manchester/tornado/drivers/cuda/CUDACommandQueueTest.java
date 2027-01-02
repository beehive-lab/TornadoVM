/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.drivers.cuda;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;

import uk.ac.manchester.tornado.drivers.cuda.exceptions.CUDAException;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDADriverAPI;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDAHandles;

class CUDACommandQueueTest {

    @Test
    void markerWaitsForDependenciesBeforeRecording() throws CUDAException {
        long stream = 10L;
        long queue = CUDAHandles.register(new CUDAHandles.Queue(stream, 1L, 0, 0L));
        long first = CUDAHandles.register(new CUDAHandles.Event(20L, 0L));
        long second = CUDAHandles.register(new CUDAHandles.Event(30L, 0L));
        long marker = 0;
        try (MockedStatic<CUDADriverAPI> driver = mockStatic(CUDADriverAPI.class)) {
            marker = CUDACommandQueue.clEnqueueMarkerWithWaitList(queue, new long[] { 2, first, second });

            InOrder calls = inOrder(CUDADriverAPI.class);
            calls.verify(driver, () -> CUDADriverAPI.cuStreamWaitEvent(stream, 20L, 0));
            calls.verify(driver, () -> CUDADriverAPI.cuStreamWaitEvent(stream, 30L, 0));
            calls.verify(driver, () -> CUDADriverAPI.cuEventRecord(anyLong(), eq(stream)));
        } finally {
            CUDAHandles.release(marker);
            CUDAHandles.release(second);
            CUDAHandles.release(first);
            CUDAHandles.release(queue);
        }
    }
}
