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

import java.util.Random;

import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.exceptions.TornadoExecutionPlanException;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.examples.utils.WorkGroups;

/**
 * Prices European call and put options with the closed-form solution of F. Black and M. Scholes,
 * "The Pricing of Options and Corporate Liabilities", Journal of Political Economy, 1973.
 * <p>
 * Each thread prices one option. The normal distribution function is computed from the error
 * function, with formula 7.1.26 of Abramowitz and Stegun, "Handbook of Mathematical Functions".
 * The put price follows from the call price by put-call parity.
 * </p>
 * <p>
 * How to run?
 * </p>
 * <code>
 * tornado -m tornado.examples/uk.ac.manchester.tornado.examples.compute.BlackScholes [options]
 * </code>
 */
public class BlackScholes {

    private static final float RATE = 0.03f;
    private static final float VOLATILITY = 0.25f;
    private static final int RUNS = 100;

    private static float normalCdf(float x) {
        float z = TornadoMath.abs(x) * 0.70710678f;
        float t = 1.0f / (1.0f + 0.3275911f * z);
        float series = t * (0.254829592f + t * (-0.284496736f + t * (1.421413741f + t * (-1.453152027f + t * 1.061405429f))));
        float upperTail = 0.5f * series * TornadoMath.exp(-z * z);
        return x < 0 ? upperTail : 1.0f - upperTail;
    }

    private static float callPrice(float spot, float discountedStrike, float years) {
        float deviation = VOLATILITY * TornadoMath.sqrt(years);
        float d1 = TornadoMath.log(spot / discountedStrike) / deviation + 0.5f * deviation;
        return spot * normalCdf(d1) - discountedStrike * normalCdf(d1 - deviation);
    }

    private static void priceOption(int i, FloatArray spot, FloatArray strike, FloatArray years, FloatArray call, FloatArray put) {
        float discountedStrike = strike.get(i) * TornadoMath.exp(-RATE * years.get(i));
        float price = callPrice(spot.get(i), discountedStrike, years.get(i));
        call.set(i, price);
        put.set(i, price - spot.get(i) + discountedStrike);
    }

    private static void priceKernel(KernelContext context, FloatArray spot, FloatArray strike, FloatArray years, FloatArray call, FloatArray put) {
        priceOption(context.globalIdx, spot, strike, years, call, put);
    }

    private static void priceSequential(FloatArray spot, FloatArray strike, FloatArray years, FloatArray call, FloatArray put) {
        for (int i = 0; i < spot.getSize(); i++) {
            priceOption(i, spot, strike, years, call, put);
        }
    }

    private static FloatArray randomArray(Random random, int size, float low, float high) {
        FloatArray array = new FloatArray(size);
        for (int i = 0; i < size; i++) {
            array.set(i, random.nextFloat(low, high));
        }
        return array;
    }

    private static float largestDifference(FloatArray a, FloatArray b) {
        float largest = 0;
        for (int i = 0; i < a.getSize(); i++) {
            largest = Math.max(largest, Math.abs(a.get(i) - b.get(i)));
        }
        return largest;
    }

    public static void main(String[] args) throws TornadoExecutionPlanException {
        int options = args.length > 0 ? Integer.parseInt(args[0]) : 1 << 20;
        Random random = new Random(1973);
        FloatArray spot = randomArray(random, options, 20, 120);
        FloatArray strike = randomArray(random, options, 20, 120);
        FloatArray years = randomArray(random, options, 0.25f, 5);
        FloatArray call = new FloatArray(options);
        FloatArray put = new FloatArray(options);
        FloatArray expectedCall = new FloatArray(options);
        FloatArray expectedPut = new FloatArray(options);

        TaskGraph graph = new TaskGraph("options") //
                .transferToDevice(DataTransferMode.FIRST_EXECUTION, spot, strike, years) //
                .task("price", BlackScholes::priceKernel, new KernelContext(), spot, strike, years, call, put) //
                .transferToHost(DataTransferMode.EVERY_EXECUTION, call, put);
        WorkerGrid1D worker = new WorkerGrid1D(options);
        worker.setLocalWork(WorkGroups.sizeFor(options, 256), 1, 1);
        GridScheduler grid = new GridScheduler("options.price", worker);

        try (TornadoExecutionPlan plan = new TornadoExecutionPlan(graph.snapshot())) {
            plan.withGridScheduler(grid);
            long deviceTime = Long.MAX_VALUE;
            long hostTime = Long.MAX_VALUE;
            for (int run = 0; run < RUNS; run++) {
                long start = System.nanoTime();
                plan.execute();
                deviceTime = Math.min(deviceTime, System.nanoTime() - start);
                start = System.nanoTime();
                priceSequential(spot, strike, years, expectedCall, expectedPut);
                hostTime = Math.min(hostTime, System.nanoTime() - start);
            }
            float difference = Math.max(largestDifference(call, expectedCall), largestDifference(put, expectedPut));
            System.out.printf("Options   : %d%n", options);
            System.out.printf("TornadoVM : %.3f ms (best of %d)%n", deviceTime / 1e6, RUNS);
            System.out.printf("Sequential: %.3f ms (best of %d)%n", hostTime / 1e6, RUNS);
            System.out.printf("Validation: %s (largest price difference %.5f)%n", difference < 0.01f ? "passed" : "FAILED", difference);
        }
    }
}
