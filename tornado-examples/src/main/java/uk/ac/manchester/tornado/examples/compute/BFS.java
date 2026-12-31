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
package uk.ac.manchester.tornado.examples.compute;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.examples.utils.WorkGroups;

/**
 * Breadth-first search: the number of edges on the shortest path from vertex 0 to every vertex of
 * an undirected graph.
 * <p>
 * The graph is stored as adjacency lists packed into one array (compressed sparse rows). The device
 * runs one level per execution. Each thread owns a vertex, and a vertex not yet reached looks for a
 * neighbour on the current level ("bottom-up" search: Beamer, Asanovic and Patterson,
 * "Direction-Optimizing Breadth-First Search", SC 2012). A thread writes only its own vertex, so no
 * atomics are needed. The search ends when a level reaches nothing new.
 * </p>
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.compute.BFS [vertices]
 * </code>
 */
public class BFS {

    private static final int UNREACHED = -1;
    private static final int EDGES_PER_VERTEX = 4;

    /** Slots of the array that the host and the device use to talk to each other. */
    private static final int LEVEL = 0;
    private static final int PROGRESS = 1;

    private static void levelKernel(KernelContext context, IntArray firstEdge, IntArray neighbours, IntArray distance, IntArray control) {
        int vertex = context.globalIdx;
        if (distance.get(vertex) == UNREACHED) {
            int level = control.get(LEVEL);
            int reached = 0;
            for (int edge = firstEdge.get(vertex); edge < firstEdge.get(vertex + 1); edge++) {
                if (distance.get(neighbours.get(edge)) == level) {
                    reached = 1;
                }
            }
            if (reached == 1) {
                distance.set(vertex, level + 1);
                control.set(PROGRESS, 1);
            }
        }
    }

    private static int[] searchSequential(IntArray firstEdge, IntArray neighbours, int vertices) {
        int[] distance = new int[vertices];
        Arrays.fill(distance, UNREACHED);
        distance[0] = 0;
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(0);
        while (!queue.isEmpty()) {
            int vertex = queue.remove();
            for (int edge = firstEdge.get(vertex); edge < firstEdge.get(vertex + 1); edge++) {
                int neighbour = neighbours.get(edge);
                if (distance[neighbour] == UNREACHED) {
                    distance[neighbour] = distance[vertex] + 1;
                    queue.add(neighbour);
                }
            }
        }
        return distance;
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int vertices = args.length > 0 ? Integer.parseInt(args[0]) : 1 << 18;

        // Random undirected edges; each appears in the lists of both its ends.
        int edges = vertices * EDGES_PER_VERTEX;
        int[] from = new int[edges];
        int[] to = new int[edges];
        int[] degree = new int[vertices];
        Random random = new Random(2012);
        for (int e = 0; e < edges; e++) {
            from[e] = random.nextInt(vertices);
            to[e] = random.nextInt(vertices);
            degree[from[e]]++;
            degree[to[e]]++;
        }
        IntArray firstEdge = new IntArray(vertices + 1);
        firstEdge.set(0, 0);
        for (int v = 0; v < vertices; v++) {
            firstEdge.set(v + 1, firstEdge.get(v) + degree[v]);
        }
        IntArray neighbours = new IntArray(2 * edges);
        for (int e = 0; e < edges; e++) {
            neighbours.set(firstEdge.get(from[e]) + --degree[from[e]], to[e]);
            neighbours.set(firstEdge.get(to[e]) + --degree[to[e]], from[e]);
        }

        IntArray distance = new IntArray(vertices);
        distance.init(UNREACHED);
        distance.set(0, 0);
        IntArray control = new IntArray(2);

        TaskGraph graph = new TaskGraph("bfs") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, firstEdge, neighbours, distance) //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, control) //
                .task("level", BFS::levelKernel, new KernelContext(), firstEdge, neighbours, distance, control) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, distance, control);
        WorkerGrid1D worker = new WorkerGrid1D(vertices);
        worker.setLocalWork(WorkGroups.sizeFor(vertices, 256), 1, 1);
        GridScheduler grid = new GridScheduler("bfs.level", worker);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid);
            int level = 0;
            do {
                control.set(LEVEL, level++);
                control.set(PROGRESS, 0);
                plan.execute();
            } while (control.get(PROGRESS) == 1);

            int[] expected = searchSequential(firstEdge, neighbours, vertices);
            int wrong = 0;
            int reached = 0;
            for (int v = 0; v < vertices; v++) {
                wrong += distance.get(v) == expected[v] ? 0 : 1;
                reached += distance.get(v) == UNREACHED ? 0 : 1;
            }
            System.out.printf("Reached %d of %d vertices, the farthest %d edges away%n", reached, vertices, level - 1);
            System.out.println("Validation: " + (wrong == 0 ? "passed" : "FAILED for " + wrong + " vertices"));
        }
    }
}
