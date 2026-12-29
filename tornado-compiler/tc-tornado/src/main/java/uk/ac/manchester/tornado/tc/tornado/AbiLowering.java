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
package uk.ac.manchester.tornado.tc.tornado;

import java.util.ArrayList;
import java.util.List;

import uk.ac.manchester.tornado.tc.ir.ApiTypes;
import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.IrPrinter;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Type.ArrayType;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * TornadoVM kernel ABI lowering: Java-level arrays become byte pointers
 * into global memory, following the native-array layout that TornadoVM's runtime uses: the elements
 * only, element 0 at the pointer itself. The same holds for an array allocated by TornadoVM, a
 * {@code deviceView} of memory a foreign library owns and a Java array.
 *
 * <ul>
 * <li>{@code array<T>} parameters become {@code ptr<global>} (the value is retyped in place).</li>
 * <li>{@code array.load %a[%i]} becomes {@code load(ptr.index T %a[%i])}.</li>
 * <li>{@code array.store} likewise becomes a {@code store}.</li>
 * <li>{@code array.length %a} becomes the array's element count: a constant when the runtime said
 * what it is ({@link ValueSpecialisation} folds most of these first), otherwise a hidden {@code i64}
 * parameter (see below), never a read of the device buffer.</li>
 * <li>An unused {@code KernelContext} parameter is removed from the signature.</li>
 * </ul>
 *
 * <p><b>Hidden length parameters.</b> A length that does not fold is passed as a trailing {@code i64}
 * parameter, one per array parameter, in parameter order ({@link Result#lengthArguments()}). Merged
 * arrays carry it in a companion block argument; array fields read it from
 * {@link ObjectLayout#ARRAY_LENGTH_OFFSET}; device-launched kernels take one for every array.</p>
 *
 * <p>Error codes: {@code TC-E3101} construct not yet supported by ABI lowering;
 * {@code TC-E3104} {@code getSize()} in a device function on an array whose length it is not given.</p>
 */
public final class AbiLowering {

    /** What the function being lowered is, which decides where an unknown array length can come from. */
    public enum Mode {
        /** A kernel the runtime launches: unknown lengths become hidden parameters. */
        KERNEL,
        /** A kernel launched from the device: every array parameter gets a hidden length parameter. */
        DEVICE_LAUNCHED,
        /** A device function with a fixed signature: an unknown length cannot be lowered. */
        DEVICE_FUNCTION
    }

    /** The diagnostics, and the positions of the arrays given hidden length parameters (see the class doc). */
    public record Result(List<Diagnostic> diagnostics, List<Integer> lengthArguments) {
    }

    /** The lengths the runtime gave, by parameter position (Java order). */
    private final java.util.Map<Integer, Long> knownLengths;
    private final Mode mode;

    /** Position (Java parameter order) of each array parameter. */
    private final java.util.Map<Value, Integer> positions = new java.util.IdentityHashMap<>();
    /** The element count of each array value whose length was asked for. */
    private final java.util.Map<Value, Value> lengths = new java.util.IdentityHashMap<>();
    /** The hidden length parameter of each array parameter that has one. */
    private final java.util.Map<Value, Value> hiddenLengths = new java.util.IdentityHashMap<>();
    private final List<Integer> lengthArguments = new ArrayList<>();
    /** For an array read from an object field: the object and the field's offset in its device copy. */
    private final java.util.Map<Value, FieldSlot> fieldArrays = new java.util.IdentityHashMap<>();
    /** The function being lowered. */
    private Function function;

    private final TargetCaps target;
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    /** Element type of each array parameter, recorded before parameters become pointers. */
    private final java.util.Map<Value, Type> elements = new java.util.IdentityHashMap<>();


    /** Layouts of the object arguments' device copies, by simple class name. */
    private final java.util.Map<String, ObjectLayout> layouts;
    /** Class of each object-valued pointer (parameters and loaded references). */
    private final java.util.Map<Value, String> classes = new java.util.IdentityHashMap<>();
    private final java.util.Map<FieldKey, Value> references = new java.util.HashMap<>();

    private AbiLowering(TargetCaps target, java.util.Map<String, ObjectLayout> layouts, java.util.Map<Integer, Long> knownLengths, Mode mode) {
        this.target = target;
        this.layouts = layouts;
        this.knownLengths = knownLengths;
        this.mode = mode;
    }

    /** Lowers {@code function} in place; returns diagnostics for constructs it cannot lower. */
    public static List<Diagnostic> run(Function function, TargetCaps target) {
        return run(function, target, List.of());
    }

    /** As {@link #run(Function, TargetCaps)}, with the layouts of object arguments ({@link ObjectLayout}). */
    public static List<Diagnostic> run(Function function, TargetCaps target, List<ObjectLayout> layouts) {
        return lower(function, target, layouts, java.util.Map.of(), Mode.KERNEL).diagnostics();
    }

    /**
     * As {@link #run(Function, TargetCaps, List)}, with the lengths the runtime gave by parameter
     * position ({@code knownLengths}) and what kind of function this is.
     */
    public static Result lower(Function function, TargetCaps target, List<ObjectLayout> layouts, java.util.Map<Integer, Long> knownLengths, Mode mode) {
        var byName = new java.util.HashMap<String, ObjectLayout>();
        layouts.forEach(l -> byName.putIfAbsent(l.className(), l));
        var lowering = new AbiLowering(target, byName, knownLengths, mode);
        lowering.lower(function);
        return new Result(List.copyOf(lowering.diagnostics), List.copyOf(lowering.lengthArguments));
    }

    private void lower(Function function) {
        this.function = function;
        var printer = new IrPrinter(false);
        printer.printFunction(function);
        // Snapshot the parameter positions: the loop below removes parameters (an unused KernelContext),
        // which would shift the positions the length facts refer to.
        var original = List.copyOf(function.params());
        for (int position = 0; position < original.size(); position++) {
            var param = original.get(position);
            switch (param.type()) {
                case ArrayType(var element) -> {
                    elements.put(param, element);
                    positions.put(param, position);
                    param.setType(new Type.PointerType(AddressSpace.GLOBAL));
                }
                // The ABI drops KernelContext: its uses were replaced by intrinsics in the frontend.
                // and AtomicIntegers: they are slots of the atomics region (AtomicSlots), not arguments.
                case Type.ObjectType o when (o.equals(ApiTypes.KERNEL_CONTEXT) || o.equals(ApiTypes.TILE_CONTEXT) || o.equals(ApiTypes.ATOMIC_INTEGER)) && !param.hasUses() -> function.entry().removeArg(param);
                case Type.VectorType vec -> lowerVectorParam(function, param, vec);
                case Type.ObjectType o when layouts.containsKey(o.className()) -> {
                    classes.put(param, o.className());
                    param.setType(new Type.PointerType(AddressSpace.GLOBAL));
                }
                case Type.ObjectType o -> diagnostics.add(new Diagnostic("TC-E3101", "object parameters are not lowered yet: " + o.text(), "%" + printer.name(param), uk.ac.manchester.tornado.tc.ir.Loc.UNKNOWN));
                default -> {
                }
            }
        }
        // An array chosen at run time (a ternary, a loop-carried array) reaches a block argument: it is
        // the same device pointer as the parameters that flow into it.
        for (var block : function.blocks()) {
            if (block == function.entry()) {
                continue;
            }
            for (var arg : block.args()) {
                if (arg.type() instanceof ArrayType(var element)) {
                    elements.put(arg, element);
                    arg.setType(new Type.PointerType(AddressSpace.GLOBAL));
                }
            }
        }
        addHiddenLengthParameters(function, original);
        for (var param : original) {
            retypeByteArray(param);
        }
        // Dominator order: a reference is lowered (and its class known) before the fields read through it.
        for (var block : new uk.ac.manchester.tornado.tc.ir.analysis.DominatorTree(function).reversePostorder()) {
            for (var inst : List.copyOf(block.insts())) {
                switch (inst.opcode()) {
                    case Opcode.ArrayLoad _l -> lowerLoad(inst);
                    case Opcode.ArrayStore _s -> lowerStore(inst);
                    // After every field is lowered (below): a length can come from a field's slot.
                    case Opcode.ArrayLength _l -> {
                    }
                    case Opcode.FieldLoad(var field) when classes.containsKey(inst.operand(0)) -> lowerField(inst, field, printer);
                    case Opcode.Intrinsic(var name) when name.startsWith("tornado.atomic.") && elements.containsKey(inst.operand(0)) -> lowerAtomic(inst);
                    // A device launch passes arrays as they are: the child has the same ABI.
                    // Their lengths are added below, once every field is lowered.
                    case Opcode.Intrinsic(var name) when name.equals("tornado.device_launch") -> {
                    }
                    case Opcode.FieldLoad _f -> unsupported(inst, printer);
                    case Opcode.FieldStore(var field) when classes.containsKey(inst.operand(0)) -> lowerFieldStore(inst, field, printer);
                    case Opcode.FieldStore _f -> unsupported(inst, printer);
                    default -> {
                    }
                }
            }
        }
        for (var block : function.blocks()) {
            for (var inst : List.copyOf(block.insts())) {
                if (inst.opcode() instanceof Opcode.ArrayLength) {
                    lowerLength(inst, printer);
                } else if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.device_launch")) {
                    passLaunchLengths(inst, printer);
                }
            }
        }
    }

    /** The values whose length the function asks for: {@code array.length} operands and arrays launched with. */
    private List<Value> lengthDemands(Function function) {
        var demands = new ArrayList<Value>();
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.ArrayLength) {
                    demands.add(inst.operand(0));
                } else if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.device_launch")) {
                    for (int k = LAUNCH_SIZES; k < inst.operandCount(); k++) {
                        if (elements.containsKey(inst.operand(k))) {
                            demands.add(inst.operand(k));
                        }
                    }
                }
            }
        }
        return demands;
    }

    /** Operands of {@code tornado.device_launch} before the child's arguments: three global and three local sizes. */
    private static final int LAUNCH_SIZES = 6;

    /**
     * Appends a hidden {@code i64} length parameter, in parameter order, for each array parameter whose
     * length is asked for (directly or through the block arguments it reaches) and not known. A kernel
     * launched from the device gets one for every array parameter: its launcher passes them all.
     */
    private void addHiddenLengthParameters(Function function, List<uk.ac.manchester.tornado.tc.ir.BlockArg> original) {
        var needed = new java.util.HashSet<Value>();
        if (mode == Mode.DEVICE_LAUNCHED) {
            needed.addAll(positions.keySet());
        } else if (mode == Mode.KERNEL) {
            var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Value, Boolean>());
            for (var demand : lengthDemands(function)) {
                collectRoots(function, demand, needed, seen);
            }
        }
        for (var param : original) {
            Integer position = positions.get(param);
            if (position == null || !needed.contains(param) || mode != Mode.DEVICE_LAUNCHED && knownLengths.containsKey(position)) {
                continue;
            }
            var hidden = function.entry().addArg(Type.I64, (param.name().isEmpty() ? "a" + position : param.name()) + "_len");
            hiddenLengths.put(param, hidden);
            lengthArguments.add(position);
        }
    }

    /** The array parameters that can reach {@code value}, through block arguments. */
    private void collectRoots(Function function, Value value, java.util.Set<Value> roots, java.util.Set<Value> seen) {
        if (!seen.add(value)) {
            return;
        }
        if (positions.containsKey(value)) {
            roots.add(value);
        } else if (value instanceof uk.ac.manchester.tornado.tc.ir.BlockArg arg && arg.block() != function.entry()) {
            for (var incoming : incoming(function, arg.block(), arg.block().args().indexOf(arg))) {
                collectRoots(function, incoming, roots, seen);
            }
        }
    }

    /**
     * The element count ({@code i64}) of {@code array}, or null after a diagnostic when it cannot be
     * had. Memoised per value, so every use shares one value.
     */
    private Value lengthOf(Value array, Inst user, IrPrinter printer) {
        var known = lengths.get(array);
        if (known != null) {
            return known;
        }
        Value length;
        if (positions.containsKey(array)) {
            int position = positions.get(array);
            if (hiddenLengths.containsKey(array)) {
                length = hiddenLengths.get(array);
            } else if (knownLengths.containsKey(position)) {
                length = atEntry().constInt(Type.I64, knownLengths.get(position));
                length.setDerivedName(array.name() + "_len");
            } else {
                // A device function's signature is the foreign caller's: there is nowhere to pass a length in.
                diagnostics.add(new Diagnostic("TC-E3104", "getSize() on an array whose length this device function is not given: pass the length as an int parameter",
                        "%" + array.name(), user.loc()));
                return null;
            }
        } else if (fieldArrays.get(array) instanceof FieldSlot(var object, var offset)) {
            var b = afterDefinition(array);
            length = b.load(b.pointerOffset(object, b.constInt(Type.I64, (long) offset + ObjectLayout.ARRAY_LENGTH_OFFSET)), Type.I64);
            length.setDerivedName(array.name() + "_len");
        } else if (array instanceof uk.ac.manchester.tornado.tc.ir.BlockArg arg && arg.block() != function.entry() && elements.containsKey(arg)) {
            // An array chosen at run time: its length travels with it, in a companion block argument.
            var block = arg.block();
            var incoming = new ArrayList<java.util.Map.Entry<Inst, Integer>>();
            var values = new ArrayList<Value>();
            int index = block.args().indexOf(arg);
            for (var predecessor : function.blocks()) {
                var terminator = predecessor.terminator().orElse(null);
                if (terminator == null) {
                    continue;
                }
                for (int s = 0; s < terminator.successors().size(); s++) {
                    var successor = terminator.successors().get(s);
                    if (successor.target() == block && index < successor.args().size()) {
                        incoming.add(java.util.Map.entry(terminator, s));
                        values.add(successor.args().get(index));
                    }
                }
            }
            var companion = block.addArg(Type.I64, (arg.name().isEmpty() ? "a" : arg.name()) + "_len");
            lengths.put(array, companion);
            for (int k = 0; k < incoming.size(); k++) {
                var value = lengthOf(values.get(k), user, printer);
                if (value == null) {
                    return null;
                }
                incoming.get(k).getKey().addSuccessorArg(incoming.get(k).getValue(), value);
            }
            return companion;
        } else {
            diagnostics.add(new Diagnostic("TC-E3101", "the length of this array is not known on the device", printer.instText(user), user.loc()));
            return null;
        }
        lengths.put(array, length);
        return length;
    }

    /** A builder at the top of the entry block, where a value dominates every use. */
    private IrBuilder atEntry() {
        var entry = function.entry();
        var b = new IrBuilder(entry);
        return entry.insts().isEmpty() ? b.atEnd(entry) : b.before(entry.insts().get(0));
    }

    /** A kernel launched from the device takes the lengths of its array arguments after them, in order. */
    private void passLaunchLengths(Inst launch, IrPrinter printer) {
        var added = new ArrayList<Value>();
        for (int k = LAUNCH_SIZES; k < launch.operandCount(); k++) {
            if (elements.containsKey(launch.operand(k))) {
                var length = lengthOf(launch.operand(k), launch, printer);
                if (length == null) {
                    return;
                }
                added.add(length);
            }
        }
        added.forEach(launch::addOperand);
    }


    private static List<Value> incoming(Function function, uk.ac.manchester.tornado.tc.ir.Block block, int index) {
        var values = new ArrayList<Value>();
        for (var predecessor : function.blocks()) {
            var terminator = predecessor.terminator().orElse(null);
            if (terminator == null) {
                continue;
            }
            for (var successor : terminator.successors()) {
                if (successor.target() == block && index < successor.args().size()) {
                    values.add(successor.args().get(index));
                }
            }
        }
        return values;
    }

    /**
     * A byte array read and written only as one wider type T, at offsets that are multiples of
     * sizeof(T) (an interface-mapped buffer of floats, {@code ByteArray.getFloat(4 * i)}), is indexed
     * as an array of T: its accesses become {@code data[offset / sizeof(T)]}, so the
     * emitter declares it {@code T *} as it does a FloatArray, and the device compiler
     * schedules its loads the same way (NBody over a mapped buffer: 3.7% slower on CUDA through an
     * {@code unsigned char *} with casts). Only the addressing changes: the bytes read are the same,
     * and {@code array.length} is still the byte count.
     */
    private void retypeByteArray(Value array) {
        if (!Type.I8.equals(elements.get(array))) {
            return;
        }
        Type wide = null;
        var accesses = new ArrayList<Inst>();
        for (var user : array.users()) {
            Type type;
            if (user.opcode() instanceof Opcode.ArrayLoad && user.operand(0) == array) {
                type = user.type();
            } else if (user.opcode() instanceof Opcode.ArrayStore && user.operand(0) == array && user.operand(2) != array) {
                type = user.operand(2).type();
            } else if (user.opcode() instanceof Opcode.ArrayLength) {
                continue;
            } else {
                return; // passed on, merged or read by an intrinsic: addressed in bytes there
            }
            if (!(type instanceof Type.IntType || type instanceof Type.FloatType || type instanceof Type.VectorType) || (wide != null && !wide.equals(type))) {
                return;
            }
            wide = type;
            accesses.add(user);
        }
        if (wide == null || sizeOf(wide) == 1) {
            return;
        }
        long size = sizeOf(wide);
        if (accesses.stream().anyMatch(a -> !divisible(a.operand(1), size))) {
            return;
        }
        for (var access : accesses) {
            access.setOperand(1, divide(IrBuilder.insertingBefore(access), access.operand(1), size));
        }
        elements.put(array, wide);
    }

    /** Whether {@code v} is, by its form, a multiple of {@code k}. */
    private static boolean divisible(Value v, long k) {
        if (!(v instanceof Inst inst)) {
            return false;
        }
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var c) -> c % k == 0;
            case Opcode.Binary(var op) when op == BinaryOp.MUL -> constantMultiple(inst.operand(1), k) || constantMultiple(inst.operand(0), k) || divisible(inst.operand(0), k) || divisible(inst.operand(1), k);
            case Opcode.Binary(var op) when op == BinaryOp.ADD || op == BinaryOp.SUB -> divisible(inst.operand(0), k) && divisible(inst.operand(1), k);
            case Opcode.Binary(var op) when op == BinaryOp.SHL -> constantMultiple(shifted(inst.operand(1)), k) || divisible(inst.operand(0), k);
            case Opcode.Convert(var op) when op == ConvertOp.SEXT || op == ConvertOp.ZEXT -> divisible(inst.operand(0), k);
            default -> false;
        };
    }

    private static boolean constantMultiple(Value v, long k) {
        return v instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var value) && value % k == 0;
    }

    /** {@code 1 << s} for a constant shift {@code s} (as a constant), else {@code v} itself. */
    private static Value shifted(Value v) {
        if (v instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var s) && s >= 0 && s < 62) {
            return new Inst(new Opcode.ConstInt(1L << s), c.type());
        }
        return v;
    }

    private static long constant(Value v) {
        return ((Opcode.ConstInt) ((Inst) v).opcode()).value();
    }

    /** {@code v / k}, exactly, for a {@code v} that {@link #divisible} accepts; built before {@code b}'s position. */
    private static Value divide(IrBuilder b, Value v, long k) {
        var inst = (Inst) v;
        boolean nsw = inst.hasAttribute("nsw");
        Value result = switch (inst.opcode()) {
            case Opcode.ConstInt(var c) -> b.constInt(inst.type(), c / k);
            case Opcode.Binary(var op) when op == BinaryOp.MUL -> {
                for (int side = 1; side >= 0; side--) {
                    if (constantMultiple(inst.operand(side), k)) {
                        long q = constant(inst.operand(side)) / k;
                        yield q == 1 ? inst.operand(1 - side) : b.binary(BinaryOp.MUL, inst.operand(1 - side), b.constInt(inst.type(), q));
                    }
                }
                yield divisible(inst.operand(0), k)
                        ? b.binary(BinaryOp.MUL, divide(b, inst.operand(0), k), inst.operand(1))
                        : b.binary(BinaryOp.MUL, inst.operand(0), divide(b, inst.operand(1), k));
            }
            case Opcode.Binary(var op) when op == BinaryOp.ADD || op == BinaryOp.SUB -> b.binary(op, divide(b, inst.operand(0), k), divide(b, inst.operand(1), k));
            case Opcode.Binary(var op) when op == BinaryOp.SHL -> {
                var by = shifted(inst.operand(1));
                if (constantMultiple(by, k)) {
                    long q = constant(by) / k;
                    yield q == 1 ? inst.operand(0) : b.binary(BinaryOp.MUL, inst.operand(0), b.constInt(inst.type(), q));
                }
                yield b.binary(BinaryOp.SHL, divide(b, inst.operand(0), k), inst.operand(1));
            }
            case Opcode.Convert(var op) -> b.convert(op, divide(b, inst.operand(0), k), inst.type());
            default -> throw new IllegalStateException("not divisible: " + inst);
        };
        if (nsw && result instanceof Inst r && r != inst.operand(0) && r != inst.operand(inst.operandCount() - 1) && r.opcode() instanceof Opcode.Binary) {
            ParallelLoopLowering.noSignedWrap(r);
        }
        return result;
    }

    private void lowerLoad(Inst inst) {
        var b = IrBuilder.insertingBefore(inst);
        // A byte array read as another type (ByteArray.getHalfFloat) is indexed in bytes.
        var address = elementAddress(b, inst.operand(0), inst.operand(1), elements.getOrDefault(inst.operand(0), inst.type()));
        var load = b.load(address, inst.type());
        load.setName(inst.name());
        inst.replaceAllUsesWith(load);
        inst.erase();
    }

    private void lowerStore(Inst inst) {
        var b = IrBuilder.insertingBefore(inst);
        var address = elementAddress(b, inst.operand(0), inst.operand(1), elements.getOrDefault(inst.operand(0), inst.operand(2).type()));
        b.store(address, inst.operand(2));
        inst.erase();
    }

    /**
     * A field of an object argument's device copy: primitives in place at the field's JVM offset;
     * a reference as {@code object + 8 * u32} (the runtime's compressed relative offset).
     */
    private void lowerField(Inst inst, String field, IrPrinter printer) {
        var object = inst.operand(0);
        var layout = layouts.get(classes.get(object));
        var offset = layout.offsets().get(field);
        if (offset == null) {
            diagnostics.add(new Diagnostic("TC-E3102", "field '" + field + "' is not in the device layout of " + layout.className(), printer.instText(inst), inst.loc()));
            return;
        }
        Value result;
        if (inst.type() instanceof ArrayType || inst.type() instanceof Type.ObjectType) {
            // Reference fields cannot be written on the device (lowerFieldStore): decode each one once,
            // where its object is defined, instead of once per access (a 16-lane vector loop otherwise
            // re-derives the storage base per lane and spills past the register budget).
            var key = new FieldKey(object, field);
            result = references.get(key);
            if (result == null) {
                var b = afterDefinition(object);
                result = reference(b, object, b.pointerOffset(object, b.constInt(Type.I64, offset)));
                switch (inst.type()) {
                    case ArrayType(var element) -> {
                        elements.put(result, element);
                        fieldArrays.put(result, new FieldSlot(object, offset));
                    }
                    case Type.ObjectType o -> classes.put(result, layout.referenceClasses().getOrDefault(field, o.className()));
                    default -> throw new IllegalStateException();
                }
                result.setName(inst.name().isEmpty() || inst.name().chars().allMatch(Character::isDigit) ? object.name() + "_" + field : inst.name());
                references.put(key, result);
            }
        } else {
            var b = IrBuilder.insertingBefore(inst);
            result = b.load(b.pointerOffset(object, b.constInt(Type.I64, offset)), inst.type());
            result.setName(inst.name().isEmpty() || inst.name().chars().allMatch(Character::isDigit) ? object.name() + "_" + field : inst.name());
        }
        inst.replaceAllUsesWith(result);
        inst.erase();
    }

    /**
     * A vector argument ({@code Float4} …) arrives as a pointer to its lanes (the runtime copies the
     * vector's storage array); the kernel works on the value loaded at entry.
     */
    private static void lowerVectorParam(Function function, uk.ac.manchester.tornado.tc.ir.BlockArg param, Type.VectorType vec) {
        // Once per user: an instruction using the parameter twice is listed twice.
        var users = List.copyOf(new java.util.LinkedHashSet<>(param.users()));
        param.setType(new Type.PointerType(AddressSpace.GLOBAL));
        var entry = function.entry();
        var first = entry.insts().isEmpty() ? null : entry.insts().get(0);
        var b = first == null ? new IrBuilder(entry).atEnd(entry) : new IrBuilder(entry).before(first);
        var lanes = new java.util.ArrayList<Value>();
        for (int l = 0; l < vec.length(); l++) {
            var address = b.pointerIndex(param, b.constInt(Type.I32, l), vec.element());
            lanes.add(b.load(address, vec.element()));
        }
        var value = b.intrinsic("tornado.vector.make", vec, lanes);
        value.setName(param.name());
        for (var user : users) {
            // A vector parameter changed by setters: its lanes are stored back (the host copies them out).
            if (user.opcode() instanceof Opcode.Intrinsic(var name) && name.equals("tornado.vector.store_param") && user.operand(0) == param) {
                var updated = user.operand(1);
                if (updated != param) {
                    var s = IrBuilder.insertingBefore(user);
                    for (int l = 0; l < vec.length(); l++) {
                        var address = s.pointerIndex(param, s.constInt(Type.I32, l), vec.element());
                        s.store(address, s.intrinsic("tornado.vector.lane", uk.ac.manchester.tornado.tc.ir.Immediates.of("lane", l), vec.element(), List.of(updated == param ? value : updated)));
                    }
                }
                user.erase();
                continue;
            }
            for (int k = 0; k < user.operandCount(); k++) {
                if (user.operand(k) == param) {
                    user.setOperand(k, value);
                }
            }
        }
    }

    /** A primitive field written in the object's device copy (the runtime copies the fields back). */
    private void lowerFieldStore(Inst inst, String field, IrPrinter printer) {
        var object = inst.operand(0);
        var layout = layouts.get(classes.get(object));
        var offset = layout.offsets().get(field);
        var value = inst.operand(1);
        if (offset == null || !(value.type().isInteger() || value.type().isFloat())) {
            diagnostics.add(new Diagnostic("TC-E3102", "field '" + field + "' cannot be written in the device copy of " + layout.className(), printer.instText(inst), inst.loc()));
            return;
        }
        var b = IrBuilder.insertingBefore(inst);
        b.store(b.pointerOffset(object, b.constInt(Type.I64, offset)), value);
        inst.erase();
    }

    /** Where an array field is: the object's device copy and the field's offset in it. */
    private record FieldSlot(Value object, int offset) {
    }

    private record FieldKey(Value object, String field) {
        @Override
        public boolean equals(Object other) {
            return other instanceof FieldKey(var o, var f) && o == object && f.equals(field);
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(object) * 31 + field.hashCode();
        }
    }

    /** A builder inserting right after {@code value}'s definition (at the top of its block for a block argument). */
    private static IrBuilder afterDefinition(Value value) {
        if (value instanceof Inst def) {
            var insts = def.block().orElseThrow().insts();
            return IrBuilder.insertingBefore(insts.get(insts.indexOf(def) + 1));
        }
        var block = ((uk.ac.manchester.tornado.tc.ir.BlockArg) value).block();
        return IrBuilder.insertingBefore(block.insts().get(0));
    }

    private static Value reference(IrBuilder b, Value object, Value address) {
        var compressed = b.load(address, Type.I32);
        var wide = b.convert(ConvertOp.ZEXT, compressed, Type.I64);
        var bytes = ParallelLoopLowering.noSignedWrap(b.binary(BinaryOp.MUL, wide, b.constInt(Type.I64, ObjectLayout.REFERENCE_SCALE)));
        return b.pointerOffset(object, bytes);
    }

    /** An atomic on a global array element: {@code (array, index, values...)} becomes {@code (address, values...)}. */
    private void lowerAtomic(Inst inst) {
        var b = IrBuilder.insertingBefore(inst);
        var operands = new java.util.ArrayList<Value>(inst.operands());
        var address = elementAddress(b, operands.get(0), operands.get(1), elements.get(operands.get(0)));
        operands.subList(0, 2).clear();
        operands.add(0, address);
        inst.setOperands(operands);
    }

    private void lowerLength(Inst inst, IrPrinter printer) {
        var count = lengthOf(inst.operand(0), inst, printer);
        if (count == null) {
            return;
        }
        Value length = count;
        if (!inst.type().equals(Type.I64)) {
            length = IrBuilder.insertingBefore(inst).convert(ConvertOp.TRUNC, count, Type.I32);
            if (!inst.name().isEmpty() && !inst.name().chars().allMatch(Character::isDigit)) {
                length.setName(inst.name());
            } else {
                length.setDerivedName(inst.operand(0).name() + "_len");
            }
        }
        inst.replaceAllUsesWith(length);
        inst.erase();
    }

    /**
     * {@code ptr.index T %array[%index]}: element 0 is at the array pointer itself, for a global
     * array as for a local (shared/private) one reached through an inlined helper. The access keeps
     * its element index; it is never spelled as a byte offset ({@code sext(index) * sizeof(T)}).
     */
    private Value elementAddress(IrBuilder b, Value array, Value index, Type element) {
        return b.pointerIndex(array, index, element);
    }

    static int sizeOf(Type type) {
        return switch (type) {
            case Type.IntType(var bits) -> bits == 1 ? 1 : bits / 8;
            case Type.FloatType f -> f.bits() / 8;
            case Type.VectorType(var element, var length) -> sizeOf(element) * length;
            default -> throw new IllegalArgumentException("no ABI size for " + type.text());
        };
    }

    private void unsupported(Inst inst, IrPrinter printer) {
        diagnostics.add(new Diagnostic("TC-E3101", "'" + inst.opcode().mnemonic() + "' is not lowered yet", printer.instText(inst), inst.loc()));
    }
}
