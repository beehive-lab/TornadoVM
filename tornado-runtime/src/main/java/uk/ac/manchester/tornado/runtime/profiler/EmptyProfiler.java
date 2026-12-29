/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2020, APT Group, Department of Computer Science,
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
package uk.ac.manchester.tornado.runtime.profiler;

import uk.ac.manchester.tornado.api.profiler.ProfilerType;
import uk.ac.manchester.tornado.api.profiler.TornadoProfiler;

public class EmptyProfiler implements TornadoProfiler {

    public EmptyProfiler() {

    }

    @Override
    public void addValueToMetric(ProfilerType type, String taskName, long value) {
    }

    @Override
    public void start(ProfilerType type) {
    }

    @Override
    public void start(ProfilerType type, String taskName) {
    }

    @Override
    public void registerDeviceName(String taskName, String deviceInfo) {

    }

    @Override
    public void registerBackend(String taskName, String backend) {

    }

    @Override
    public void registerDeviceID(String taskName, String deviceID) {
    }

    @Override
    public void registerMethodHandle(ProfilerType type, String taskName, String methodName) {
    }

    @Override
    public void stop(ProfilerType type) {
    }

    @Override
    public void stop(ProfilerType type, String taskName) {
    }

    @Override
    public long getTimer(ProfilerType type) {
        System.out.println("Enable the profiler with: -Dtornado.profiler=True");
        return 0;
    }

    @Override
    public long getSize(ProfilerType type) {
        return 0;
    }

    @Override
    public long getTaskTimer(ProfilerType type, String taskName) {
        return 0;
    }

    @Override
    public void setTimer(ProfilerType type, long time) {

    }

    @Override
    public void dump() {
    }

    @Override
    public String createJson(StringBuilder json, String sectionName) {
        return null;
    }

    @Override
    public void dumpJson(StringBuilder stringBuffer, String id) {
    }

    @Override
    public void clean() {
    }

    @Override
    public void setTaskTimer(ProfilerType type, String taskId, long timer) {
    }

    @Override
    public void setTaskPowerUsage(ProfilerType type, String taskId, long power) {
    }

    @Override
    public void sum(ProfilerType type, long sum) {

    }

}
