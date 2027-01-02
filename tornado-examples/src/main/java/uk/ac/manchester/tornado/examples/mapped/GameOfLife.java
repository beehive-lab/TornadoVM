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
package uk.ac.manchester.tornado.examples.mapped;

import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid2D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.types.mapped.MappedBuffer;
import uk.ac.manchester.tornado.api.types.mapped.Schema;

/**
 * Conway's Game of Life over HAT's {@code CellGrid}: two length fields ({@code width}, {@code height}) and a
 * stride of 2, so one allocation holds two generations; each step reads one half and writes the other. The
 * grid stays on the device between steps.
 *
 * <p>
 * How to run:
 * </p>
 *
 * <pre>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.mapped.GameOfLife 1024 768 100
 * </pre>
 */
public class GameOfLife {

    /** The declaration of HAT's Life example, with {@code MappedBuffer} in place of {@code Buffer}. */
    public interface CellGrid extends MappedBuffer {
        byte ALIVE = (byte) 0xff;
        byte DEAD = 0x00;

        int width();

        int height();

        byte cell(long idx);

        void cell(long idx, byte b);

        Schema<CellGrid> SCHEMA = Schema.of(CellGrid.class, lifeData -> lifeData.arrayLen("width", "height").stride(2).array("cell"));
    }

    /** Cell (x, y) of generation {@code from} decides cell (x, y) of generation {@code to}. */
    public static void life(KernelContext context, CellGrid grid, int from, int to) {
        int x = context.globalIdx;
        int y = context.globalIdy;
        int w = grid.width();
        int h = grid.height();
        if (x < w && y < h) {
            long read = (long) from * w * h;
            int neighbours = 0;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if ((dx != 0 || dy != 0) && nx >= 0 && nx < w && ny >= 0 && ny < h && grid.cell(read + (long) ny * w + nx) == CellGrid.ALIVE) {
                        neighbours++;
                    }
                }
            }
            long at = (long) y * w + x;
            boolean alive = grid.cell(read + at) == CellGrid.ALIVE;
            grid.cell((long) to * w * h + at, (neighbours == 3 || (alive && neighbours == 2)) ? CellGrid.ALIVE : CellGrid.DEAD);
        }
    }

    /** The same rule on the JVM, through the same accessors. */
    static void lifeOnJvm(CellGrid grid, int from, int to) {
        int w = grid.width();
        int h = grid.height();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int neighbours = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int nx = x + dx;
                        int ny = y + dy;
                        if ((dx != 0 || dy != 0) && nx >= 0 && nx < w && ny >= 0 && ny < h && grid.cell((long) from * w * h + (long) ny * w + nx) == CellGrid.ALIVE) {
                            neighbours++;
                        }
                    }
                }
                long at = (long) y * w + x;
                boolean alive = grid.cell((long) from * w * h + at) == CellGrid.ALIVE;
                grid.cell((long) to * w * h + at, (neighbours == 3 || (alive && neighbours == 2)) ? CellGrid.ALIVE : CellGrid.DEAD);
            }
        }
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int w = args.length > 0 ? Integer.parseInt(args[0]) : 1024;
        int h = args.length > 1 ? Integer.parseInt(args[1]) : 768;
        int generations = args.length > 2 ? Integer.parseInt(args[2]) : 100;

        CellGrid grid = CellGrid.SCHEMA.allocate(w, h);
        CellGrid reference = CellGrid.SCHEMA.allocate(w, h);
        var random = new Random(7);
        for (int i = 0; i < w * h; i++) {
            byte cell = random.nextInt(4) == 0 ? CellGrid.ALIVE : CellGrid.DEAD;
            grid.cell(i, cell);
            reference.cell(i, cell);
        }

        // Two generations per execution: even reads half 0 and writes half 1, odd the other way round.
        var context = new KernelContext();
        var graph = new TaskGraph("life") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, grid) //
                .task("even", GameOfLife::life, context, grid, 0, 1) //
                .task("odd", GameOfLife::life, context, grid, 1, 0) //
                .transferToHost(DataTransferMode.UNDER_DEMAND, grid);
        var worker = new WorkerGrid2D((w + 15) / 16 * 16, (h + 15) / 16 * 16); // whole work-groups; the kernel skips the extra threads
        worker.setLocalWork(16, 16, 1);
        var scheduler = new GridScheduler();
        scheduler.addWorkerGrid("life.even", worker);
        scheduler.addWorkerGrid("life.odd", worker);

        try (var plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(scheduler);
            long start = System.nanoTime();
            TornadoExecutionResult last = null;
            for (int g = 0; g < generations; g += 2) {
                last = plan.execute();
            }
            last.transferToHost(grid);
            double ms = (System.nanoTime() - start) / 1e6;
            for (int g = 0; g < generations; g += 2) {
                lifeOnJvm(reference, 0, 1);
                lifeOnJvm(reference, 1, 0);
            }
            long differ = 0;
            for (long i = 0; i < (long) w * h; i++) {
                differ += grid.cell(i) == reference.cell(i) ? 0 : 1;
            }
            System.out.printf("GameOfLife %dx%d, %d generations: %.1f generations/s on the device, %d cells differ from the JVM %s%n", w, h, generations, generations / (ms / 1e3), differ,
                    differ == 0 ? "(ok)" : "(MISMATCH)");
        }
    }
}
