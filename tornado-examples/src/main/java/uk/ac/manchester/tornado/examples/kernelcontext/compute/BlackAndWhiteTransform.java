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
package uk.ac.manchester.tornado.examples.kernelcontext.compute;

import java.awt.image.BufferedImage;
import java.io.IOException;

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
 * Turns a colour picture into shades of grey. Each thread converts one pixel to its luma, as
 * defined by ITU-R BT.601 (0.299 red, 0.587 green, 0.114 blue), in 8-bit fixed point.
 * <p>
 * How to run? Without arguments it converts a drawn test picture.
 * </p>
 * <code>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.kernelcontext.compute.BlackAndWhiteTransform [input] [output.png]
 * </code>
 */
public class BlackAndWhiteTransform {

    private static int toGrey(int pixel) {
        int luma = (77 * (pixel >> 16 & 0xFF) + 150 * (pixel >> 8 & 0xFF) + 29 * (pixel & 0xFF)) >> 8;
        return pixel & 0xFF000000 | luma * 0x010101;
    }

    private static void greyKernel(KernelContext context, IntArray colour, IntArray grey) {
        grey.set(context.globalIdx, toGrey(colour.get(context.globalIdx)));
    }

    public static void main(String[] args) throws IOException, TornadoExecutionPlanException {
        BufferedImage picture = ExampleImages.open(args);
        IntArray colour = ExampleImages.pixels(picture);
        IntArray grey = new IntArray(colour.getSize());

        TaskGraph graph = new TaskGraph("image") //
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, colour) //
                .task("grey", BlackAndWhiteTransform::greyKernel, new KernelContext(), colour, grey) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, grey);
        WorkerGrid1D worker = new WorkerGrid1D(colour.getSize());
        worker.setLocalWork(WorkGroups.sizeFor(colour.getSize(), 256), 1, 1);
        GridScheduler grid = new GridScheduler("image.grey", worker);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid).withPreCompilation();
            long start = System.nanoTime();
            plan.execute();
            System.out.printf("TornadoVM : %.3f ms%n", (System.nanoTime() - start) / 1e6);
        }

        int wrong = 0;
        for (int i = 0; i < colour.getSize(); i++) {
            wrong += grey.get(i) == toGrey(colour.get(i)) ? 0 : 1;
        }
        System.out.println("Validation: " + (wrong == 0 ? "passed" : "FAILED for " + wrong + " pixels"));
        ExampleImages.save(grey, picture.getWidth(), picture.getHeight(), args, "tornadovm-grey.png");
    }
}
