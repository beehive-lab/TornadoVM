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
 * into global memory, following the native-array layout that TornadoVM's runtime uses: a header of
 * {@link TargetCaps#arrayHeaderBytes()} bytes whose first 64-bit word is the element count, followed
 * by the elements.
 *
 * <ul>
 * <li>{@code array<T>} parameters become {@code ptr<global>} (the value is retyped in place).</li>
 * <li>{@code array.load %a[%i]} becomes {@code load(ptr.offset(ptr.offset(%a, header), sext(%i) * sizeof(T)))}.</li>
 * <li>{@code array.store} likewise becomes a {@code store}.</li>
 * <li>{@code array.length %a} becomes the array's element count: a constant when the runtime said
 * what it is ({@link ValueSpecialisation} folds most of these first), otherwise a hidden {@code i64}
 * parameter (see below), never a read of the device buffer.</li>
 * <li>An unused {@code KernelContext} parameter is removed from the signature.</li>
 * </ul>
 *
 * <p><b>Hidden length parameters.</b> A length the compiler cannot make a constant comes from a hidden
 * {@code i64} parameter, appended after the user parameters, one per array parameter whose length the
 * kernel still reads, in parameter order. {@link Result#lengthArguments()} lists the positions (Java
 * parameter order) they belong to, for the runtime to pass the lengths at launch. A kernel whose
 * lengths all fold has none. An array chosen at run time (a block argument) carries its length in a
 * companion block argument; an array read from an object field takes it from the field's slot in the
 * object's device copy ({@link ObjectLayout#ARRAY_LENGTH_OFFSET}). A kernel launched from the device
 * takes a hidden length for every array parameter, and the launching kernel passes them.</p>
 *
 * <p>A parameter may instead be <b>headerless</b>: a {@code deviceView} bound to memory a foreign
 * library owns, laid out as that library laid it out, with no header in front of the elements.
 * Element {@code i} of such a parameter is at {@code base + i * sizeof(T)}, and {@code array.length}
 * on it cannot be lowered at all -- there is no header to read it from -- so it must have been
 * folded to a constant by {@link ValueSpecialisation} first. The two kinds are per argument: one
 * kernel can take a headered input, a headerless input and a headerless output at once.</p>
 *
 * <p>Error codes: {@code TC-E3101} construct not yet supported by ABI lowering;
 * {@code TC-E3104} {@code getSize()} in a device function on an array whose length it is not given;
 * {@code TC-E3105} a value that is headered on one path and headerless on another.</p>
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

    /**
     * The outcome of lowering: the diagnostics, and the positions (Java parameter order) of the array
     * parameters whose lengths follow the user parameters as hidden {@code i64} parameters, in order.
     */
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

    /** Indices (Java parameter order) of the array parameters that carry no header. */
    private final java.util.Set<Integer> headerlessParams;

    /** Array values -- parameters and the block arguments they flow into -- that carry no header. */
    private final java.util.Set<Value> headerless = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** Layouts of the object arguments' device copies, by simple class name. */
    private final java.util.Map<String, ObjectLayout> layouts;
    /** Class of each object-valued pointer (parameters and loaded references). */
    private final java.util.Map<Value, String> classes = new java.util.IdentityHashMap<>();
    private final java.util.Map<FieldKey, Value> references = new java.util.HashMap<>();

    private AbiLowering(TargetCaps target, java.util.Map<String, ObjectLayout> layouts, java.util.Set<Integer> headerlessParams, java.util.Map<Integer, Long> knownLengths, Mode mode) {
        this.target = target;
        this.layouts = layouts;
        this.headerlessParams = headerlessParams;
        this.knownLengths = knownLengths;
        this.mode = mode;
    }

    /** Lowers {@code function} in place; returns diagnostics for constructs it cannot lower. */
    public static List<Diagnostic> run(Function function, TargetCaps target) {
        return run(function, target, List.of());
    }

    /** As {@link #run(Function, TargetCaps)}, with the layouts of object arguments ({@link ObjectLayout}). */
    public static List<Diagnostic> run(Function function, TargetCaps target, List<ObjectLayout> layouts) {
        return run(function, target, layouts, java.util.Set.of());
    }

    /**
     * As {@link #run(Function, TargetCaps, List)}, with the parameter positions (Java order) that are
     * headerless device views and so are addressed from the parameter itself rather than past a header.
     */
    public static List<Diagnostic> run(Function function, TargetCaps target, List<ObjectLayout> layouts, java.util.Set<Integer> headerlessParams) {
        return lower(function, target, layouts, headerlessParams, java.util.Map.of(), Mode.KERNEL).diagnostics();
    }

    /**
     * As {@link #run(Function, TargetCaps, List, java.util.Set)}, with the lengths the runtime gave by
     * parameter position ({@code knownLengths}) and what kind of function this is.
     */
    public static Result lower(Function function, TargetCaps target, List<ObjectLayout> layouts, java.util.Set<Integer> headerlessParams, java.util.Map<Integer, Long> knownLengths,
            Mode mode) {
        var byName = new java.util.HashMap<String, ObjectLayout>();
        layouts.forEach(l -> byName.putIfAbsent(l.className(), l));
        var lowering = new AbiLowering(target, byName, headerlessParams, knownLengths, mode);
        lowering.lower(function);
        return new Result(List.copyOf(lowering.diagnostics), List.copyOf(lowering.lengthArguments));
    }

    private void lower(Function function) {
        this.function = function;
        var printer = new IrPrinter(false);
        printer.printFunction(function);
        // The positions the headerless facts refer to are positions in the function's parameter list
        // as it arrives. This loop also removes parameters from that same list, so asking the live
        // list where a parameter is gives a different answer once anything before it has gone: an
        // unused KernelContext ahead of the arrays shifts every later array down one, and the first
        // headerless input is then taken for a conventional one and read a header's width into the
        // buffer. Fix the positions first, from a snapshot, and the removals cannot move them.
        var original = List.copyOf(function.params());
        for (int position = 0; position < original.size(); position++) {
            var param = original.get(position);
            switch (param.type()) {
                case ArrayType(var element) -> {
                    elements.put(param, element);
                    positions.put(param, position);
                    if (headerlessParams.contains(position)) {
                        headerless.add(param);
                    }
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
        propagateHeaderless(function, printer);
        addHiddenLengthParameters(function, original);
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
                    // A device launch passes arrays as they are (header included): the child has the same ABI.
                    // Their lengths are added below, once every field is lowered.
                    case Opcode.Intrinsic(var name) when name.equals("tornado.device_launch") -> {
                    }
                    // Other intrinsics taking a whole array (mmaStore) get its data pointer.
                    case Opcode.Intrinsic _i when inst.operands().stream().anyMatch(elements::containsKey) -> {
                        var b = IrBuilder.insertingBefore(inst);
                        for (int k = 0; k < inst.operandCount(); k++) {
                            if (elements.containsKey(inst.operand(k))) {
                                var array = inst.operand(k);
                                long header = headerBytesOf(array);
                                if (header != 0) {
                                    var data = b.pointerOffset(array, b.constInt(Type.I64, header));
                                    data.setDerivedName(array.name().isEmpty() ? "data" : array.name() + "_data");
                                    inst.setOperand(k, data);
                                }
                            }
                        }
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

    /**
     * An array chosen at run time reaches a block argument from several places. It is headerless only
     * if every array that can reach it is: mixing the two would make one of them read at the wrong
     * address, so a merge of both is refused rather than lowered one way or the other. Iterated to a
     * fixed point, since a block argument can feed another one (a loop-carried array).
     */
    private void propagateHeaderless(Function function, IrPrinter printer) {
        if (headerlessParams.isEmpty()) {
            return;
        }
        // Optimistic, not pessimistic: assume every array block argument is headerless, then demote
        // the ones an incoming headered value reaches. Growing a known-headerless set instead never
        // terminates on a cycle, because the backedge is the argument being decided, so a loop over
        // two headerless arrays would be refused as a mix although no headered array is in it.
        var candidates = new ArrayList<uk.ac.manchester.tornado.tc.ir.BlockArg>();
        for (var block : function.blocks()) {
            if (block == function.entry()) {
                continue;
            }
            for (var arg : block.args()) {
                if (elements.containsKey(arg)) {
                    candidates.add(arg);
                    headerless.add(arg);
                }
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var arg : candidates) {
                if (!headerless.contains(arg)) {
                    continue;
                }
                var block = arg.block();
                int index = block.args().indexOf(arg);
                for (var incoming : incoming(function, block, index)) {
                    if (!headerless.contains(incoming)) {
                        headerless.remove(arg);
                        changed = true;
                        break;
                    }
                }
            }
        }
        // Now that the solution has settled, a merge that really does mix the two layouts is one
        // whose incoming values disagree. Those are refused: the two are addressed differently and
        // there is no single correct way to read the result.
        for (var arg : candidates) {
            var block = arg.block();
            int index = block.args().indexOf(arg);
            if (mixesLayouts(function, block, index)) {
                diagnostics.add(new Diagnostic("TC-E3105", "the array reaching this point is a headerless device view on one path and a normal array on another, "
                        + "and the two are addressed differently; keep them apart", "%" + printer.name(arg), uk.ac.manchester.tornado.tc.ir.Loc.UNKNOWN));
            }
        }
    }

    private boolean mixesLayouts(Function function, uk.ac.manchester.tornado.tc.ir.Block block, int index) {
        boolean withHeader = false;
        boolean without = false;
        for (var incoming : incoming(function, block, index)) {
            if (headerless.contains(incoming)) {
                without = true;
            } else {
                withHeader = true;
            }
        }
        return withHeader && without;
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

    /** Bytes between an array's base and its first element: none for a headerless device view. */
    private long headerBytesOf(Value array) {
        return headerless.contains(array) ? 0 : target.arrayHeaderBytes();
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
     * vector's storage array, without a header); the kernel works on the value loaded at entry.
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
            var address = l == 0 ? param : b.pointerOffset(param, b.constInt(Type.I64, (long) l * sizeOf(vec.element())));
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
                        var address = l == 0 ? param : s.pointerOffset(param, s.constInt(Type.I64, (long) l * sizeOf(vec.element())));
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
     * {@code (array + header) + sext(index) * sizeof(element)}. The data pointer {@code array + header}
     * is a separate value named {@code <array>_data}: GVN shares it and LICM hoists it, and the emitter
     * prints accesses through it as {@code a_data[i]}.
     */
    private Value elementAddress(IrBuilder b, Value array, Value index, Type element) {
        if (array.type() instanceof Type.PointerType(var space) && space != AddressSpace.GLOBAL) {
            // A local (shared/private) array reached a Java-level access through an inlined helper: no header.
            var wide = index.type().equals(Type.I64) ? index : b.convert(ConvertOp.SEXT, index, Type.I64);
            return b.pointerOffset(array, ParallelLoopLowering.noSignedWrap(b.binary(BinaryOp.MUL, wide, b.constInt(Type.I64, sizeOf(element)))));
        }
        long header = headerBytesOf(array);
        // A headerless device view's elements start at the pointer itself, so there is no data pointer
        // to derive: indexing it through a `+ 0` offset would only add an instruction for GVN to remove.
        var data = header == 0 ? array : b.pointerOffset(array, b.constInt(Type.I64, header));
        if (data != array) {
            data.setDerivedName(array.name().isEmpty() ? "data" : array.name() + "_data");
        }
        var wide = index.type().equals(Type.I64) ? index : b.convert(ConvertOp.SEXT, index, Type.I64);
        // A sign-extended int index times an element size cannot overflow a long.
        var scaled = ParallelLoopLowering.noSignedWrap(b.binary(BinaryOp.MUL, wide, b.constInt(Type.I64, sizeOf(element))));
        return b.pointerOffset(data, scaled);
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
