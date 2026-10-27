/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
 * Copyright (c) 2020-2023, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 * Copyright (c) 2013-2020, APT Group, Department of Computer Science,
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

import static uk.ac.manchester.tornado.drivers.cuda.CUDADriver.CL_TRUE;
import static uk.ac.manchester.tornado.runtime.common.RuntimeUtilities.humanReadableByteCount;
import static uk.ac.manchester.tornado.runtime.common.RuntimeUtilities.humanReadableFreq;

import java.io.UnsupportedEncodingException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import uk.ac.manchester.tornado.drivers.cuda.enums.CUDADeviceInfo;
import uk.ac.manchester.tornado.drivers.cuda.enums.CUDADeviceType;
import uk.ac.manchester.tornado.drivers.cuda.enums.CUDALocalMemType;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDADriverAPI;
import uk.ac.manchester.tornado.drivers.cuda.ffm.CUDAHandles;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;
import uk.ac.manchester.tornado.runtime.common.RuntimeUtilities;

public class CUDADevice implements CUDATargetDevice {

    private static final int INIT_VALUE = -1;
    private static final int MAX_BUFFER_SIZE = 8192;
    private static final int DEVICE_NAME_BYTES = 256;
    private static final int NVIDIA_PCI_VENDOR_ID = 0x10DE;
    /** CL_FP_FMA, used only as a non-zero "supported" marker for the fp-config queries. */
    private static final long CL_FP_NONZERO = 0x20L;

    private final long devicePtr;
    private final int index;

    private String name;
    private int deviceEndianLittle;
    private String openCLVersion;
    private int maxComputeUnits;
    private long maxAllocationSize;
    private long globalMemorySize;
    private long localMemorySize;
    private int maxWorkItemDimensions;
    private long[] maxWorkItemSizes;
    private int maxWorkGroupSize;
    private long maxConstantBufferSize;
    private long doubleFPConfig;
    private long singleFPConfig;
    private int deviceMemoryBaseAlignment;
    private String version;
    private CUDADeviceType deviceType;

    private String deviceVendorName;
    private String driverVersion;
    private String deviceVersion;
    private String deviceExtensions;
    private int deviceMaxClockFrequency;
    private int deviceAddressBits;
    private CUDALocalMemType localMemoryType;
    private int deviceVendorID;
    private CUDADeviceContextInterface deviceContext;
    private int asyncEngineCount = INIT_VALUE;
    private int concurrentKernels = INIT_VALUE;

    public CUDADevice(int index, long devicePointer) {
        this.index = index;
        this.devicePtr = devicePointer;
        initialValues();
        obtainDeviceProperties();
    }

    private void initialValues() {
        this.openCLVersion = null;
        this.deviceEndianLittle = INIT_VALUE;
        this.maxComputeUnits = INIT_VALUE;
        this.maxAllocationSize = INIT_VALUE;
        this.globalMemorySize = INIT_VALUE;
        this.localMemorySize = INIT_VALUE;
        this.maxWorkItemDimensions = INIT_VALUE;
        this.maxWorkGroupSize = INIT_VALUE;
        this.maxConstantBufferSize = INIT_VALUE;
        this.doubleFPConfig = INIT_VALUE;
        this.singleFPConfig = INIT_VALUE;
        this.deviceMemoryBaseAlignment = INIT_VALUE;
        this.maxWorkItemSizes = null;
        this.name = null;
        this.version = null;
        this.deviceType = CUDADeviceType.Unknown;
        this.deviceVendorName = null;
        this.driverVersion = null;
        this.deviceVersion = null;
        this.deviceExtensions = null;
        this.deviceMaxClockFrequency = INIT_VALUE;
        this.deviceAddressBits = INIT_VALUE;
        this.localMemoryType = null;
        this.deviceVendorID = INIT_VALUE;
    }

    private void obtainDeviceProperties() {
        getDeviceOpenCLCVersion();
        getDeviceEndianLittle();
        getDeviceMaxComputeUnits();
        getDeviceMaxAllocationSize();
        getDeviceGlobalMemorySize();
        getDeviceLocalMemorySize();
        getDeviceMaxWorkItemDimensions();
        getDeviceMaxWorkGroupSize_0();
        getDeviceMaxConstantBufferSize();
        doubleFPConfig = getDoubleFPConfig();
        getDeviceSingleFPConfig();
        getDeviceMemoryBaseAlignment();
        getDeviceMaxWorkItemSizes();
        getDeviceMaxWorkGroupSize();
        getDeviceName();
        getDeviceType();
        getDeviceVendor();
        getDriverVersion();
        getDeviceVersion();
        getDeviceExtensions();
        getDeviceMaxClockFrequency();
        getDeviceAddressBits();
        getDeviceLocalMemoryType();
        getDeviceVendorId();
    }

    /**
     * Answers the OpenCL-style {@code cl_device_info} queries the Java layer makes by mapping each
     * one onto the CUDA driver attribute that carries the same meaning, and writing the result into
     * {@code buffer} in the little-endian binary layout the callers parse back out.
     *
     * <p>
     * A failing attribute query leaves its zero default rather than throwing: device enumeration
     * must degrade to a device that reports nothing rather than abort discovery altogether.
     */
    static void clGetDeviceInfo(long id, int info, byte[] buffer) {
        Arrays.fill(buffer, (byte) 0);
        CUDAHandles.Device boxed = CUDAHandles.resolve(id, CUDAHandles.Device.class);
        if (boxed == null) {
            return;
        }
        int device = boxed.device();
        ByteBuffer out = ByteBuffer.wrap(buffer).order(CUDADriver.BYTE_ORDER);

        if (info == CUDADeviceInfo.CL_DEVICE_TYPE.getValue()) {
            putLong(out, CUDADeviceType.CL_DEVICE_TYPE_GPU.getValue());
        } else if (info == CUDADeviceInfo.CL_DEVICE_VENDOR_ID.getValue()) {
            putInt(out, NVIDIA_PCI_VENDOR_ID);
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_COMPUTE_UNITS.getValue()) {
            putInt(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MULTIPROCESSOR_COUNT));
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_WORK_ITEM_DIMENSIONS.getValue()) {
            putInt(out, 3);
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_WORK_GROUP_SIZE.getValue()) {
            putInt(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MAX_THREADS_PER_BLOCK));
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_WORK_ITEM_SIZES.getValue()) {
            if (buffer.length >= 3 * Long.BYTES) {
                out.putLong(attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MAX_BLOCK_DIM_X));
                out.putLong(attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MAX_BLOCK_DIM_Y));
                out.putLong(attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MAX_BLOCK_DIM_Z));
            }
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_CLOCK_FREQUENCY.getValue()) {
            putInt(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_CLOCK_RATE) / 1000); // kHz -> MHz
        } else if (info == CUDADeviceInfo.CL_DEVICE_ADDRESS_BITS.getValue()) {
            putInt(out, 64);
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_MEM_ALLOC_SIZE.getValue() || info == CUDADeviceInfo.CL_DEVICE_GLOBAL_MEM_SIZE.getValue()) {
            putLong(out, totalMemory(device));
        } else if (info == CUDADeviceInfo.CL_DEVICE_MEM_BASE_ADDR_ALIGN.getValue()) {
            putInt(out, 4096 * 8); // textureAlignment in bits, generous default
        } else if (info == CUDADeviceInfo.CL_DEVICE_SINGLE_FP_CONFIG.getValue() || info == CUDADeviceInfo.CL_DEVICE_DOUBLE_FP_CONFIG.getValue()) {
            // Only ever read as a non-zero "supported" marker; every NVIDIA GPU supports both.
            putLong(out, CL_FP_NONZERO);
        } else if (info == CUDADeviceInfo.CL_DEVICE_MAX_CONSTANT_BUFFER_SIZE.getValue()) {
            putLong(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_TOTAL_CONSTANT_MEMORY));
        } else if (info == CUDADeviceInfo.CL_DEVICE_LOCAL_MEM_TYPE.getValue()) {
            putInt(out, (int) CUDALocalMemType.CL_LOCAL.getValue());
        } else if (info == CUDADeviceInfo.CL_DEVICE_LOCAL_MEM_SIZE.getValue()) {
            putLong(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MAX_SHARED_MEMORY_PER_BLOCK));
        } else if (info == CUDADeviceInfo.CL_DEVICE_AVAILABLE.getValue()) {
            buffer[0] = 1;
        } else if (info == CUDADeviceInfo.CL_DEVICE_NAME.getValue()) {
            putString(buffer, deviceName(device));
        } else if (info == CUDADeviceInfo.CL_DEVICE_VENDOR.getValue()) {
            putString(buffer, "NVIDIA Corporation");
        } else if (info == CUDADeviceInfo.CL_DRIVER_VERSION.getValue()) {
            putString(buffer, driverVersion());
        } else if (info == CUDADeviceInfo.CL_DEVICE_PROFILE.getValue()) {
            putString(buffer, "FULL_PROFILE");
        } else if (info == CUDADeviceInfo.CL_DEVICE_VERSION.getValue()) {
            // Reported as the compute capability so the Java parser (split(" ")[1] -> "X.Y") yields
            // the SM version.
            putString(buffer, "CUDA " + attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_COMPUTE_CAPABILITY_MAJOR) + "." + attribute(device,
                    CUDADriverAPI.CU_DEVICE_ATTRIBUTE_COMPUTE_CAPABILITY_MINOR));
        } else if (info == CUDADeviceInfo.CL_DEVICE_OPENCL_C_VERSION.getValue()) {
            putString(buffer, "CUDA C 1.0");
        } else if (info == CUDADeviceInfo.CL_DEVICE_EXTENSIONS.getValue()) {
            // FP16 arithmetic requires compute capability >= 5.3.
            int major = attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_COMPUTE_CAPABILITY_MAJOR);
            int minor = attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_COMPUTE_CAPABILITY_MINOR);
            putString(buffer, major > 5 || (major == 5 && minor >= 3) ? "cl_khr_fp64 cl_khr_fp16" : "cl_khr_fp64");
        } else if (info == CUDADeviceInfo.CL_DEVICE_HOST_UNIFIED_MEMORY.getValue()) {
            putInt(out, 0);
        } else if (info == CUDADeviceInfo.CL_DEVICE_ENDIAN_LITTLE.getValue()) {
            putInt(out, 1);
        } else if (info == CUDADeviceInfo.CL_DEVICE_IL_VERSION.getValue()) {
            // No SPIR-V ingestion path for CUDA; report empty (Java treats it as unsupported).
            putString(buffer, "");
        } else if (info == CUDADeviceInfo.TORNADO_DEVICE_ASYNC_ENGINE_COUNT.getValue()) {
            // Number of async DMA copy engines: 0 = no copy/compute overlap, 1 = one direction,
            // >= 2 = H2D and D2H can both overlap compute (and each other).
            putInt(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_ASYNC_ENGINE_COUNT));
        } else if (info == CUDADeviceInfo.TORNADO_DEVICE_CONCURRENT_KERNELS.getValue()) {
            // 1 if the device can execute multiple kernels from the same context concurrently.
            putInt(out, attribute(device, CUDADriverAPI.CU_DEVICE_ATTRIBUTE_CONCURRENT_KERNELS));
        }
        // Unknown / unsupported info key: leave the buffer zeroed.
    }

    private int maxSharedMemoryPerBlockOptin = -1;

    /** The most shared memory one block may use once its function opts in; 0 if the driver does not say. */
    public int getMaxSharedMemoryPerBlockOptin() {
        if (maxSharedMemoryPerBlockOptin < 0) {
            CUDAHandles.Device boxed = CUDAHandles.resolve(devicePtr, CUDAHandles.Device.class);
            maxSharedMemoryPerBlockOptin = boxed == null ? 0 : attribute(boxed.device(), CUDADriverAPI.CU_DEVICE_ATTRIBUTE_MAX_SHARED_MEMORY_PER_BLOCK_OPTIN);
        }
        return maxSharedMemoryPerBlockOptin;
    }

    private static int attribute(int device, int attribute) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = FFMSupport.allocateInt(arena);
            if (CUDADriverAPI.cuDeviceGetAttribute(value, attribute, device) != CUDADriverAPI.CUDA_SUCCESS) {
                return 0;
            }
            return value.get(FFMSupport.C_INT, 0);
        }
    }

    private static long totalMemory(int device) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment bytes = FFMSupport.allocateLong(arena);
            if (CUDADriverAPI.cuDeviceTotalMem(bytes, device) != CUDADriverAPI.CUDA_SUCCESS) {
                return 0;
            }
            return bytes.get(FFMSupport.C_LONG, 0);
        }
    }

    private static String deviceName(int device) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment name = arena.allocate(DEVICE_NAME_BYTES, 1);
            if (CUDADriverAPI.cuDeviceGetName(name, DEVICE_NAME_BYTES, device) != CUDADriverAPI.CUDA_SUCCESS) {
                return "";
            }
            return FFMSupport.readCString(name, DEVICE_NAME_BYTES);
        }
    }

    private static String driverVersion() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment version = FFMSupport.allocateInt(arena);
            if (CUDADriverAPI.cuDriverGetVersion(version) != CUDADriverAPI.CUDA_SUCCESS) {
                return "0.0";
            }
            int driverVersion = version.get(FFMSupport.C_INT, 0);
            return (driverVersion / 1000) + "." + ((driverVersion % 1000) / 10);
        }
    }

    private static void putInt(ByteBuffer out, int value) {
        if (out.remaining() >= Integer.BYTES) {
            out.putInt(value);
        }
    }

    private static void putLong(ByteBuffer out, long value) {
        if (out.remaining() >= Long.BYTES) {
            out.putLong(value);
        }
    }

    /** Writes a NUL-terminated string; the Java readers substring up to the first NUL. */
    private static void putString(byte[] buffer, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int length = Math.min(bytes.length, buffer.length - 1);
        System.arraycopy(bytes, 0, buffer, 0, length);
        buffer[length] = 0;
    }

    public long getDevicePointer() {
        return devicePtr;
    }

    public int getIndex() {
        return index;
    }

    public CUDADeviceType getDeviceType() {
        if (deviceType != CUDADeviceType.Unknown) {
            return deviceType;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_TYPE.getValue());
        long type = buffer.getLong();
        deviceType = CUDADeviceType.toDeviceType(type);
        return deviceType;
    }

    public int getDeviceVendorId() {
        if (deviceVendorID == INIT_VALUE) {
            ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_VENDOR_ID.getValue());
            deviceVendorID = buffer.getInt();
        }
        return deviceVendorID;
    }

    public int getDeviceMemoryBaseAlignment() {
        if (deviceMemoryBaseAlignment != INIT_VALUE) {
            return deviceMemoryBaseAlignment;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MEM_BASE_ADDR_ALIGN.getValue());
        deviceMemoryBaseAlignment = buffer.getInt();
        return deviceMemoryBaseAlignment;
    }

    public boolean isDeviceAvailable() {
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_AVAILABLE.getValue());
        return (buffer.get() == 1);
    }

    @Override
    public String getDeviceName() {
        if (name == null) {
            ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_NAME.getValue());
            try {
                name = new String(buffer.array(), "ASCII").trim();
            } catch (UnsupportedEncodingException e) {
                name = "unknown";
            }
        }

        return name;
    }

    public String getDeviceVendor() {
        if (deviceVendorName != null) {
            return deviceVendorName;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_VENDOR.getValue());
        try {
            deviceVendorName = new String(buffer.array(), "ASCII").trim();
        } catch (UnsupportedEncodingException e) {
            deviceVendorName = "unknown";
        }
        return deviceVendorName;
    }

    @Override
    public String getDriverVersion() {
        if (driverVersion != null) {
            return driverVersion;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DRIVER_VERSION.getValue());
        try {
            driverVersion = new String(buffer.array(), "ASCII").trim();
        } catch (UnsupportedEncodingException e) {
            driverVersion = "unknown";
        }
        return driverVersion;
    }

    public String getDeviceVersion() {
        if (deviceVersion == null) {
            ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_VERSION.getValue());
            try {
                deviceVersion = new String(buffer.array(), "ASCII").trim();
            } catch (UnsupportedEncodingException e) {
                deviceVersion = "unknown";
            }
        }
        return deviceVersion;
    }

    public String getDeviceOpenCLCVersion() {
        if (openCLVersion == null) {
            ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_OPENCL_C_VERSION.getValue());
            try {
                openCLVersion = new String(buffer.array(), "ASCII").trim();
            } catch (UnsupportedEncodingException e) {
                openCLVersion = "unknown";
            }
        }
        return openCLVersion;
    }

    public String getDeviceExtensions() {
        if (deviceExtensions != null) {
            return deviceExtensions;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_EXTENSIONS.getValue());
        try {
            deviceExtensions = new String(buffer.array(), "ASCII").trim();
        } catch (UnsupportedEncodingException e) {
            deviceExtensions = "unknown";
        }
        return deviceExtensions;
    }

    public int getComputeCapabilityMajor() { return getComputeCapability()[0]; }
    public int getComputeCapabilityMinor() { return getComputeCapability()[1]; }

    public int[] getComputeCapability() {
        String v = getDeviceVersion();
        if (v == null || !v.startsWith("CUDA ")) return new int[]{0, 0};
        try {
            String[] parts = v.substring(5).trim().split("\\.");
            return new int[]{ Integer.parseInt(parts[0]), Integer.parseInt(parts[1]) };
        } catch (Exception e) {
            return new int[]{0, 0};
        }
    }

    @Override
    public int getDeviceMaxComputeUnits() {
        if (maxComputeUnits != -1) {
            return maxComputeUnits;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_COMPUTE_UNITS.getValue());
        maxComputeUnits = buffer.getInt();
        return maxComputeUnits;
    }

    @Override
    public int getDeviceMaxClockFrequency() {
        if (deviceMaxClockFrequency != INIT_VALUE) {
            return deviceMaxClockFrequency;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_CLOCK_FREQUENCY.getValue());
        deviceMaxClockFrequency = buffer.getInt();
        return deviceMaxClockFrequency;
    }

    @Override
    public long getDeviceMaxAllocationSize() {
        if (maxAllocationSize != -1) {
            return maxAllocationSize;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_MEM_ALLOC_SIZE.getValue());
        maxAllocationSize = buffer.getLong();
        return maxAllocationSize;
    }

    @Override
    public long getDeviceGlobalMemorySize() {
        if (globalMemorySize != -1) {
            return globalMemorySize;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_GLOBAL_MEM_SIZE.getValue());
        globalMemorySize = buffer.getLong();
        return globalMemorySize;
    }

    @Override
    public long getDeviceLocalMemorySize() {
        if (localMemorySize != -1) {
            return localMemorySize;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_LOCAL_MEM_SIZE.getValue());
        localMemorySize = buffer.getLong();
        return localMemorySize;
    }

    public int getDeviceMaxWorkItemDimensions() {
        if (maxWorkItemDimensions != -1) {
            return maxWorkItemDimensions;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_WORK_ITEM_DIMENSIONS.getValue());
        maxWorkItemDimensions = buffer.getInt();
        return maxWorkItemDimensions;
    }

    @Override
    public long[] getDeviceMaxWorkItemSizes() {

        if (maxWorkItemSizes != null) {
            return maxWorkItemSizes;
        }

        final int elements = getDeviceMaxWorkItemDimensions();

        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_WORK_ITEM_SIZES.getValue());
        buffer.rewind();
        maxWorkItemSizes = new long[elements];
        for (int i = 0; i < elements; i++) {
            maxWorkItemSizes[i] = buffer.getLong();
        }
        return maxWorkItemSizes;
    }

    private int getDeviceMaxWorkGroupSize_0() {
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_WORK_GROUP_SIZE.getValue());
        maxWorkGroupSize = buffer.getInt();
        return maxWorkGroupSize;
    }

    @Override
    public long[] getDeviceMaxWorkGroupSize() {
        if (maxWorkGroupSize != -1) {
            return new long[] { maxWorkGroupSize };
        }
        maxWorkGroupSize = getDeviceMaxWorkGroupSize_0();
        return new long[] { maxWorkGroupSize };
    }

    @Override
    public int getMaxThreadsPerBlock() {
        return maxWorkGroupSize;
    }

    @Override
    public long getDeviceMaxConstantBufferSize() {
        if (maxConstantBufferSize != -1) {
            return maxConstantBufferSize;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_MAX_CONSTANT_BUFFER_SIZE.getValue());
        maxConstantBufferSize = buffer.getLong();
        return maxConstantBufferSize;
    }

    private long getDoubleFPConfig() {
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_DOUBLE_FP_CONFIG.getValue());
        return buffer.getLong();
    }

    public synchronized boolean isDeviceDoubleFPSupported() {
        if (doubleFPConfig != -1) {
            return doubleFPConfig != 0;
        }
        doubleFPConfig = getDoubleFPConfig();
        return doubleFPConfig != 0;
    }

    public long getDeviceSingleFPConfig() {
        if (singleFPConfig != -1) {
            return singleFPConfig;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_SINGLE_FP_CONFIG.getValue());
        singleFPConfig = buffer.getLong();
        return singleFPConfig;
    }

    public int getDeviceAddressBits() {
        if (deviceAddressBits != INIT_VALUE) {
            return deviceAddressBits;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_ADDRESS_BITS.getValue());
        deviceAddressBits = buffer.getInt();
        return deviceAddressBits;
    }

    public boolean hasDeviceUnifiedMemory() {
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_HOST_UNIFIED_MEMORY.getValue());
        return buffer.getInt() == CUDADriver.CL_TRUE;
    }

    public CUDALocalMemType getDeviceLocalMemoryType() {
        if (localMemoryType != null) {
            return localMemoryType;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_LOCAL_MEM_TYPE.getValue());
        localMemoryType = CUDALocalMemType.toLocalMemType(buffer.getInt());
        return localMemoryType;
    }

    private int getDeviceEndianLittle() {
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_ENDIAN_LITTLE.getValue());
        deviceEndianLittle = buffer.getInt();
        return deviceEndianLittle;
    }

    @Override
    public boolean isLittleEndian() {
        if (deviceEndianLittle != -1) {
            return deviceEndianLittle == CL_TRUE;
        }
        getDeviceEndianLittle();
        return (deviceEndianLittle == CL_TRUE);
    }

    @Override
    public CUDADeviceContextInterface getDeviceContext() {
        return this.deviceContext;
    }

    @Override
    public void setDeviceContext(CUDADeviceContextInterface deviceContext) {
        this.deviceContext = deviceContext;
    }

    @Override
    public int deviceVersion() {
        return Integer.parseInt(getVersion().split(" ")[1].replace(".", "")) * 10;
    }

    @Override
    public int getAsyncEngineCount() {
        if (asyncEngineCount == INIT_VALUE) {
            ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.TORNADO_DEVICE_ASYNC_ENGINE_COUNT.getValue());
            asyncEngineCount = buffer.getInt();
        }
        return asyncEngineCount;
    }

    @Override
    public boolean supportsConcurrentKernels() {
        if (concurrentKernels == INIT_VALUE) {
            ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.TORNADO_DEVICE_CONCURRENT_KERNELS.getValue());
            concurrentKernels = buffer.getInt();
        }
        return concurrentKernels != 0;
    }

    public int getWordSize() {
        return getDeviceAddressBits() >> 3;
    }

    public ByteOrder getByteOrder() {
        return isLittleEndian() ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
    }

    public synchronized String getVersion() {
        if (version != null) {
            return version;
        }
        ByteBuffer buffer = queryOpenCLAPI(CUDADeviceInfo.CL_DEVICE_VERSION.getValue());
        try {
            version = new String(buffer.array(), "ASCII").trim();
        } catch (UnsupportedEncodingException e) {
            version = "CUDADriver 0.0";
        }
        return version;
    }

    /**
     * Queries one device property into a buffer of its own. Properties are read from several threads
     * (kernels compile in parallel); a buffer shared by all queries let one query read another's bytes
     * and cache them (e.g. a version string without its space: deviceVersion threw
     * ArrayIndexOutOfBoundsException).
     */
    private ByteBuffer queryOpenCLAPI(int value) {
        ByteBuffer result = ByteBuffer.allocate(MAX_BUFFER_SIZE).order(CUDADriver.BYTE_ORDER);
        clGetDeviceInfo(devicePtr, value, result.array());
        return result;
    }

    @Override
    public String toString() {
        return String.format("id=0x%x, deviceName=%s, type=%s, available=%s", devicePtr, getDeviceName(), getDeviceType().toString(), isDeviceAvailable());
    }

    @Override
    public String getDeviceInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("id=0x%x, deviceName=%s, type=%s, available=%s\n", devicePtr, getDeviceName(), getDeviceType().toString(), isDeviceAvailable()));
        sb.append(String.format("Freq=%s, max compute units=%d\n", humanReadableFreq(getDeviceMaxClockFrequency()), getDeviceMaxComputeUnits()));
        sb.append(String.format("Global mem. size=%s, local mem. size=%s\n", RuntimeUtilities.humanReadableByteCount(getDeviceGlobalMemorySize(), false), humanReadableByteCount(
                getDeviceLocalMemorySize(), false)));
        sb.append(String.format("Extensions:\n"));
        for (String extension : getDeviceExtensions().split(" ")) {
            sb.append("\t" + extension + "\n");
        }
        sb.append(String.format("Unified memory   : %s\n", hasDeviceUnifiedMemory()));
        sb.append(String.format("Device vendor    : %s\n", getDeviceVendor()));
        sb.append(String.format("Device version   : %s\n", getDeviceVersion()));
        sb.append(String.format("Driver version   : %s\n", getDriverVersion()));
        sb.append(String.format("CUDADriver C version : %s\n", getDeviceOpenCLCVersion()));
        sb.append(String.format("Endianness       : %s\n", isLittleEndian() ? "little" : "big"));
        sb.append(String.format("Address size     : %d\n", getDeviceAddressBits()));
        sb.append(String.format("Single fp config : %b\n", getDeviceSingleFPConfig()));
        sb.append(String.format("Double fp config : %b\n", isDeviceDoubleFPSupported()));
        return sb.toString();
    }
}
