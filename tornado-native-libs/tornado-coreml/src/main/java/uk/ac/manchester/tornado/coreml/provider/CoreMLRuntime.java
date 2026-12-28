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
package uk.ac.manchester.tornado.coreml.provider;

import static uk.ac.manchester.tornado.coreml.provider.ObjC.count;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.errorMessage;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.longs;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.newObject;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.nsDictionary;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.nsNumbers;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.nsString;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.objcClass;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.objectAt;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.poolPop;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.poolPush;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.send;
import static uk.ac.manchester.tornado.coreml.provider.ObjC.string;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import uk.ac.manchester.tornado.api.exceptions.TornadoLibraryTaskNotSupported;
import uk.ac.manchester.tornado.api.exceptions.TornadoRuntimeException;
import uk.ac.manchester.tornado.api.types.arrays.ByteArray;
import uk.ac.manchester.tornado.api.types.arrays.DoubleArray;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.HalfFloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;
import uk.ac.manchester.tornado.api.types.arrays.TornadoNativeArray;
import uk.ac.manchester.tornado.coreml.ComputeDevice;
import uk.ac.manchester.tornado.coreml.CoreMLComputePlan;
import uk.ac.manchester.tornado.coreml.CoreMLDataType;
import uk.ac.manchester.tornado.coreml.CoreMLModel;
import uk.ac.manchester.tornado.coreml.CoreMLModel.Feature;
import uk.ac.manchester.tornado.coreml.CoreMLOptions;
import uk.ac.manchester.tornado.coreml.CoreMLState;
import uk.ac.manchester.tornado.runtime.ffm.FFMSupport;

/**
 * Core ML through the Objective-C runtime with {@code java.lang.foreign}: loading a model and its
 * description, and running a prediction whose inputs and outputs are TornadoVM buffers.
 *
 * <p>
 * On the Metal backend every TornadoVM buffer is a shared-storage {@code MTLBuffer}, so its contents
 * have a CPU address. A prediction wraps each input at that address in an {@code MLMultiArray}
 * without copying it, and hands Core ML the outputs the same way as output backings, so Core ML
 * writes its results straight into the TornadoVM buffers. An output Core ML still returns elsewhere
 * (a backing it cannot use, a different element type or padded strides) is copied in afterwards.
 * </p>
 */
public final class CoreMLRuntime {

    private static final String COREML_FRAMEWORK = "/System/Library/Frameworks/CoreML.framework/CoreML";
    private static final SymbolLookup COREML = ObjC.isAvailable() ? FFMSupport.loadLibrary(COREML_FRAMEWORK) : null;

    /** {@code MLFeatureTypeMultiArray}. */
    private static final long ML_FEATURE_TYPE_MULTI_ARRAY = 5;

    /** {@code MLFeatureTypeState}. */
    private static final long ML_FEATURE_TYPE_STATE = 8;

    private static final boolean AVAILABLE = COREML != null && objcClass("MLModel") != 0 && supportsOutputBackings();

    /** Outputs Core ML wrote straight into their TornadoVM buffers, and outputs copied there afterwards. */
    private static final AtomicLong IN_PLACE_OUTPUTS = new AtomicLong();
    private static final AtomicLong COPIED_OUTPUTS = new AtomicLong();

    private CoreMLRuntime() {
    }

    /** Output backings arrived in macOS 13; without them no output could be written in place. */
    private static boolean supportsOutputBackings() {
        long options = objcClass("MLPredictionOptions");
        return options != 0 && ObjC.sendBoolean(options, "instancesRespondToSelector:", ObjC.sel("setOutputBackings:"));
    }

    /** How many outputs Core ML wrote straight into their TornadoVM buffers, since start-up. */
    public static long inPlaceOutputs() {
        return IN_PLACE_OUTPUTS.get();
    }

    /** How many outputs were copied into their TornadoVM buffers after the prediction, since start-up. */
    public static long copiedOutputs() {
        return COPIED_OUTPUTS.get();
    }

    /** Whether Core ML (macOS 13 or newer) can be used on this host. */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    private static void checkAvailable() {
        if (!AVAILABLE) {
            throw new TornadoLibraryTaskNotSupported("Core ML (macOS 13 or newer) is not available on this host");
        }
    }

    /** The Core ML element type of a TornadoVM array; other arrays are not supported. */
    public static CoreMLDataType dataTypeOf(Object array) {
        return switch (array) {
            case FloatArray ignored -> CoreMLDataType.FLOAT32;
            case HalfFloatArray ignored -> CoreMLDataType.FLOAT16;
            case DoubleArray ignored -> CoreMLDataType.FLOAT64;
            case IntArray ignored -> CoreMLDataType.INT32;
            case ByteArray ignored -> CoreMLDataType.INT8;
            default -> throw new TornadoLibraryTaskNotSupported("Core ML takes FloatArray, HalfFloatArray, DoubleArray, IntArray and ByteArray arguments, not "
                    + array.getClass().getSimpleName());
        };
    }

    // ---------------------------------------------------------------- Loading

    /**
     * Loads a model: a compiled {@code .mlmodelc} as it is, an {@code .mlpackage} or {@code .mlmodel}
     * after compiling it. The {@code MLModel} of the result is retained until the model is closed.
     */
    public static CoreMLModel load(String path, CoreMLOptions options) {
        checkAvailable();
        if (!Files.exists(Path.of(path))) {
            throw new TornadoRuntimeException("[ERROR] Core ML model not found: " + path);
        }
        long pool = poolPush();
        long model = 0;
        String compiledPath = null;
        CoreMLModel loaded = null;
        try {
            MemorySegment error = FFMSupport.scratchPointer();
            long url = send(objcClass("NSURL"), "fileURLWithPath:", nsString(path));
            if (!isCompiled(path)) {
                // Compiled into a temporary directory of its own, which nobody else deletes.
                url = send(objcClass("MLModel"), "compileModelAtURL:error:", url, error.address());
                if (url == 0) {
                    throw new TornadoRuntimeException("[ERROR] Cannot compile Core ML model " + path + ": " + errorMessage(error));
                }
            }
            compiledPath = string(send(url, "path"));
            long configuration = configuration(options);
            try {
                error = FFMSupport.scratchPointer();
                model = send(objcClass("MLModel"), "modelWithContentsOfURL:configuration:error:", url, configuration, error.address());
            } finally {
                ObjC.release(configuration);
            }
            if (model == 0) {
                throw new TornadoRuntimeException("[ERROR] Cannot load Core ML model " + path + ": " + errorMessage(error));
            }
            ObjC.retain(model);
            long description = send(model, "modelDescription");
            List<Feature> inputs = features(path, send(description, "inputDescriptionsByName"), options.getInputs(), options, true);
            List<Feature> outputs = features(path, send(description, "outputDescriptionsByName"), options.getOutputs(), options, false);
            loaded = new CoreMLModel(path, compiledPath, options, inputs, outputs, states(path, description), model);
            return loaded;
        } finally {
            if (loaded == null) {
                ObjC.release(model);
                deleteCompiled(path, compiledPath);
            }
            poolPop(pool);
        }
    }

    private static boolean isCompiled(String path) {
        return path.endsWith(".mlmodelc") || path.endsWith(".mlmodelc/");
    }

    /** Releases the {@code MLModel} of a model, and deletes the copy {@link #load} compiled, if it did. */
    public static void unload(CoreMLModel model, long handle) {
        ObjC.release(handle);
        deleteCompiled(model.getPath(), model.getCompiledPath());
    }

    /** Deletes the compiled copy of a model that was not loaded compiled; it holds all of its weights. */
    private static void deleteCompiled(String path, String compiledPath) {
        if (isCompiled(path) || compiledPath == null) {
            return;
        }
        try (Stream<Path> files = Files.walk(Path.of(compiledPath))) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        } catch (IOException | UncheckedIOException e) {
            System.err.println("[TornadoVM-CoreML] cannot delete the compiled copy " + compiledPath + " of " + path + ": " + e);
        }
    }

    /** An {@code MLModelConfiguration} for these options, owned by the caller. */
    private static long configuration(CoreMLOptions options) {
        long configuration = newObject("MLModelConfiguration");
        send(configuration, "setComputeUnits:", options.getComputeUnits().value());
        if (options.getFunction() != null) {
            if (!ObjC.sendBoolean(configuration, "respondsToSelector:", ObjC.sel("setFunctionName:"))) {
                ObjC.release(configuration);
                throw new TornadoLibraryTaskNotSupported("Core ML model functions need macOS 15 or newer");
            }
            send(configuration, "setFunctionName:", nsString(options.getFunction()));
        }
        return configuration;
    }

    /** The multi-array features of a description dictionary, in the requested order or by name. */
    private static List<Feature> features(String path, long byName, List<String> order, CoreMLOptions options, boolean inputs) {
        String kind = inputs ? "input" : "output";
        long keys = send(byName, "allKeys");
        TreeSet<String> names = new TreeSet<>();
        for (long i = 0; i < count(keys); i++) {
            names.add(string(objectAt(keys, i)));
        }
        List<String> ordered = order.isEmpty() ? new ArrayList<>(names) : order;
        if (ordered.size() != names.size() || !new HashSet<>(ordered).equals(names)) {
            throw new TornadoRuntimeException("[ERROR] Core ML model " + path + " has the " + kind + "s " + names + ", not " + ordered);
        }
        List<Feature> features = new ArrayList<>();
        for (String name : ordered) {
            long description = send(byName, "objectForKey:", nsString(name));
            long type = send(description, "type");
            if (type != ML_FEATURE_TYPE_MULTI_ARRAY) {
                throw new TornadoLibraryTaskNotSupported("Core ML " + kind + " " + name + " of " + path + " is not a multi-array (MLFeatureType " + type + ")");
            }
            long constraint = send(description, "multiArrayConstraint");
            long rawType = send(constraint, "dataType");
            CoreMLDataType dataType = CoreMLDataType.of(rawType);
            if (dataType == null) {
                throw new TornadoLibraryTaskNotSupported("Core ML " + kind + " " + name + " of " + path + " has an unsupported element type (MLMultiArrayDataType " + rawType + ")");
            }
            long[] shape = options.getShape(name);
            if (shape == null) {
                shape = longs(send(constraint, "shape"));
            }
            for (long d : shape) {
                if (d <= 0) {
                    throw new TornadoRuntimeException("[ERROR] Core ML " + kind + " " + name + " of " + path + " has no fixed shape " + Arrays.toString(shape) + "; set one with CoreMLOptions.shape");
                }
            }
            if (inputs && shape.length == 0) {
                throw new TornadoRuntimeException("[ERROR] Core ML input " + name + " of " + path + " has no shape; set one with CoreMLOptions.shape");
            }
            features.add(new Feature(name, shape, dataType));
        }
        return features;
    }

    /** The state buffers of a model description, by name; none before macOS 15. */
    private static List<Feature> states(String path, long description) {
        List<Feature> states = new ArrayList<>();
        if (!ObjC.sendBoolean(description, "respondsToSelector:", ObjC.sel("stateDescriptionsByName"))) {
            return states;
        }
        long byName = send(description, "stateDescriptionsByName");
        long keys = send(byName, "allKeys");
        TreeSet<String> names = new TreeSet<>();
        for (long i = 0; i < count(keys); i++) {
            names.add(string(objectAt(keys, i)));
        }
        for (String name : names) {
            long state = send(byName, "objectForKey:", nsString(name));
            long constraint = send(state, "type") == ML_FEATURE_TYPE_STATE ? send(state, "stateConstraint") : 0;
            CoreMLDataType dataType = constraint == 0 ? null : CoreMLDataType.of(send(constraint, "dataType"));
            if (dataType == null) {
                throw new TornadoLibraryTaskNotSupported("Core ML state " + name + " of " + path + " has an unsupported type");
            }
            states.add(new Feature(name, longs(send(constraint, "bufferShape")), dataType));
        }
        return states;
    }

    /** Releases an object retained by {@link #load} or {@link #newStateHandle}. */
    public static void release(long object) {
        ObjC.release(object);
    }

    // ---------------------------------------------------------------- State

    /** A new {@code MLState} of a model, with its buffers set to zeros; owned by the caller. */
    public static long newStateHandle(CoreMLModel model) {
        synchronized (model) {
            awaitIdle(model);
            long handle = model.nativeHandle();
            if (!ObjC.sendBoolean(handle, "respondsToSelector:", ObjC.sel("newState"))) {
                throw new TornadoLibraryTaskNotSupported("Core ML model states need macOS 15 or newer");
            }
            long pool = poolPush();
            try {
                long state = send(handle, "newState");
                if (state == 0) {
                    throw new TornadoRuntimeException("[ERROR] Cannot create a Core ML state of " + model.getPath());
                }
                return state;
            } finally {
                poolPop(pool);
            }
        }
    }

    /** Copies between a state buffer and a host array of the same number of elements. */
    public static void copyState(CoreMLState state, String name, TornadoNativeArray array, boolean toState) {
        CoreMLModel model = state.getModel();
        Feature feature = model.getStates().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow(
                () -> new IllegalArgumentException("Core ML model " + model.getPath() + " has the states " + model.getStates() + ", not " + name));
        CoreMLDataType type = dataTypeOf(array);
        synchronized (model) {
            awaitIdle(model);
            long handle = state.nativeHandle();
            long pool = poolPush();
            try {
                long key = nsString(name);
                boolean called = ObjCBlock.visit(block -> send(handle, "getMultiArrayForStateNamed:handler:", key, block),
                        buffer -> copyElements("state " + feature.name() + " of " + model.getPath(), buffer, array.getSegment(), type, array.getSizeLong(), toState));
                if (!called) {
                    throw new TornadoRuntimeException("[ERROR] Core ML gave no access to the state " + name + " of " + model.getPath());
                }
            } finally {
                poolPop(pool);
            }
        }
    }

    // ---------------------------------------------------------------- Placement

    /** How long Core ML may take to build a compute plan. */
    private static final long COMPUTE_PLAN_TIMEOUT_SECONDS = 120;

    /** The devices Core ML can use on this host (macOS 14 or newer). */
    public static Set<ComputeDevice> availableComputeDevices() {
        checkAvailable();
        long modelClass = objcClass("MLModel");
        if (!ObjC.sendBoolean(modelClass, "respondsToSelector:", ObjC.sel("availableComputeDevices"))) {
            throw new TornadoLibraryTaskNotSupported("Listing Core ML compute devices needs macOS 14 or newer");
        }
        long pool = poolPush();
        try {
            return devices(send(modelClass, "availableComputeDevices"));
        } finally {
            poolPop(pool);
        }
    }

    private static ComputeDevice device(long device) {
        if (ObjC.sendBoolean(device, "isKindOfClass:", objcClass("MLNeuralEngineComputeDevice"))) {
            return ComputeDevice.NEURAL_ENGINE;
        }
        if (ObjC.sendBoolean(device, "isKindOfClass:", objcClass("MLGPUComputeDevice"))) {
            return ComputeDevice.GPU;
        }
        return ComputeDevice.CPU;
    }

    private static Set<ComputeDevice> devices(long array) {
        Set<ComputeDevice> devices = EnumSet.noneOf(ComputeDevice.class);
        for (long i = 0; i < count(array); i++) {
            devices.add(device(objectAt(array, i)));
        }
        return devices;
    }

    /** {@code MLComputePlan} of a loaded model, for its compiled model and options. */
    public static CoreMLComputePlan computePlan(CoreMLModel model) {
        checkAvailable();
        long planClass = objcClass("MLComputePlan");
        if (planClass == 0 || !ObjCBlock.isAvailable()) {
            throw new TornadoLibraryTaskNotSupported("Core ML compute plans need macOS 14.4 or newer");
        }
        long plan = 0;
        long pool = poolPush();
        try {
            long url = send(objcClass("NSURL"), "fileURLWithPath:", nsString(model.getCompiledPath()));
            long configuration = configuration(model.getOptions());
            ObjCBlock.ObjectHandler handler = new ObjCBlock.ObjectHandler();
            try {
                send(planClass, "loadContentsOfURL:configuration:completionHandler:", url, configuration, handler.block());
            } finally {
                ObjC.release(configuration);
            }
            plan = handler.await("Cannot build the Core ML compute plan of " + model.getPath(), COMPUTE_PLAN_TIMEOUT_SECONDS);

            List<CoreMLComputePlan.Operation> operations = new ArrayList<>();
            long structure = send(plan, "modelStructure");
            long network = send(structure, "neuralNetwork");
            long program = send(structure, "program");
            if (network != 0) {
                long layers = send(network, "layers");
                for (long i = 0; i < count(layers); i++) {
                    long layer = objectAt(layers, i);
                    long usage = send(plan, "computeDeviceUsageForNeuralNetworkLayer:", layer);
                    if (usage != 0) {
                        operations.add(new CoreMLComputePlan.Operation(string(send(layer, "name")), string(send(layer, "type")), device(send(usage, "preferredComputeDevice")),
                                devices(send(usage, "supportedComputeDevices")), Double.NaN));
                    }
                }
            } else if (program != 0) {
                String function = model.getOptions().getFunction() == null ? "main" : model.getOptions().getFunction();
                long main = send(send(program, "functions"), "objectForKey:", nsString(function));
                if (main == 0) {
                    throw new TornadoRuntimeException("[ERROR] Core ML program " + model.getPath() + " has no function " + function);
                }
                addOperations(plan, send(main, "block"), operations);
            } else {
                throw new TornadoLibraryTaskNotSupported("Core ML compute plans cover neural networks and ML programs, not " + model.getPath());
            }
            return new CoreMLComputePlan(operations);
        } finally {
            ObjC.release(plan);
            poolPop(pool);
        }
    }

    /** The operations of a program block and of the blocks nested in them, skipping those with no device (constants). */
    private static void addOperations(long plan, long block, List<CoreMLComputePlan.Operation> operations) {
        long list = send(block, "operations");
        for (long i = 0; i < count(list); i++) {
            long operation = objectAt(list, i);
            long usage = send(plan, "computeDeviceUsageForMLProgramOperation:", operation);
            if (usage != 0) {
                long outputs = send(operation, "outputs");
                String name = count(outputs) > 0 ? string(send(objectAt(outputs, 0), "name")) : "";
                long cost = send(plan, "estimatedCostOfMLProgramOperation:", operation);
                double weight = cost == 0 ? Double.NaN : ObjC.sendDouble(cost, "weight");
                operations.add(new CoreMLComputePlan.Operation(name, string(send(operation, "operatorName")), device(send(usage, "preferredComputeDevice")),
                        devices(send(usage, "supportedComputeDevices")), weight));
            }
            long blocks = send(operation, "blocks");
            for (long b = 0; b < count(blocks); b++) {
                addOperations(plan, objectAt(blocks, b), operations);
            }
        }
    }

    // ---------------------------------------------------------------- Prediction

    /** Row-major strides, in elements. */
    private static long[] contiguousStrides(long[] shape) {
        long[] strides = new long[shape.length];
        long stride = 1;
        for (int i = shape.length - 1; i >= 0; i--) {
            strides[i] = stride;
            stride *= shape[i];
        }
        return strides;
    }

    /** {@code MLMultiArray} over memory it does not own (no deallocator); owned by the caller. */
    private static long wrap(long address, long[] shape, CoreMLDataType type) {
        MemorySegment error = FFMSupport.scratchPointer();
        long array = send(objcClass("MLMultiArray"), "alloc");
        array = send(array, "initWithDataPointer:shape:dataType:strides:deallocator:error:", address, nsNumbers(shape), type.value(), nsNumbers(contiguousStrides(shape)), 0L, error.address());
        if (array == 0) {
            throw new TornadoRuntimeException("[ERROR] Cannot wrap a TornadoVM buffer as a Core ML multi-array: " + errorMessage(error));
        }
        return array;
    }

    /**
     * The Core ML objects for one set of buffers of one model, built on first use and reused by every
     * later prediction on the same buffers: the input feature provider and the prediction options
     * that carry the output backings.
     */
    static final class Binding {
        private final long features;
        private final long backedOptions;
        private final long plainOptions;
        private final long[] outputNames;
        private boolean useBackings = true;

        private Binding(long features, long backedOptions, long plainOptions, long[] outputNames) {
            this.features = features;
            this.backedOptions = backedOptions;
            this.plainOptions = plainOptions;
            this.outputNames = outputNames;
        }

        void release() {
            ObjC.release(features);
            ObjC.release(backedOptions);
            ObjC.release(plainOptions);
            for (long name : outputNames) {
                ObjC.release(name);
            }
        }
    }

    /** The key of a binding: the model, and the address, type and size of every argument. */
    record BindingKey(CoreMLModel model, long[] addresses, CoreMLDataType[] types, long[] sizes) {
        @Override
        public boolean equals(Object o) {
            return o instanceof BindingKey k && model == k.model && Arrays.equals(addresses, k.addresses) && Arrays.equals(types, k.types) && Arrays.equals(sizes, k.sizes);
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(model) + Arrays.hashCode(addresses);
        }
    }

    /** Builds the binding of a model's arguments; called inside an autorelease pool. */
    static Binding bind(CoreMLModel model, CoreMLDataType[] types, long[] addresses) {
        List<Feature> inputs = model.getInputs();
        List<Feature> outputs = model.getOutputs();
        long[] inputNames = new long[inputs.size()];
        long[] inputValues = new long[inputs.size()];
        for (int i = 0; i < inputs.size(); i++) {
            Feature feature = inputs.get(i);
            long array = wrap(addresses[i], feature.shape(), types[i]);
            inputNames[i] = nsString(feature.name());
            inputValues[i] = send(objcClass("MLFeatureValue"), "featureValueWithMultiArray:", array);
            ObjC.release(array);
        }
        MemorySegment error = FFMSupport.scratchPointer();
        long features = send(send(objcClass("MLDictionaryFeatureProvider"), "alloc"), "initWithDictionary:error:", nsDictionary(inputNames, inputValues), error.address());
        if (features == 0) {
            throw new TornadoRuntimeException("[ERROR] Cannot build the Core ML inputs of " + model.getPath() + ": " + errorMessage(error));
        }

        Map<Long, Long> backings = new LinkedHashMap<>();
        long[] outputNames = new long[outputs.size()];
        for (int o = 0; o < outputs.size(); o++) {
            Feature feature = outputs.get(o);
            int position = inputs.size() + o;
            outputNames[o] = nsString(feature.name());
            ObjC.retain(outputNames[o]);
            // An output whose shape the description leaves open cannot have a backing: Core ML requires
            // the backing's shape to be the output's.
            // A backing of another type is refused, which a prediction with a state cannot recover from.
            if (feature.shape().length > 0 && (model.getStates().isEmpty() || types[position] == feature.dataType())) {
                long array = wrap(addresses[position], feature.shape(), types[position]);
                backings.put(outputNames[o], array);
            }
        }
        long backedOptions = newObject("MLPredictionOptions");
        if (!backings.isEmpty()) {
            long[] keys = backings.keySet().stream().mapToLong(Long::longValue).toArray();
            long[] values = backings.values().stream().mapToLong(Long::longValue).toArray();
            send(backedOptions, "setOutputBackings:", nsDictionary(keys, values));
            for (long array : values) {
                ObjC.release(array);
            }
        }
        return new Binding(features, backedOptions, newObject("MLPredictionOptions"), outputNames);
    }

    /** The models an asynchronous prediction is running on; guarded by the monitor of each model. */
    private static final Set<CoreMLModel> RUNNING = ConcurrentHashMap.newKeySet();

    /** Waits until no asynchronous prediction of {@code model} is running. The caller holds the model's monitor. */
    public static void awaitIdle(CoreMLModel model) {
        boolean interrupted = false;
        while (RUNNING.contains(model)) {
            try {
                model.wait();
            } catch (InterruptedException e) {
                // Core ML is still using the model and the caller's buffers: keep waiting.
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void idle(CoreMLModel model) {
        synchronized (model) {
            RUNNING.remove(model);
            model.notifyAll();
        }
    }

    /** One prediction: the model, its state or null, and the task's arrays. */
    record Call(CoreMLModel model, CoreMLState state, CoreMLDataType[] types, long[] addresses, long[] sizes) {

        boolean isOutput(int position) {
            return position >= model.getInputs().size();
        }

        /** Whether one of the predictions writes an array the other uses. */
        boolean conflictsWith(Call other) {
            for (int i = 0; i < addresses.length; i++) {
                for (int j = 0; j < other.addresses.length; j++) {
                    if ((isOutput(i) || other.isOutput(j)) && overlaps(i, other.addresses[j], other.sizes[j] * other.types[j].byteSize())) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** Whether an output of the prediction lies in this memory. */
        boolean writes(long address, long bytes) {
            for (int i = model.getInputs().size(); i < addresses.length; i++) {
                if (overlaps(i, address, bytes)) {
                    return true;
                }
            }
            return false;
        }

        private boolean overlaps(int position, long address, long bytes) {
            return addresses[position] < address + bytes && address < addresses[position] + sizes[position] * types[position].byteSize();
        }
    }

    /**
     * Runs one prediction on a binding of its arrays and makes sure every output is in its TornadoVM
     * buffer. Called inside an autorelease pool, with the monitor of the model.
     */
    static void predict(Call call, Binding binding) {
        awaitIdle(call.model);
        boolean backed = binding.useBackings;
        MemorySegment error = FFMSupport.scratchPointer();
        long result = run(call, binding, backed, error);
        if (result == 0) {
            result = predictAgain(call, binding, backed, errorMessage(error));
        }
        collect(call, binding, result);
    }

    /** Sends the synchronous prediction message; 0 after an error. */
    private static long run(Call call, Binding binding, boolean backed, MemorySegment error) {
        long handle = call.model.nativeHandle();
        long options = backed ? binding.backedOptions : binding.plainOptions;
        return call.state == null
                ? ObjC.send(handle, "predictionFromFeatures:options:error:", binding.features, options, error.address())
                : ObjC.send(handle, "predictionFromFeatures:usingState:options:error:", binding.features, call.state.nativeHandle(), options, error.address());
    }

    /**
     * After a failed prediction. A backing Core ML refuses (alignment, type) fails the whole
     * prediction, like any other error: predicting again without the backings tells them apart. A
     * prediction with a state is not repeated, because the failed one may have updated the state.
     */
    private static long predictAgain(Call call, Binding binding, boolean backed, String failure) {
        String path = call.model.getPath();
        if (!backed) {
            throw new TornadoRuntimeException("[ERROR] Core ML prediction of " + path + " failed: " + failure);
        }
        if (call.state != null) {
            binding.useBackings = false;
            throw new TornadoRuntimeException("[ERROR] Core ML prediction of " + path + " failed: " + failure
                    + ". Its state may have been updated: reset it before predicting again. Later predictions of this plan copy their outputs, in case Core ML refused to write them in place");
        }
        MemorySegment error = FFMSupport.scratchPointer();
        long result = run(call, binding, false, error);
        if (result == 0) {
            throw new TornadoRuntimeException("[ERROR] Core ML prediction of " + path + " failed: " + errorMessage(error) + " (with output backings: " + failure + ")");
        }
        // Only the backings were at fault: from now on this binding copies its outputs instead.
        binding.useBackings = false;
        System.err.println("[TornadoVM-CoreML] outputs of " + path + " are copied after each prediction instead of written in place: " + failure);
        return result;
    }

    /** An asynchronous prediction whose outputs have not been collected yet. */
    static final class Pending {
        private final Call call;
        private final Binding binding;
        private final boolean backed;
        private final ObjCBlock.ObjectHandler handler;

        private Pending(Call call, Binding binding) {
            this.call = call;
            this.binding = binding;
            this.backed = binding.useBackings;
            this.handler = new ObjCBlock.ObjectHandler(() -> idle(call.model));
        }

        Call call() {
            return call;
        }

        /** Waits for the prediction and puts its outputs in their TornadoVM buffers. */
        void finish() {
            long result = handler.join();
            long pool = poolPush();
            try {
                if (result != 0) {
                    collect(call, binding, result);
                } else {
                    synchronized (call.model) {
                        awaitIdle(call.model);
                        collect(call, binding, predictAgain(call, binding, backed, handler.errorMessage()));
                    }
                }
            } finally {
                ObjC.release(result);
                poolPop(pool);
            }
        }

        /** Waits for the prediction and drops its result; returns its error, or null. */
        String abandon() {
            ObjC.release(handler.join());
            return handler.errorMessage();
        }
    }

    /** Starts one prediction. Called inside an autorelease pool, with the monitor of the model. */
    static Pending start(Call call, Binding binding) {
        awaitIdle(call.model);
        long handle = call.model.nativeHandle();
        if (!ObjCBlock.isAvailable() || !ObjC.sendBoolean(handle, "respondsToSelector:", ObjC.sel("predictionFromFeatures:options:completionHandler:"))) {
            throw new TornadoLibraryTaskNotSupported("Asynchronous Core ML predictions need macOS 14 or newer");
        }
        long state = call.state == null ? 0 : call.state.nativeHandle();
        Pending pending = new Pending(call, binding);
        long options = pending.backed ? binding.backedOptions : binding.plainOptions;
        RUNNING.add(call.model);
        try {
            if (state == 0) {
                ObjC.send(handle, "predictionFromFeatures:options:completionHandler:", binding.features, options, pending.handler.block());
            } else {
                ObjC.send(handle, "predictionFromFeatures:usingState:options:completionHandler:", binding.features, state, options, pending.handler.block());
            }
        } catch (RuntimeException | Error e) {
            pending.handler.discard();
            idle(call.model);
            throw e;
        }
        return pending;
    }

    /** Copies the outputs Core ML did not write in place into their TornadoVM buffers. */
    private static void collect(Call call, Binding binding, long result) {
        CoreMLModel model = call.model;
        int numInputs = model.getInputs().size();
        for (int o = 0; o < binding.outputNames.length; o++) {
            int position = numInputs + o;
            Feature feature = model.getOutputs().get(o);
            long value = send(result, "featureValueForName:", binding.outputNames[o]);
            long array = value == 0 ? 0 : send(value, "multiArrayValue");
            if (array == 0) {
                throw new TornadoRuntimeException("[ERROR] Core ML model " + model.getPath() + " returned no multi-array " + feature.name());
            }
            long destination = call.addresses[position];
            if (send(array, "dataPointer") == destination) {
                IN_PLACE_OUTPUTS.incrementAndGet();
            } else {
                CoreMLDataType type = call.types[position];
                long elements = call.sizes[position];
                copyElements("output " + feature.name() + " of " + model.getPath(), array, FFMSupport.asSegment(destination, elements * type.byteSize()), type, elements, false);
                COPIED_OUTPUTS.incrementAndGet();
            }
        }
    }

    /**
     * Copies a multi-array of Core ML, which may have padded strides, into contiguous memory of
     * TornadoVM or back ({@code toMultiArray}), converting the elements.
     */
    private static void copyElements(String what, long array, MemorySegment memory, CoreMLDataType memoryType, long memoryElements, boolean toMultiArray) {
        CoreMLDataType arrayType = CoreMLDataType.of(send(array, "dataType"));
        long[] shape = longs(send(array, "shape"));
        long[] strides = longs(send(array, "strides"));
        long elements = 1;
        for (long d : shape) {
            elements *= d;
        }
        if (arrayType == null) {
            throw new TornadoLibraryTaskNotSupported("Core ML " + what + " has an unsupported element type");
        }
        if (elements != memoryElements) {
            throw new TornadoRuntimeException("[ERROR] Core ML " + what + " has " + elements + " elements " + Arrays.toString(shape) + "; its TornadoVM array has " + memoryElements);
        }
        long extent = 1;
        for (int d = 0; d < shape.length; d++) {
            extent += (shape[d] - 1) * strides[d];
        }
        MemorySegment multiArray = FFMSupport.asSegment(send(array, "dataPointer"), extent * arrayType.byteSize());
        if (arrayType == memoryType && Arrays.equals(strides, contiguousStrides(shape))) {
            long bytes = elements * arrayType.byteSize();
            MemorySegment.copy(toMultiArray ? memory : multiArray, 0, toMultiArray ? multiArray : memory, 0, bytes);
            return;
        }
        long[] index = new long[shape.length];
        for (long i = 0; i < elements; i++) {
            long offset = 0;
            for (int d = 0; d < shape.length; d++) {
                offset += index[d] * strides[d];
            }
            if (toMultiArray) {
                write(multiArray, arrayType, offset, read(memory, memoryType, i));
            } else {
                write(memory, memoryType, i, read(multiArray, arrayType, offset));
            }
            for (int d = shape.length - 1; d >= 0; d--) {
                if (++index[d] < shape[d]) {
                    break;
                }
                index[d] = 0;
            }
        }
    }

    private static double read(MemorySegment segment, CoreMLDataType type, long index) {
        return switch (type) {
            case FLOAT32 -> segment.getAtIndex(ValueLayout.JAVA_FLOAT, index);
            case FLOAT16 -> Float.float16ToFloat(segment.getAtIndex(ValueLayout.JAVA_SHORT, index));
            case FLOAT64 -> segment.getAtIndex(ValueLayout.JAVA_DOUBLE, index);
            case INT32 -> segment.getAtIndex(ValueLayout.JAVA_INT, index);
            case INT8 -> segment.get(ValueLayout.JAVA_BYTE, index);
        };
    }

    private static void write(MemorySegment segment, CoreMLDataType type, long index, double value) {
        switch (type) {
            case FLOAT32 -> segment.setAtIndex(ValueLayout.JAVA_FLOAT, index, (float) value);
            case FLOAT16 -> segment.setAtIndex(ValueLayout.JAVA_SHORT, index, Float.floatToFloat16((float) value));
            case FLOAT64 -> segment.setAtIndex(ValueLayout.JAVA_DOUBLE, index, value);
            case INT32 -> segment.setAtIndex(ValueLayout.JAVA_INT, index, (int) Math.rint(value));
            case INT8 -> segment.set(ValueLayout.JAVA_BYTE, index, (byte) Math.clamp(Math.rint(value), Byte.MIN_VALUE, Byte.MAX_VALUE));
        }
    }
}
