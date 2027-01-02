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
package uk.ac.manchester.tornado.drivers.webgpu;

import uk.ac.manchester.tornado.api.TornadoTargetDevice;
import uk.ac.manchester.tornado.api.enums.TornadoDeviceType;
import uk.ac.manchester.tornado.drivers.webgpu.ffm.WgpuAPI;

/** A GPU as WebGPU describes it (an adapter). */
public final class WebGpuTargetDevice implements TornadoTargetDevice {

    private static final int APPLE_SIMD_WIDTH = 32;

    private final long adapter;
    private final WgpuAPI.AdapterInfo info;
    private final WgpuAPI.Limits limits;

    WebGpuTargetDevice(long adapter) {
        this.adapter = adapter;
        info = WgpuAPI.adapterInfo(adapter);
        limits = WgpuAPI.limits(adapter);
    }

    long adapter() {
        return adapter;
    }

    /**
     * Whether TornadoVM kernels can run on it: they use 64-bit integers, which wgpu's OpenGL back end does not
     * have; that back end would also list a GPU a second time.
     */
    boolean isSupported() {
        return (info.backend() == WgpuAPI.BACKEND_METAL || info.backend() == WgpuAPI.BACKEND_VULKAN || info.backend() == WgpuAPI.BACKEND_D3D12) && has(WgpuAPI.FEATURE_SHADER_INT64);
    }

    boolean has(int feature) {
        return WgpuAPI.hasFeature(adapter, feature);
    }

    public WgpuAPI.Limits limits() {
        return limits;
    }

    public boolean hasHalfPrecision() {
        return has(WgpuAPI.FEATURE_SHADER_F16);
    }

    /** The sub-group size when kernels can use sub-groups and all of the device's have one size, else 0. */
    public int subgroupSize() {
        if (!has(WgpuAPI.FEATURE_SUBGROUP)) {
            return 0;
        }
        if (info.backend() == WgpuAPI.BACKEND_METAL) {
            return info.device().startsWith("Apple") ? APPLE_SIMD_WIDTH : 0; // wgpu reports none for Metal
        }
        return info.subgroupMin() == info.subgroupMax() ? info.subgroupMin() : 0;
    }

    public TornadoDeviceType type() {
        return switch (info.type()) {
            case WgpuAPI.ADAPTER_DISCRETE_GPU, WgpuAPI.ADAPTER_INTEGRATED_GPU -> TornadoDeviceType.GPU;
            case WgpuAPI.ADAPTER_CPU -> TornadoDeviceType.CPU;
            default -> TornadoDeviceType.ACCELERATOR;
        };
    }

    /** The graphics API WebGPU runs on. */
    public String nativeApi() {
        return switch (info.backend()) {
            case WgpuAPI.BACKEND_METAL -> "Metal";
            case WgpuAPI.BACKEND_VULKAN -> "Vulkan";
            case WgpuAPI.BACKEND_D3D12 -> "Direct3D 12";
            default -> "other";
        };
    }

    @Override
    public String getDeviceName() {
        return info.device();
    }

    /** WebGPU does not report the memory size: this is the largest buffer, which the device can hold at least. */
    @Override
    public long getDeviceGlobalMemorySize() {
        return limits.bufferSize();
    }

    @Override
    public long getDeviceLocalMemorySize() {
        return limits.workgroupMemory();
    }

    /** Not reported by WebGPU. */
    @Override
    public int getDeviceMaxComputeUnits() {
        return 1;
    }

    @Override
    public long[] getDeviceMaxWorkItemSizes() {
        var sizes = limits.workgroupSize();
        return new long[] { sizes[0], sizes[1], sizes[2] };
    }

    @Override
    public long[] getDeviceMaxWorkGroupSize() {
        return new long[] { limits.workgroupThreads() };
    }

    @Override
    public int getMaxThreadsPerBlock() {
        return limits.workgroupThreads();
    }

    /** Not reported by WebGPU. */
    @Override
    public int getDeviceMaxClockFrequency() {
        return 0;
    }

    @Override
    public long getDeviceMaxConstantBufferSize() {
        return limits.storageBinding();
    }

    /** A kernel sees a buffer through one binding, which can be smaller than the largest buffer. */
    @Override
    public long getDeviceMaxAllocationSize() {
        return Math.min(limits.bufferSize(), limits.storageBinding());
    }

    @Override
    public String getDeviceInfo() {
        return info.device() + " (" + nativeApi() + (info.description().isEmpty() ? "" : ", " + info.description()) + ")";
    }
}
