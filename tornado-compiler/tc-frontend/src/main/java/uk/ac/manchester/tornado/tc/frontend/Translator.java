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
package uk.ac.manchester.tornado.tc.frontend;

import static uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import uk.ac.manchester.tornado.tc.frontend.Bindings.ArrayGet;
import uk.ac.manchester.tornado.tc.frontend.Bindings.ArraySet;
import uk.ac.manchester.tornado.tc.frontend.Bindings.ArraySize;
import uk.ac.manchester.tornado.tc.frontend.Bindings.Identity;
import uk.ac.manchester.tornado.tc.frontend.Bindings.Intrinsic;
import uk.ac.manchester.tornado.tc.frontend.SsaVariables.Local;
import uk.ac.manchester.tornado.tc.frontend.SsaVariables.StackSlot;
import uk.ac.manchester.tornado.tc.frontend.SsaVariables.VectorParam;
import uk.ac.manchester.tornado.tc.frontend.Bindings.SharedArray;
import uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode;
import uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode.Insn;
import uk.ac.manchester.tornado.tc.frontend.classfile.ClassFile;
import uk.ac.manchester.tornado.tc.frontend.classfile.TypeAnnotations;
import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.ApiTypes;
import uk.ac.manchester.tornado.tc.ir.Attribute;
import uk.ac.manchester.tornado.tc.ir.Block;
import uk.ac.manchester.tornado.tc.ir.BlockArg;
import uk.ac.manchester.tornado.tc.ir.Diagnostic;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Immediates;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.IrBuilder;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.ConvertOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.FloatPredicate;
import uk.ac.manchester.tornado.tc.ir.Opcode.IntPredicate;
import uk.ac.manchester.tornado.tc.ir.Opcode.UnaryOp;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.Value;
import uk.ac.manchester.tornado.tc.ir.analysis.Constants;

/**
 * Translates one Java method into pre-ABI TC-SSA.
 *
 * <p>The bytecode is split into basic blocks and walked in reverse postorder while an abstract operand
 * stack is simulated. Local variables (and operand-stack slots that are live across a block boundary,
 * as in {@code c ? a : b}) are SSA variables built with the on-the-fly algorithm of Braun, Buchwald,
 * Hack, Leißa, Mallon and Zwinkau, "Simple and Efficient Construction of Static Single Assignment
 * Form" (CC 2013): a block is sealed once all its predecessors have been filled; block arguments play
 * the role of phi functions; trivial block arguments are removed afterwards.</p>
 *
 * <p>Error codes: {@code TC-E1001} exception handlers, {@code E1002} unsupported bytecode,
 * {@code E1003} unsupported call or field, {@code E1004} non-constant local-array size,
 * {@code E1006} read of an undefined local, {@code E1013} a printf or launch operand not written in the
 * call, {@code E1014} local memory passed to a launch; ErrorCodes lists them all.</p>
 */
final class Translator {

    /** Stops translation with a diagnostic. */
    static final class FrontendError extends RuntimeException {
        final transient Diagnostic diagnostic;

        FrontendError(Diagnostic diagnostic) {
            super(diagnostic.code() + ": " + diagnostic.message(), null, false, false);
            this.diagnostic = diagnostic;
        }
    }

    private static final String PARALLEL = "Luk/ac/manchester/tornado/api/annotations/Parallel;";

    private final Frontend.BytecodeSource source;
    /** The callees translated so far, by TC name, shared by one kernel's translation; empty while in progress or refused. */
    private final Map<String, Optional<Translated>> known;
    private final ClassFile classFile;
    private final ClassFile.Method method;
    private final ClassFile.Code code;
    private final String sourceFile;
    private final List<Insn> insns;
    private final Map<Integer, Integer> indexOfBci = new HashMap<>();
    private final Function function;

    // Bytecode CFG.
    private final TreeMap<Integer, Block> blockAt = new TreeMap<>();
    private final Map<Block, Integer> startIndex = new IdentityHashMap<>();
    private final Map<Block, List<Block>> preds = new IdentityHashMap<>();

    // SSA construction (Braun et al.), over the bytecode CFG.
    private final SsaVariables ssa;
    private VectorObjects.Returned returned = VectorObjects.Returned.NEW;
    /** Which vector values are the same Java object. */
    private final VectorObjects vectors;
    /** The operand stack a block starts with, as the first translated predecessor left it. */
    private final Map<Block, List<Value>> entryStack = new IdentityHashMap<>();

    private final Map<String, uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef> callees = new java.util.LinkedHashMap<>();
    private IrBuilder builder;
    private Deque<Value> stack;
    /** The index of the instruction being translated. */
    private int position;
    private final LocalLiveness locals;
    /**
     * Compile-time operands, as frontend-only intrinsics that the consuming call reads and that are
     * removed before the function leaves the frontend: a string constant (a Debug.printf format), the
     * method a DeviceKernel field names, and the Object[] of a varargs call with its element stores.
     */
    private static final String STRING = "tornado.string", DEVICE_KERNEL = "tornado.device_kernel", VARARGS = "tornado.varargs", VARARGS_SET = "tornado.varargs.set";
    /** Vector parameters of a kernel (hidden SSA variable → parameter): setters on them reach the host. */
    private final Map<VectorParam, BlockArg> vectorParams = new java.util.LinkedHashMap<>();

    /** A read-only table of constants ({@link #constantTable}). */
    static final String TABLE = "tc.table";

    /**
     * An object the kernel allocates ({@code new C(..)} of an application class): its operands are its
     * fields' initial (zero) values and its {@code fields} immediate their names. {@link EscapeAnalysis}
     * reduces it to its fields or refuses it (TC-E1011).
     */
    static final String OBJECT_NEW = "tornado.object.new";
    // Objects reduced to their fields: tuples of field values until ValueObjects splits them.
    static final String VALUE_MAKE = "tornado.value.make", VALUE_GET = "tornado.value.get", VALUE_WITH = "tornado.value.with";
    /** Value classes looked up so far, by internal name (empty: an identity class). */
    private final Map<String, Optional<ValueClasses.ValueClass>> valueClasses = new HashMap<>();
    /**
     * The value class whose constructor this is, else null. A value constructor runs entirely in early
     * construction (JEP 401, JEP 539): it sets the larval object's strict fields and then calls
     * {@code super()}, and {@code this} cannot escape before that. So it is translated as a function of
     * its arguments that returns the new value object: local 0 starts as the larval object with zero
     * fields, each field store replaces it, and {@code return} returns it.
     */
    private final Type.ValueType constructing;
    /**
     * Vector values a value object holds (stored into one, or read from one). In Java the value object
     * holds a reference to the mutable vector, while the kernel copies it: changing such a vector with a
     * setter would make the two differ, so it is refused (TC-E1020).
     */
    private final Set<Value> vectorsInValues = Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * Vectors changed with a setter, and where: checked against {@link #vectorsInValues} once the
     * function is translated ({@link #checkVectorsInValuesUnchanged}), so a held vector that reaches
     * the setter through a loop or a merge is refused too.
     */
    private final Map<Value, Integer> changedVectors = new IdentityHashMap<>();
    /** The instruction being translated, for diagnostics raised away from it. */
    private int currentBci;

    /** {@code name} overrides the function name (an inherited method is called by its subclass name). */
    private Translator(Frontend.BytecodeSource source, ClassFile classFile, ClassFile.Method method, Function.Kind kind, String name, Map<String, Optional<Translated>> known) {
        this.source = source;
        this.known = known;
        this.classFile = classFile;
        this.method = method;
        this.code = method.code().orElseThrow(() -> new IllegalArgumentException(method.name() + " has no code"));
        var simpleClass = classFile.name().substring(classFile.name().lastIndexOf('/') + 1);
        this.sourceFile = (simpleClass.contains("$") ? simpleClass.substring(0, simpleClass.indexOf('$')) : simpleClass) + ".java";
        this.insns = Bytecode.decode(code.bytes());
        for (int i = 0; i < insns.size(); i++) {
            indexOfBci.put(insns.get(i).bci(), i);
        }
        var returnDescriptor = method.descriptor().substring(method.descriptor().indexOf(')') + 1);
        var functionName = name != null ? name : kind == Function.Kind.KERNEL ? simpleClass + "." + method.name() : calleeName(classFile.name(), method.name(), method.descriptor());
        this.constructing = method.name().equals("<init>") && classFile.isValueClass() ? valueClass(classFile.name(), 0).map(ValueClasses.ValueClass::type).orElse(null) : null;
        Type returnType = constructing != null ? constructing
                : kind == Function.Kind.KERNEL && boxType(returnDescriptor).isEmpty() ? Bindings.type(returnDescriptor) : typeOf(returnDescriptor);
        this.function = new Function(functionName, kind, returnType);
        this.vectors = new VectorObjects(function);
        this.locals = new LocalLiveness(insns);
        this.ssa = new SsaVariables(function, preds, (key, block) -> error("TC-E1006", "read of " + SsaVariables.describe(key) + " before it is assigned", insns.get(startIndex.getOrDefault(block, 0)).bci()));
    }

    /**
     * The function, the static methods it calls (by TC function name), for transitive translation, and the
     * vector parameters it may return.
     */
    record Translated(Function function, Map<String, uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef> callees, VectorObjects.Returned returned) {
    }

    static Translated translate(Frontend.BytecodeSource source, ClassFile classFile, ClassFile.Method method, Function.Kind kind, Map<String, Optional<Translated>> known) {
        var translator = new Translator(source, classFile, method, kind, null, known);
        return new Translated(translator.run(), translator.callees, translator.returned);
    }

    /** A device function translated under the name its callers use. */
    static Translated translateDevice(Frontend.BytecodeSource source, ClassFile classFile, ClassFile.Method method, String name, Map<String, Optional<Translated>> known) {
        var translated = known.get(name);
        if (translated == null || translated.isEmpty()) {
            var translator = new Translator(source, classFile, method, Function.Kind.DEVICE, name, known);
            translated = Optional.of(new Translated(translator.run(), translator.callees, translator.returned));
            known.put(name, translated);
        }
        return translated.get();
    }

    /**
     * Which of its vector arguments {@code callee} may return: the caller's vector itself, as Java passes
     * and returns references. Nothing for a callee that cannot be translated: its error is reported when
     * the module's callees are.
     */
    private VectorObjects.Returned returnedBy(String callee, uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef ref, Type returnType, List<Value> args) {
        if (!(returnType instanceof Type.VectorType) || args.stream().noneMatch(a -> a.type().equals(returnType))) {
            return VectorObjects.Returned.NEW;
        }
        if (!known.containsKey(callee)) {
            known.put(callee, Optional.empty()); // a recursive call ends here; it is refused later (TC-E1009)
            var target = Frontend.findMethod(source, ref.owner(), ref.name(), ref.descriptor());
            if (target.isPresent()) {
                try {
                    translateDevice(source, target.get().getKey(), target.get().getValue(), callee, known);
                } catch (FrontendError e) {
                    return VectorObjects.Returned.NEW;
                }
            }
        }
        return known.get(callee).map(Translated::returned).orElse(VectorObjects.Returned.NEW);
    }

    /**
     * The TC name of a Java method other than the kernel: the fully qualified owner, the name and the
     * parameter descriptor spelled as identifier characters ({@code pkg.Utils.max_II}), so methods of
     * same-named classes in different packages, and overloads, never share a name.
     */
    static String calleeName(String owner, String name, String descriptor) {
        var parameters = descriptor.substring(1, descriptor.indexOf(')')).replace('/', '_').replace(";", "").replace('[', 'A').replace('$', '_');
        return owner.replace('/', '.') + "." + name.replace('<', '_').replace('>', '_') + "_" + parameters;
    }

    private Function run() {
        if (!code.handlers().isEmpty()) {
            throw error("TC-E1001", "exception handlers (try/catch/finally) are not supported in kernels", 0);
        }
        var entry = function.newBlock("entry");
        buildBlocks(entry);
        // Parameters: slot numbers follow the descriptor; long and double take two slots. An instance
        // method (a device function reached by devirtualised call, or an instance-method task, whose
        // receiver the runtime passes as the first argument) takes `this` first, in slot 0.
        var params = parameterDescriptors(method.descriptor());
        int slot = 0;
        builder = new IrBuilder(entry);
        if (constructing != null) {
            // A value constructor takes no receiver: it makes the object, which starts with zero fields.
            var zeros = constructing.fields().stream().map(f -> zeroOf(f.type())).toList();
            ssa.write(localKey(0, 'A'), entry, builder.intrinsic(VALUE_MAKE, constructing, zeros));
            slot = 1;
        } else if (!method.isStatic()) {
            if (function.kind() == Function.Kind.KERNEL && classFile.isValueClass()) {
                throw error("TC-E1020", "an instance method of value class " + classFile.name().replace('/', '.') + " cannot be a task: make it static and pass the object as a parameter", 0);
            }
            var self = entry.addArg(typeOf("L" + classFile.name() + ";"), "this");
            ssa.write(localKey(0, 'A'), entry, self);
            slot = 1;
        }
        for (var descriptor : params) {
            // Enum values are ordinals inside the kernel; a kernel's own parameters come from the host.
            var type = function.kind() == Function.Kind.KERNEL ? Bindings.type(descriptor) : typeOf(descriptor);
            var name = code.localAt(slot, 0).map(ClassFile.LocalVariable::name).orElse("arg" + slot);
            var valueParam = function.kind() == Function.Kind.KERNEL && descriptor.startsWith("L") ? valueClass(descriptor.substring(1, descriptor.length() - 1), 0) : Optional.<ValueClasses.ValueClass>empty();
            if (valueParam.isPresent()) {
                // A value object from the host: its device copy is read once, field by field, and the
                // kernel computes with the value (it cannot change it, so nothing is written back).
                var object = entry.addArg(type, name);
                ssa.write(localKey(slot, 'A'), entry, valueFromObject(object, valueParam.get(), name));
                slot++;
                continue;
            }
            var box = boxType(descriptor);
            if (box.isPresent()) {
                Value value;
                if (function.kind() == Function.Kind.KERNEL) {
                    // The device function's own parameter: its validity and value arrive as two
                    // parameters (the emitted function takes one cuda::std::optional for both).
                    var valid = entry.addArg(box.get().element(), name + "_valid");
                    var present = entry.addArg(box.get().element(), name);
                    value = makeBox(box.get(), valid, present);
                    value.setDerivedName(name);
                } else {
                    value = entry.addArg(box.get(), name); // a helper's: a value like any other, never written back
                }
                ssa.write(localKey(slot, 'A'), entry, value);
                slot++;
                continue;
            }
            // A kernel's byte, boolean, char and short parameters arrive at their own width (the runtime sets
            // 1- and 2-byte kernel arguments, and OpenCL checks the size); the body sees Java's int.
            var narrow = function.kind() == Function.Kind.KERNEL ? narrowParameter(descriptor) : null;
            var arg = entry.addArg(narrow != null ? narrow : type, name);
            Value value = arg;
            if (narrow != null) {
                value = builder.convert(descriptor.equals("C") || descriptor.equals("Z") ? ConvertOp.ZEXT : ConvertOp.SEXT, arg, Type.I32);
                value.setDerivedName(name);
            }
            ssa.write(localKey(slot, descriptorKind(descriptor)), entry, value);
            if (type instanceof Type.VectorType) {
                // The object the caller passed: its value as setters change it. A kernel writes it back
                // at return; a device function may not change it (checked after translation).
                var key = new VectorParam(slot);
                ssa.write(key, entry, arg);
                vectorParams.put(key, arg);
            }
            slot += descriptor.equals("J") || descriptor.equals("D") ? 2 : 1;
        }
        ssa.seal(entry);
        var first = blockAt.get(0);
        builder.br(first, List.of());
        ssa.filled(entry);
        noteFilled(entry);

        var order = reversePostorder(first);
        var reachable = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
        reachable.addAll(order);
        reachable.add(entry);
        for (var block : order) {
            preds.get(block).removeIf(p -> !reachable.contains(p));
        }
        for (var block : order) {
            translateBlock(block);
        }
        checkVectorsInValuesUnchanged();
        removeUnreachable();
        if (function.kind() == Function.Kind.DEVICE) {
            returned = vectors.returned();
        }
        vectors.resolve().ifPresent(alias -> {
            throw error("TC-E1018", alias.message(), alias.bci());
        });
        ssa.removeTrivialArguments();
        removeWriteOnlyObjects();
        removeCompileTimeOperands();
        checkVectorParamsUnchanged();
        var problems = LocalArrays.resolveLengths(function);
        if (!problems.isEmpty()) {
            throw new FrontendError(problems.get(0));
        }
        markParallelLoops();
        return function;
    }

    // ---------------------------------------------------------------- CFG

    private void buildBlocks(Block entry) {
        var leaders = new TreeSet<Integer>();
        leaders.add(0);
        for (int i = 0; i < insns.size(); i++) {
            var insn = insns.get(i);
            for (var target : insn.targets()) {
                leaders.add(target);
            }
            if (Bytecode.endsBlock(insn.opcode()) && i + 1 < insns.size()) {
                leaders.add(insns.get(i + 1).bci());
            }
        }
        for (var bci : leaders) {
            var block = function.newBlock("bci" + bci);
            blockAt.put(bci, block);
            startIndex.put(block, indexOfBci.get(bci));
            preds.put(block, new ArrayList<>());
        }
        preds.get(blockAt.get(0)).add(entry);
        for (var block : blockAt.values()) {
            for (var successor : successorsOf(block)) {
                preds.get(successor).add(block);
            }
        }
    }

    /**
     * Whether instruction {@code index} is the {@code ifne} of an {@code assert}: javac tests the
     * class's synthetic {@code $assertionsDisabled} and jumps over the check when it is set. Assertions
     * are always disabled in kernels, so only the jump is kept and the check is never translated.
     */
    private boolean isAssertionGuard(int index) {
        if (index < 1 || insns.get(index).opcode() != IFNE || insns.get(index - 1).opcode() != GETSTATIC) {
            return false;
        }
        var ref = classFile.constants().member(insns.get(index - 1).index());
        return ref.name().equals("$assertionsDisabled") && ref.descriptor().equals("Z");
    }

    /**
     * {@code null} stored straight into a local declared as a TornadoVM vector ({@code Byte3 pixel =
     * null;} before a switch assigns it): vectors are values, so the local starts as a zero vector.
     * Java could only read it after an assignment (a read of null would throw).
     */
    private Optional<Value> nullVector(int index) {
        if (index + 2 >= insns.size()) {
            return Optional.empty();
        }
        var next = insns.get(index + 1);
        int slot = next.opcode() == ASTORE ? next.index() : next.opcode() >= ASTORE_0 && next.opcode() <= ASTORE_3 ? next.opcode() - ASTORE_0 : -1;
        if (slot < 0) {
            return Optional.empty();
        }
        var local = code.localAt(slot, insns.get(index + 2).bci());
        if (local.isEmpty() || !(Bindings.type(local.get().descriptor()) instanceof Type.VectorType(var element, var length))) {
            return Optional.empty();
        }
        var zero = element instanceof Type.FloatType ? builder.constFloat(element, 0) : builder.constInt(element, 0);
        return Optional.of(builder.intrinsic("tornado.vector.make", new Type.VectorType(element, length), java.util.Collections.nCopies(length, zero)));
    }

    /** The width a sub-int kernel parameter is passed at ({@code byte}, {@code boolean}: i8; {@code char}, {@code short}: i16), else null. */
    private static Type narrowParameter(String descriptor) {
        return switch (descriptor) {
            case "B", "Z" -> Type.I8;
            case "C", "S" -> Type.I16;
            default -> null;
        };
    }

    /** Bytecode successors of {@code block}, one entry per edge. */
    private List<Block> successorsOf(Block block) {
        var last = insns.get(lastIndex(block));
        if (isAssertionGuard(lastIndex(block))) {
            return List.of(blockAt.get(last.targets()[0]));
        }
        var successors = new ArrayList<Block>();
        for (var target : last.targets()) {
            successors.add(blockAt.get(target));
        }
        int op = last.opcode();
        if (!(op == GOTO || op == GOTO_W || op == TABLESWITCH || op == LOOKUPSWITCH || Bytecode.isReturn(op) || op == ATHROW)) {
            var next = blockAt.higherEntry(insns.get(startIndex.get(block)).bci());
            if (next != null) {
                successors.add(next.getValue()); // a conditional branch lists [taken, fall-through]
            }
        }
        return successors;
    }

    private int lastIndex(Block block) {
        var start = insns.get(startIndex.get(block)).bci();
        var next = blockAt.higherKey(start);
        return (next == null ? insns.size() : indexOfBci.get(next)) - 1;
    }

    private List<Block> reversePostorder(Block first) {
        var order = new ArrayList<Block>();
        var visited = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
        record Frame(Block block, List<Block> successors, int next) {
        }
        var stackOfFrames = new ArrayDeque<Frame>();
        visited.add(first);
        stackOfFrames.push(new Frame(first, successorsOf(first), 0));
        while (!stackOfFrames.isEmpty()) {
            var frame = stackOfFrames.pop();
            if (frame.next() < frame.successors().size()) {
                stackOfFrames.push(new Frame(frame.block(), frame.successors(), frame.next() + 1));
                var s = frame.successors().get(frame.next());
                if (visited.add(s)) {
                    stackOfFrames.push(new Frame(s, successorsOf(s), 0));
                }
            } else {
                order.add(frame.block());
            }
        }
        Collections.reverse(order);
        return order;
    }

    // ---------------------------------------------------------------- blocks

    private void translateBlock(Block block) {
        if (preds.get(block).stream().allMatch(ssa::isFilled)) {
            ssa.seal(block);
        }
        builder = new IrBuilder(block);
        stack = new ArrayDeque<>();
        var incoming = entryStack.getOrDefault(block, List.of());
        for (int i = 0; i < incoming.size(); i++) {
            var value = incoming.get(i);
            // An object whose constructor has not run yet (new C(c ? a : b)) comes from the same `new` on
            // every path (JVMS 4.10.1.2), so it is not merged: all its copies stay the one placeholder
            // that the constructor replaces.
            stack.addLast(isUninitialised(value) ? value : ssa.read(new StackSlot(i), block, value.type(), ""));
        }
        int last = lastIndex(block);
        for (int i = startIndex.get(block); i <= last; i++) {
            var insn = insns.get(i);
            builder.at(new Loc(sourceFile, code.lineAt(insn.bci()), insn.bci()));
            position = i;
            i = translate(block, insn, i);
        }
        if (block.terminator().isEmpty()) {
            // Fall-through into the next block.
            var next = blockAt.higherEntry(insns.get(startIndex.get(block)).bci()).getValue();
            leaveTo(block, List.of(next));
            builder.br(next, List.of());
        }
        ssa.filled(block);
        noteFilled(block);
    }

    /** Records the operand stack flowing into {@code successors} as SSA variables. */
    private void leaveTo(Block block, List<Block> successors) {
        int i = 0;
        for (var value : stack) {
            ssa.write(new StackSlot(i++), block, value);
        }
        var values = List.copyOf(stack);
        for (var s : successors) {
            entryStack.putIfAbsent(s, values);
        }
    }

    private void noteFilled(Block block) {
        for (var s : block.successors()) {
            if (!ssa.isSealed(s) && preds.get(s).stream().allMatch(ssa::isFilled)) {
                ssa.seal(s);
            }
        }
    }

    // ---------------------------------------------------------------- SSA variables (Braun et al.)

    private void removeUnreachable() {
        var reachable = Collections.newSetFromMap(new IdentityHashMap<Block, Boolean>());
        var work = new ArrayDeque<Block>();
        work.push(function.entry());
        reachable.add(function.entry());
        while (!work.isEmpty()) {
            for (var s : work.pop().successors()) {
                if (reachable.add(s)) {
                    work.push(s);
                }
            }
        }
        for (var block : List.copyOf(function.blocks())) {
            if (!reachable.contains(block)) {
                for (var inst : List.copyOf(block.insts())) {
                    inst.dropReferences();
                }
                function.removeBlock(block);
            }
        }
    }

    /**
     * Tags loop headers whose block argument carries a local annotated {@code @Parallel}:
     * {@code parallel(iv=k)} names the argument; {@code tc-tornado} lowers the loop.
     */
    private void markParallelLoops() {
        var parallel = TypeAnnotations.locals(code.typeAnnotations(), classFile.constants()).stream().filter(a -> a.descriptor().equals(PARALLEL)).toList();
        if (parallel.isEmpty()) {
            return;
        }
        for (var entry : blockAt.entrySet()) {
            var header = entry.getValue();
            if (!function.blocks().contains(header)) {
                continue;
            }
            int bci = entry.getKey();
            for (int k = 0; k < header.args().size(); k++) {
                if (!(ssa.keyOf(header.args().get(k)) instanceof Local(var slot, var kind))) {
                    continue;
                }
                if (parallel.stream().anyMatch(a -> a.slot() == slot && a.covers(bci))) {
                    header.addAttribute(Attribute.of("parallel", "iv", k));
                }
            }
        }
    }

    // ---------------------------------------------------------------- instructions

    /** Translates {@code insn} (index {@code i}); returns the index of the last instruction consumed. */
    private int translate(Block block, Insn insn, int i) {
        currentBci = insn.bci();
        int op = insn.opcode();
        var b = builder;
        switch (op) {
            case NOP -> {
            }
            case ACONST_NULL -> {
                if (Frontend.deviceFunctionModes().nullAware()) {
                    var vector = nullVector(i);
                    if (vector.isPresent()) {
                        push(vector.get());
                    } else {
                        var box = nullBoxType(i).orElseThrow(() -> error("TC-E3505", "the type of this null cannot be told: compile the class with -g", insn.bci()));
                        push(makeBox(box, laneConstant(box.element(), 0), laneConstant(box.element(), 0)));
                    }
                } else {
                    push(nullVector(i).orElseThrow(() -> error("TC-E1002", "null references are not supported in kernels", insn.bci())));
                }
            }
            case BIPUSH, SIPUSH -> push(b.constInt(Type.I32, insn.index()));
            case LDC, LDC_W, LDC2_W -> push(switch (classFile.constants().loadable(insn.index())) {
                case Integer v -> b.constInt(Type.I32, v);
                case Float v -> b.constFloat(Type.F32, v);
                case Long v -> b.constInt(Type.I64, v);
                case Double v -> b.constFloat(Type.F64, v);
                case String v -> b.intrinsic(STRING, Immediates.of("value", v), ApiTypes.STRING, List.of()); // a Debug.printf format
                default -> throw error("TC-E1002", "string constants are not supported in kernels", insn.bci());
            });
            case IINC -> {
                var key = localKey(insn.index(), 'I');
                var current = ssa.read(key, block, Type.I32, localName(insn.index(), insn.bci()));
                var sum = b.add(current, b.constInt(Type.I32, insn.value()));
                nameLocal(sum, insn.index(), insn.bci());
                ssa.write(key, block, sum);
            }
            case POP -> stack.removeLast();
            case POP2 -> {
                var top = stack.removeLast();
                if (category(top) == 1) {
                    stack.removeLast();
                }
            }
            case DUP -> push(stack.peekLast());
            case DUP_X1 -> {
                var v1 = pop();
                var v2 = pop();
                push(v1);
                push(v2);
                push(v1);
            }
            case DUP2 -> {
                var v1 = pop();
                if (category(v1) == 2) {
                    push(v1);
                    push(v1);
                } else {
                    var v2 = pop();
                    push(v2);
                    push(v1);
                    push(v2);
                    push(v1);
                }
            }
            // The remaining dup forms (JVMS 6.5), by the categories of the values under the top: javac
            // emits them for chained assignments such as y[0] = r = a - b on longs and doubles.
            case DUP_X2 -> {
                var v1 = pop();
                var v2 = pop();
                if (category(v2) == 2) {
                    push(v1);
                    push(v2);
                    push(v1);
                } else {
                    var v3 = pop();
                    push(v1);
                    push(v3);
                    push(v2);
                    push(v1);
                }
            }
            case DUP2_X1 -> {
                var v1 = pop();
                if (category(v1) == 2) {
                    var v2 = pop();
                    push(v1);
                    push(v2);
                    push(v1);
                } else {
                    var v2 = pop();
                    var v3 = pop();
                    push(v2);
                    push(v1);
                    push(v3);
                    push(v2);
                    push(v1);
                }
            }
            case DUP2_X2 -> {
                var v1 = pop();
                if (category(v1) == 2) {
                    var v2 = pop();
                    if (category(v2) == 2) {
                        push(v1);
                        push(v2);
                        push(v1);
                    } else {
                        var v3 = pop();
                        push(v1);
                        push(v3);
                        push(v2);
                        push(v1);
                    }
                } else {
                    var v2 = pop();
                    var v3 = pop();
                    if (category(v3) == 2) {
                        push(v2);
                        push(v1);
                        push(v3);
                        push(v2);
                        push(v1);
                    } else {
                        var v4 = pop();
                        push(v2);
                        push(v1);
                        push(v4);
                        push(v3);
                        push(v2);
                        push(v1);
                    }
                }
            }
            case SWAP -> {
                var v1 = pop();
                var v2 = pop();
                push(v1);
                push(v2);
            }
            case LCMP, FCMPL, FCMPG, DCMPL, DCMPG -> {
                if (i + 1 <= lastIndex(block) && insns.get(i + 1).opcode() >= IFEQ && insns.get(i + 1).opcode() <= IFLE) {
                    var branch = insns.get(i + 1);
                    var rhs = pop();
                    var lhs = pop();
                    var condition = op == LCMP ? b.icmp(intPredicate(branch.opcode() - IFEQ), lhs, rhs) : b.fcmp(floatPredicate(branch.opcode() - IFEQ, op == FCMPG || op == DCMPG), lhs, rhs);
                    conditionalBranch(block, condition, branch);
                    return i + 1;
                }
                var rhs = pop();
                var lhs = pop();
                push(threeWayCompare(op, lhs, rhs));
            }
            case IF_ACMPEQ, IF_ACMPNE -> {
                var rhs = pop();
                var lhs = pop();
                if (lhs.type() instanceof Type.ValueType || rhs.type() instanceof Type.ValueType) {
                    // Value objects have no identity: == tests whether they are indistinguishable (JEP 401).
                    var same = valueEquals(lhs, rhs, insn.bci());
                    conditionalBranch(block, op == IF_ACMPEQ ? same : b.icmp(IntPredicate.EQ, same, b.constInt(Type.I1, 0)), insn);
                    break;
                }
                // Enum constants are ordinals: comparing them is comparing integers.
                if (!lhs.type().equals(Type.I32) || !rhs.type().equals(Type.I32)) {
                    throw error("TC-E1002", "reference comparisons are not supported in kernels", insn.bci());
                }
                conditionalBranch(block, b.icmp(op == IF_ACMPEQ ? IntPredicate.EQ : IntPredicate.NE, lhs, rhs), insn);
            }
            case IFNULL, IFNONNULL -> {
                if (stack.isEmpty() || !isBox(stack.peek().type())) {
                    throw error("TC-E1002", "reference comparisons are not supported in kernels", insn.bci());
                }
                var isNull = isNull(pop());
                conditionalBranch(block, op == IFNULL ? isNull : b.icmp(IntPredicate.EQ, isNull, b.constInt(Type.I1, 0)), insn);
            }
            case ATHROW -> {
                var thrown = pop();
                var errorCode = exceptionCodes.get(thrown);
                if (errorCode == null) {
                    throw error("TC-E3506", "throwing is not supported in kernels", insn.bci());
                }
                failIf(b.constInt(Type.I1, 1), errorCode);
                if (function.returnType() instanceof Type.VoidType) {
                    b.ret();
                } else {
                    b.ret(zeroOf(function.returnType()));
                }
            }
            case GOTO, GOTO_W -> {
                var target = blockAt.get(insn.targets()[0]);
                leaveTo(block, List.of(target));
                b.br(target, List.of());
            }
            case TABLESWITCH, LOOKUPSWITCH -> {
                var selector = pop();
                var keys = new ArrayList<Long>();
                var cases = new ArrayList<Block>();
                for (int k = 0; k < insn.keys().length; k++) {
                    keys.add((long) insn.keys()[k]);
                    cases.add(blockAt.get(insn.targets()[k]));
                }
                var deflt = blockAt.get(insn.targets()[insn.keys().length]);
                var all = new ArrayList<>(cases);
                all.add(deflt);
                leaveTo(block, all);
                b.switchOn(selector, keys, cases, deflt);
            }
            case RETURN -> {
                vectorParamsAtReturn(block);
                if (constructing != null) {
                    b.ret(ssa.read(localKey(0, 'A'), block, constructing, "this")); // the object the constructor made
                } else {
                    b.ret();
                }
            }
            case GETFIELD, GETSTATIC -> {
                var ref = classFile.constants().member(insn.index());
                Value receiver = op == GETFIELD ? pop() : null;
                if (isWriteOnly(receiver)) {
                    throw error("TC-E1011", "allocating an object (" + receiver.type().text() + ") is not supported in kernels: only its constructor and setters may use it", insn.bci());
                }
                if (receiver != null && (receiver.type() instanceof Type.ValueType || ApiTypes.UNRESOLVED.equals(receiver.type())) && valueClass(ref.owner(), insn.bci()).isPresent()) {
                    // A field of a value object: one element of its tuple.
                    var valueType = valueClass(ref.owner(), insn.bci()).get().type();
                    int index = valueType.index(ref.name());
                    if (index < 0) {
                        throw error("TC-E1020", "value class " + valueType.className() + " has no instance field " + ref.name(), insn.bci());
                    }
                    var field = b.intrinsic(VALUE_GET, Immediates.of("field", ref.name()), valueType.fields().get(index).type(), List.of(receiver));
                    if (field.type() instanceof Type.VectorType) {
                        vectorsInValues.add(field);
                    }
                    push(field);
                    break;
                }
                if (receiver != null && receiver.type() instanceof Type.ObjectType && Bindings.field(ref.owner(), ref.name()).isEmpty()) {
                    // A field of an object argument: read from its device copy (laid out like the JVM object).
                    var memory = Bindings.elementType(ref.descriptor());
                    var loaded = b.fieldLoad(receiver, ref.name(), memory);
                    push(switch (ref.descriptor().charAt(0)) {
                        case 'C', 'Z' -> b.convert(ConvertOp.ZEXT, loaded, Type.I32);
                        case 'B', 'S' -> b.convert(ConvertOp.SEXT, loaded, Type.I32);
                        default -> loaded;
                    });
                    break;
                }
                var enumInfo = source.enumInfo(ref.owner());
                if (op == GETSTATIC && enumInfo.isPresent() && enumInfo.get().constants().contains(ref.name())) {
                    push(b.constInt(Type.I32, enumInfo.get().constants().indexOf(ref.name())));
                    break;
                }
                if (op == GETFIELD && enumInfo.isPresent() && enumInfo.get().fields().containsKey(ref.name())) {
                    push(enumField(receiver, enumInfo.get().fields().get(ref.name()), Bindings.type(ref.descriptor())));
                    break;
                }
                if (op == GETSTATIC && ref.name().equals("$assertionsDisabled") && ref.descriptor().equals("Z")) {
                    push(b.constInt(Type.I32, 1)); // assertions are disabled in kernels (see isAssertionGuard)
                    break;
                }
                if (op == GETSTATIC && ref.descriptor().equals("L" + Bindings.DEVICE_KERNEL + ";")) {
                    var child = source.deviceKernel(ref.owner(), ref.name()).orElseThrow(() -> error("TC-E1013", "the DeviceKernel " + ref.owner().replace('/', '.') + "." + ref.name()
                            + " cannot be resolved: KernelContext.launch needs a static final field, e.g. static final DeviceKernel CHILD = DeviceKernel.of(MyKernels::child)", insn.bci()));
                    push(b.intrinsic(DEVICE_KERNEL, Immediates.of("owner", child.owner(), "name", child.name(), "descriptor", child.descriptor()), ApiTypes.DEVICE_KERNEL, List.of()));
                    break;
                }
                if (op == GETSTATIC && Bindings.field(ref.owner(), ref.name()).isEmpty()) {
                    var constant = source.staticFinal(ref.owner(), ref.name());
                    if (constant.isPresent()) {
                        push(switch (ref.descriptor().charAt(0)) {
                            case 'J' -> b.constInt(Type.I64, constant.get().longValue());
                            case 'F' -> b.constFloat(Type.F32, constant.get().floatValue());
                            case 'D' -> b.constFloat(Type.F64, constant.get().doubleValue());
                            default -> b.constInt(Type.I32, constant.get().intValue());
                        });
                        break;
                    }
                }
                if (op == GETSTATIC && ref.descriptor().length() == 2 && ref.descriptor().charAt(0) == '[' && Bindings.field(ref.owner(), ref.name()).isEmpty()) {
                    var table = source.staticFinalArray(ref.owner(), ref.name());
                    if (table.isPresent()) {
                        push(constantTable(table.get()));
                        break;
                    }
                }
                var binding = Bindings.field(ref.owner(), ref.name()).orElseThrow(() -> error("TC-E1003", "field " + ref.owner().replace('/', '.') + "." + ref.name() + " is not supported in kernels yet", insn.bci()));
                if (binding instanceof Intrinsic(var name, var type, var immediates)) {
                    push(b.intrinsic(name, immediates, type, List.of()));
                }
            }
            case PUTFIELD -> {
                var ref = classFile.constants().member(insn.index());
                var value = pop();
                var receiver = pop();
                if (receiver.type() instanceof Type.ValueType || valueClass(ref.owner(), insn.bci()).isPresent()) {
                    // Only a value class's own constructor sets its fields (final, strictly initialized),
                    // always on `this`: the object in local 0 is replaced by one with the field set. The
                    // receiver on the stack is not used, as it may be a copy merged across a branch.
                    if (constructing == null || !ref.owner().replace('/', '.').equals(constructing.className())) {
                        throw error("TC-E1020", "a field of value class " + ref.owner().replace('/', '.') + " is set outside its constructor", insn.bci());
                    }
                    int index = constructing.index(ref.name());
                    if (index < 0) {
                        throw error("TC-E1020", "value class " + constructing.className() + " has no instance field " + ref.name(), insn.bci());
                    }
                    var self = localKey(0, 'A');
                    var current = ssa.read(self, block, constructing, "this");
                    var stored = canonicalField(value, ref.descriptor());
                    if (stored.type() instanceof Type.VectorType) {
                        vectorsInValues.add(stored);
                    }
                    var updated = b.intrinsic(VALUE_WITH, Immediates.of("field", ref.name()), constructing, List.of(current, stored));
                    ssa.write(self, block, updated);
                    replaceOnStack(v -> v == current, updated);
                    break;
                }
                if (!(receiver.type() instanceof Type.ObjectType)) {
                    throw error("TC-E1003", "field writes are only supported on object arguments", insn.bci());
                }
                // Stored at its memory width (sub-int fields narrow, like array stores).
                var memory = Bindings.elementType(ref.descriptor());
                var stored = memory.equals(value.type()) ? value : b.convert(ConvertOp.TRUNC, value, memory);
                b.fieldStore(receiver, ref.name(), stored);
            }
            case PUTSTATIC -> throw error("TC-E1003", "static field writes are not supported in kernels", insn.bci());
            case INVOKEVIRTUAL, INVOKESTATIC, INVOKEINTERFACE, INVOKESPECIAL -> invoke(insn);
            case ANEWARRAY -> {
                // The Object[] of a varargs call (KernelContext.launch arguments), and private HalfFloat[]
                // arrays (half values, as in a local HalfFloat[]): no other array of references exists in a kernel.
                var length = pop();
                var elementClass = classFile.constants().className(insn.index());
                if (elementClass.equals(Bindings.HALF_FLOAT)) {
                    push(localArray(AddressSpace.PRIVATE, Type.F16, length));
                } else if (elementClass.equals("java/lang/Object") && length instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var n)) {
                    push(b.intrinsic(VARARGS, Immediates.of("length", n), ApiTypes.OBJECT_ARRAY, List.of()));
                } else {
                    throw error("TC-E1002", "arrays of references are not supported in kernels", insn.bci());
                }
            }
            case NEWARRAY -> {
                var length = pop();
                var element = switch (insn.value()) {
                    case 4, 8 -> Type.I8;
                    case 5, 9 -> Type.I16;
                    case 6 -> Type.F32;
                    case 7 -> Type.F64;
                    case 10 -> Type.I32;
                    default -> Type.I64;
                };
                push(localArray(AddressSpace.PRIVATE, element, length));
            }
            case ARRAYLENGTH -> {
                var array = pop();
                if (array instanceof Inst inst && inst.opcode() instanceof Opcode.Alloca(var space, var element, var count)) {
                    push(b.constInt(Type.I32, count));
                } else if (array instanceof Inst inst && inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(TABLE)) {
                    push(b.constInt(Type.I32, inst.immediates().requireInt("count")));
                } else if (array instanceof Inst inst && LocalArrays.isPending(inst)) {
                    push(inst.operand(0));
                } else if (array.type() instanceof Type.PointerType) {
                    // Possibly a block argument SSA construction has not removed yet: resolved after it.
                    push(b.intrinsic(LocalArrays.LENGTH, Type.I32, List.of(array)));
                } else {
                    push(b.arrayLength(array));
                }
            }
            case CHECKCAST -> {
            }
            default -> {
                if (op >= ICONST_M1 && op <= ICONST_5) {
                    push(b.constInt(Type.I32, op - ICONST_M1 - 1));
                } else if (op == LCONST_0 || op == LCONST_1) {
                    push(b.constInt(Type.I64, op - LCONST_0));
                } else if (op >= FCONST_0 && op <= FCONST_2) {
                    push(b.constFloat(Type.F32, op - FCONST_0));
                } else if (op == DCONST_0 || op == DCONST_1) {
                    push(b.constFloat(Type.F64, op - DCONST_0));
                } else if (op >= ILOAD && op <= ALOAD) {
                    load(block, insn.index(), op - ILOAD, insn.bci());
                } else if (op >= ILOAD_0 && op <= ALOAD_3) {
                    load(block, (op - ILOAD_0) % 4, (op - ILOAD_0) / 4, insn.bci());
                } else if (op >= ISTORE && op <= ASTORE) {
                    store(block, insn.index(), "IJFDA".charAt(op - ISTORE), insn.bci(), insns.get(i + 1 < insns.size() ? i + 1 : i).bci());
                } else if (op >= ISTORE_0 && op <= ASTORE_3) {
                    store(block, (op - ISTORE_0) % 4, "IJFDA".charAt((op - ISTORE_0) / 4), insn.bci(), insns.get(i + 1 < insns.size() ? i + 1 : i).bci());
                } else if (op >= IALOAD && op <= SALOAD) {
                    arrayLoad(op - IALOAD, insn.bci());
                } else if (op >= IASTORE && op <= SASTORE) {
                    arrayStore(op - IASTORE, insn.bci());
                } else if (op >= IADD && op <= DREM) {
                    arithmetic(op);
                } else if (op >= INEG && op <= DNEG) {
                    var v = pop();
                    push(b.unary(v.type().isFloat() ? UnaryOp.FNEG : UnaryOp.NEG, v));
                } else if (op >= ISHL && op <= LXOR) {
                    bitwise(op);
                } else if (op >= IFEQ && op <= IFLE) {
                    var v = pop();
                    conditionalBranch(block, b.icmp(intPredicate(op - IFEQ), v, b.constInt(Type.I32, 0)), insn);
                } else if (op >= IF_ICMPEQ && op <= IF_ICMPLE) {
                    var rhs = pop();
                    var lhs = pop();
                    conditionalBranch(block, b.icmp(intPredicate(op - IF_ICMPEQ), lhs, rhs), insn);
                } else if (op >= I2L && op <= I2S) {
                    convert(op, insn.bci());
                } else if (op == NEW && classFile.constants().className(insn.index()).equals(Bindings.HALF_FLOAT)) {
                    // Placeholder until the constructor call gives the value (see Bindings.ValueInit).
                    push(new Inst(new Opcode.Intrinsic(UNINITIALISED), Type.F16));
                } else if (op == NEW && Bindings.collection(classFile.constants().className(insn.index())).isPresent()) {
                    // A vector collection made in the kernel: a private array, once its constructor runs.
                    push(new Inst(new Opcode.Intrinsic(UNINITIALISED), Bindings.type("L" + classFile.constants().className(insn.index()) + ";")));
                } else if (op == NEW && classFile.constants().className(insn.index()).equals(Bindings.ATOMIC_INTEGER)) {
                    push(new Inst(new Opcode.Intrinsic(UNINITIALISED), ApiTypes.ATOMIC_INTEGER));
                } else if (op == NEW && Bindings.type("L" + classFile.constants().className(insn.index()) + ";") instanceof Type.VectorType vec) {
                    push(new Inst(new Opcode.Intrinsic(UNINITIALISED), vec)); // a vector value, made by its constructor
                } else if (op == NEW && classFile.constants().className(insn.index()).startsWith(WRITE_ONLY_PACKAGE)) {
                    // An API matrix made in the kernel: only its constructor and setters may use it
                    // (see writeOnly), so it is never observed and is dropped with them.
                    push(b.intrinsic(WRITE_ONLY, new Type.ObjectType(classFile.constants().className(insn.index())), List.of()));
                } else if (op == NEW && classFile.constants().className(insn.index()).equals(ARITHMETIC_EXCEPTION)) {
                    if (!Frontend.deviceFunctionModes().errors()) {
                        throw error("TC-E3506", "an ArithmeticException (overflow, division by zero) is not supported in kernels; a device function can report it with --errors", insn.bci());
                    }
                    // Only thrown: athrow turns it into the device function's error code (see exceptionCodes).
                    var exception = new Inst(new Opcode.Intrinsic(UNINITIALISED), new Type.ObjectType(ARITHMETIC_EXCEPTION));
                    exceptionCodes.put(exception, ERRC_OVERFLOW);
                    push(exception);
                } else if (op == NEW && valueClass(classFile.constants().className(insn.index()), insn.bci()).isPresent()) {
                    // A value object, made by its constructor (see invoke): it has no identity, so it is
                    // only its fields, whatever the kernel does with it.
                    push(new Inst(new Opcode.Intrinsic(UNINITIALISED), valueClass(classFile.constants().className(insn.index()), insn.bci()).get().type()));
                } else if (op == NEW) {
                    push(allocation(classFile.constants().className(insn.index()), insn.bci()));
                } else if (op >= IRETURN && op <= DRETURN || op == ARETURN && !stack.isEmpty()) {
                    // A device method may return any value it has (arrays, objects, f16, vectors, enum
                    // ordinals): it is inlined. Kernels return void; the verifier checks the type.
                    var result = pop();
                    if (result.type() instanceof Type.ValueType && !result.type().equals(function.returnType())) {
                        throw error("TC-E1020", "a value object (" + ((Type.ValueType) result.type()).className() + ") is returned as " + function.returnType().text()
                                + ": value objects cannot be used as Object or an interface in kernels", insn.bci());
                    }
                    vectorParamsAtReturn(block);
                    b.ret(result);
                } else {
                    throw error("TC-E1002", "bytecode '" + Bytecode.name(op) + "' is not supported in kernels", insn.bci());
                }
            }
        }
        return i;
    }

    private void vectorParamsAtReturn(Block block) {
        vectorParams.forEach((key, param) -> {
            var current = ssa.read(key, block, param.type(), param.name());
            if (current != param) {
                // Kernel: write the new value back. Device function: a marker checked once the
                // trivial block arguments are gone (the value may still collapse to the parameter).
                builder.intrinsic(function.kind() == Function.Kind.KERNEL ? "tornado.vector.store_param" : PARAM_UNCHANGED, Type.VOID, List.of(param, current));
            }
        });
    }

    private void conditionalBranch(Block block, Value condition, Insn insn) {
        var successors = successorsOf(block);
        leaveTo(block, successors);
        if (successors.size() == 1) {
            builder.br(successors.get(0), List.of()); // an assertion guard: assertions are disabled
            return;
        }
        builder.condBr(condition, successors.get(0), List.of(), successors.get(1), List.of());
    }

    private void load(Block block, int slot, int kindIndex, int bci) {
        char kind = "IJFDA".charAt(kindIndex);
        var name = localName(slot, bci);
        push(ssa.read(localKey(slot, kind), block, kind == 'A' ? ApiTypes.UNRESOLVED : primitive(kind), name));
    }

    /** Slots are keyed by the bytecode's kind, as the JVM types them, whatever value TC made (a boxed Integer is an i32). */
    private void store(Block block, int slot, char kind, int bci, int nextBci) {
        var value = pop();
        nameLocal(value, slot, nextBci);
        ssa.write(localKey(slot, kind), block, value);
    }

    private void nameLocal(Value value, int slot, int bci) {
        if (value.name().isEmpty()) {
            code.localAt(slot, bci).ifPresent(v -> value.setName(v.name()));
        }
    }

    private String localName(int slot, int bci) {
        return code.localAt(slot, bci).map(ClassFile.LocalVariable::name).orElse("");
    }

    private void arrayLoad(int kind, int bci) {
        var index = pop();
        var array = pop();
        if (array.type() instanceof Type.VectorType(var element, var length)) {
            // A tensor-core fragment: lanes live in registers, so only a constant index can be read.
            // Only accumulators (C/D) have a per-lane element layout; A/B operand fragments are packed registers.
            if (array instanceof Inst producer && producer.opcode() instanceof Opcode.Intrinsic(var name) && (name.contains(".load_a") || name.contains(".load_b"))) {
                throw error("TC-E1010", "elements of an MMA operand fragment (A or B) cannot be read; only accumulator fragments can", bci);
            }
            if (!(index instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var lane)) || lane < 0 || lane >= length) {
                throw error("TC-E1010", "fragment elements can only be read at a constant index within the fragment", bci);
            }
            push(builder.intrinsic("tornado.vector.lane", Immediates.of("lane", lane), element, List.of(array)));
            return;
        }
        // kind: 0 i, 1 l, 2 f, 3 d, 4 a, 5 b(byte/boolean), 6 c, 7 s
        var element = switch (kind) {
            case 0 -> Type.I32;
            case 1 -> Type.I64;
            case 2 -> Type.F32;
            case 3 -> Type.F64;
            case 5 -> Type.I8;
            case 6, 7 -> Type.I16;
            default -> halfElements(array).orElseThrow(() -> error("TC-E1002", "arrays of references are not supported in kernels", bci));
        };
        Value loaded = array.type() instanceof Type.PointerType ? pointerLoad(array, index, element) : builder.arrayLoad(array, index);
        push(switch (kind) {
            case 5, 7 -> builder.convert(ConvertOp.SEXT, loaded, Type.I32);
            case 6 -> builder.convert(ConvertOp.ZEXT, loaded, Type.I32);
            default -> loaded;
        });
    }

    private void arrayStore(int kind, int bci) {
        var value = pop();
        var index = pop();
        var array = pop();
        if (ApiTypes.OBJECT_ARRAY.equals(array.type())) {
            var varargs = compileTime(array, VARARGS, "the arguments of a varargs call must be passed directly", bci);
            builder.intrinsic(VARARGS_SET, Immediates.of("index", constantLane(index, bci)), Type.VOID, List.of(varargs, value));
            return;
        }
        var element = switch (kind) {
            case 5 -> Type.I8;
            case 6, 7 -> Type.I16;
            case 4 -> halfElements(array).orElseThrow(() -> error("TC-E1002", "arrays of references are not supported in kernels", bci));
            default -> value.type();
        };
        var stored = element.equals(value.type()) ? value : builder.convert(ConvertOp.TRUNC, value, element);
        if (array.type() instanceof Type.PointerType) {
            builder.store(elementPointer(array, index, element), stored);
        } else {
            builder.arrayStore(array, index, stored);
        }
    }

    /** Placeholder for an object between its {@code new} and its constructor call. */
    private static final String UNINITIALISED = "tc.uninitialised";

    private static boolean isUninitialised(Value value) {
        return value instanceof Inst i && i.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(UNINITIALISED);
    }

    /**
     * Value semantics for vector objects: after {@code v.setX(s)} (or a constructor), every local
     * slot and stack entry that held the old value holds the new one.
     */
    private void rebind(Value old, Value replacement) {
        if (old.type() instanceof Type.VectorType && !vectorsInValues.isEmpty()) {
            changedVectors.putIfAbsent(old, currentBci);
        }
        if (!isUninitialised(old)) {
            vectors.changed(old, replacement);
        }
        var rebuilt = new ArrayDeque<Value>();
        for (var v : stack) {
            rebuilt.addLast(afterSetter(v, old, replacement));
        }
        stack = rebuilt;
        if (isUninitialised(old)) {
            return; // a fresh object is only on the stack
        }
        for (var key : vectorParams.keySet()) {
            rebindVariable(key, old, replacement);
        }
        // Only locals read later: the others may be unassigned here, or hold something else.
        var live = locals.referencesLiveAfter(position);
        for (int slot = live.nextSetBit(0); slot >= 0; slot = live.nextSetBit(slot + 1)) {
            rebindVariable(localKey(slot, 'A'), old, replacement);
        }
    }

    /**
     * A vector a value object holds is a reference to a mutable {@code Float4} (an identity object) in
     * Java, but a copy in the kernel: changing it with a setter would change the value object's vector
     * in Java and not in the kernel, so it is refused (TC-E1020). The held vectors are followed through
     * block arguments (loops, {@code ?:}, merges), selects and calls that return them to every setter
     * they can reach.
     */
    private void checkVectorsInValuesUnchanged() {
        if (changedVectors.isEmpty()) {
            return;
        }
        var held = Collections.newSetFromMap(new IdentityHashMap<Value, Boolean>());
        held.addAll(vectorsInValues);
        for (boolean grew = true; grew;) {
            grew = false;
            for (var block : function.blocks()) {
                var args = block.args();
                for (int k = 0; k < args.size(); k++) {
                    var arg = args.get(k);
                    if (arg.type() instanceof Type.VectorType && !held.contains(arg) && ssa.incomingValues(block, k).stream().anyMatch(held::contains)) {
                        grew |= held.add(arg);
                    }
                }
                for (var inst : block.insts()) {
                    if (!(inst.type() instanceof Type.VectorType) || held.contains(inst)) {
                        continue;
                    }
                    boolean chosen = inst.opcode() instanceof Opcode.Select && (held.contains(inst.operand(1)) || held.contains(inst.operand(2)));
                    if (chosen || vectors.sameObjectAs(inst).stream().anyMatch(held::contains)) {
                        grew |= held.add(inst);
                    }
                }
            }
        }
        for (var changed : changedVectors.entrySet()) {
            if (held.contains(changed.getKey())) {
                throw error("TC-E1020", "a vector held by a value object is changed: in Java the value object holds a reference to the vector (an identity object)"
                        + " and would see the change, the kernel holds a copy and would not; build a new vector (and value object) instead", changed.getValue());
            }
        }
    }

    private void rebindVariable(SsaVariables.Var key, Value old, Value replacement) {
        var current = builder.block();
        var held = ssa.read(key, current, ApiTypes.UNRESOLVED, ""); // it may be an array or an object
        var value = afterSetter(held, old, replacement);
        if (value != held) {
            ssa.write(key, current, value);
        }
    }

    /**
     * What a variable holding {@code held} holds after a setter made {@code replacement} of {@code old}:
     * the new value if it is the same object, a marker resolved after translation if that is not known yet
     * (another reference to the object may have come through a merge), else {@code held} itself.
     */
    private Value afterSetter(Value held, Value old, Value replacement) {
        if (held == old || throughTrivialMerges(held) == throughTrivialMerges(old)) {
            return replacement;
        }
        return isUninitialised(old) || isUninitialised(held) || !vectors.mayNeedMarker(held, old) ? held : vectors.marker(builder, held, old, replacement);
    }

    private Value narrow(Value v, Type element) {
        if (v.type().equals(element)) {
            return v;
        }
        return element.equals(Type.I8) || element.equals(Type.I16) ? builder.convert(ConvertOp.TRUNC, v, element) : v;
    }

    private Value zero(Type element) {
        return element.isFloat() ? builder.constFloat(element, 0.0) : builder.constInt(element, 0);
    }

    private int constantLane(Value index, int bci) {
        var lane = Constants.integer(throughTrivialMerges(index));
        if (lane.isPresent()) {
            return (int) lane.getAsLong();
        }
        throw error("TC-E1010", "vector lanes can only be accessed at a constant index", bci);
    }

    /**
     * {@code v}, looking through block arguments whose incoming values are all one value: operand-stack
     * slots carried across a branch such as {@code c ? x : y} (trivial arguments are only removed after
     * translation).
     */
    private Value throughTrivialMerges(Value v) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Value, Boolean>());
        while (v instanceof BlockArg arg && seen.add(arg)) {
            if (!ssa.isSealed(arg.block())) {
                return v; // a loop header still being built: its incoming values are not all known yet
            }
            Value same = null;
            for (var incoming : ssa.incomingValues(arg.block(), arg.block().args().indexOf(arg))) {
                if (incoming != arg && incoming != same) {
                    if (same != null) {
                        return v;
                    }
                    same = incoming;
                }
            }
            if (same == null) {
                return v;
            }
            v = same;
        }
        return v;
    }

    /**
     * The instruction defining compile-time operand {@code v}, a {@code intrinsic} reached directly or
     * through trivial merges; anything else is TC-E1003 with {@code what}.
     */
    private Inst compileTime(Value value, String intrinsic, String what, int bci) {
        var v = throughTrivialMerges(value);
        if (v instanceof Inst i && i.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(intrinsic)) {
            return i;
        }
        throw error("TC-E1013", what, bci);
    }

    /** The elements stored into a varargs array, by index; every element must be set. */
    private List<Value> varargValues(Inst array, String call, int bci) {
        var values = new Value[array.immediates().requireInt("length")];
        for (var block : function.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(VARARGS_SET) && inst.operand(0) == array) {
                    values[inst.immediates().requireInt("index")] = inst.operand(1);
                }
            }
        }
        for (var v : values) {
            if (v == null) {
                throw error("TC-E1013", "an argument of " + call + " is not set", bci);
            }
        }
        return List.of(values);
    }

    /**
     * Removes the compile-time operands once their calls have read them; one still used is a string,
     * DeviceKernel or Object[] that reached something other than Debug.printf or KernelContext.launch.
     */
    private void removeCompileTimeOperands() {
        var all = function.blocks().stream().flatMap(b -> b.insts().stream()).toList();
        for (var inst : all) {
            if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(VARARGS_SET)) {
                inst.erase();
            }
        }
        for (var inst : all) {
            if (inst.opcode() instanceof Opcode.Intrinsic(var name) && (name.equals(STRING) || name.equals(DEVICE_KERNEL) || name.equals(VARARGS)) && inst.block().isPresent()) {
                if (inst.hasUses()) {
                    throw new FrontendError(new Diagnostic("TC-E1013", "a " + inst.type().text().replace("obj<", "").replace(">", "")
                            + " can only be passed to Debug.printf or KernelContext.launch", "", inst.loc()));
                }
                inst.erase();
            }
        }
    }

    /**
     * {@code KernelContext.launch(child, [mode,] global..., local..., args...)}: a launch of the static
     * method the DeviceKernel names, as {@code tornado.device_launch<callee, mode>} with the
     * three global sizes, the three local sizes and the child's arguments (without its KernelContext).
     */
    private void deviceLaunch(uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef ref, List<Value> args, int bci) {
        var kernel = compileTime(args.get(1), DEVICE_KERNEL, "the DeviceKernel passed to KernelContext.launch must be read from a static final field", bci);
        var child = new Frontend.MethodRef(kernel.immediates().requireString("owner"), kernel.immediates().requireString("name"), kernel.immediates().requireString("descriptor"));
        int next = 2;
        var mode = "default";
        if (ref.descriptor().contains(Bindings.DEVICE_LAUNCH_MODE)) {
            if (!(args.get(next++) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var m))) {
                throw error("TC-E1013", "the DeviceLaunchMode of KernelContext.launch must be a constant", bci);
            }
            // By the constant's name, not its position: DEFAULT, TAIL, FIRE_AND_FORGET.
            var constants = source.enumInfo(Bindings.DEVICE_LAUNCH_MODE).orElseThrow(() -> error("TC-E1007", "DeviceLaunchMode is not on the class path of the task", bci)).constants();
            if (m < 0 || m >= constants.size()) {
                throw error("TC-E1013", "the DeviceLaunchMode of KernelContext.launch must be one of its constants", bci);
            }
            mode = constants.get((int) m).toLowerCase(java.util.Locale.ROOT);
        }
        var one = builder.constInt(Type.I32, 1);
        var operands = new ArrayList<Value>();
        if (ref.name().equals("launch3D")) {
            for (int k = 0; k < 6; k++) {
                operands.add(args.get(next++));
            }
        } else {
            operands.addAll(List.of(args.get(next), one, one, args.get(next + 1), one, one));
            next += 2;
        }
        var values = varargValues(compileTime(args.get(next), VARARGS, "the arguments of KernelContext.launch must be passed directly (as varargs)", bci), "KernelContext.launch", bci);
        for (var v : values) {
            if (v.type() instanceof Type.PointerType) {
                throw error("TC-E1014", "a local-memory array cannot be passed to KernelContext.launch: it belongs to the launching block", bci);
            }
            operands.add(v);
        }
        builder.intrinsic("tornado.device_launch", Immediates.of("mode", mode, "callee", child.owner().replace('/', '.') + "." + child.name(), "descriptor", child.descriptor()), Type.VOID, operands);
    }

    private static final String PARAM_UNCHANGED = "tc.vector_param_unchanged";

    /**
     * Java passes a vector object by reference: a helper's {@code v.setX(..)} changes the caller's
     * vector. TC's vectors are values, so a device function that changes a vector parameter is
     * refused (TC-E1012) rather than compiled with the change lost, unless it always returns that
     * parameter: the caller then takes the returned value as its vector's.
     */
    private void checkVectorParamsUnchanged() {
        for (var block : function.blocks()) {
            for (var inst : List.copyOf(block.insts())) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(PARAM_UNCHANGED)) {
                    if (inst.operand(1) != inst.operand(0) && !returned.always().contains(function.entry().args().indexOf(inst.operand(0)))) {
                        throw error("TC-E1012", "this method changes its vector argument " + inst.operand(0).name()
                                + " (Java passes vectors by reference); return the changed vector instead", inst.loc().bci());
                    }
                    inst.erase();
                }
            }
        }
    }

    // ---------------------------------------------------------------- objects the kernel allocates

    /**
     * {@code new C}: an allocation with C's instance fields (its superclasses' first) at zero, for
     * {@link EscapeAnalysis}. JDK and TornadoVM API classes, and classes with fields that are not
     * primitives, {@code HalfFloat}s or vectors, are refused (TC-E1011).
     */
    private Value allocation(String className, int bci) {
        var refuse = (java.util.function.Function<String, FrontendError>) why -> error("TC-E1011", "allocating an object (" + className.replace('/', '.') + ") is not supported in kernels: " + why, bci);
        if (className.startsWith("java/") || className.startsWith("jdk/") || className.startsWith("sun/") || className.startsWith("uk/ac/manchester/tornado/api/")) {
            throw refuse.apply("only application classes can be allocated in a kernel");
        }
        var chain = new ArrayList<ClassFile>();
        for (var name = className; !name.equals("java/lang/Object") && !name.equals("java/lang/Record");) {
            var cf = source.classFile(name);
            if (cf.isEmpty()) {
                throw refuse.apply("class " + name.replace('/', '.') + " cannot be read");
            }
            if (name.startsWith("java/") || name.startsWith("jdk/")) {
                throw refuse.apply("it extends " + name.replace('/', '.'));
            }
            chain.add(0, cf.get());
            name = cf.get().superName().orElse("java/lang/Object");
        }
        overriddenMethod(chain).ifPresent(why -> {
            throw refuse.apply(why + ": calls on an object in a kernel are resolved against the reference's static type"
                    + " (and `this` inside an inherited method), so the override would not be called; allocate a class that overrides nothing it inherits");
        });
        var names = new ArrayList<String>();
        var zeros = new ArrayList<Value>();
        for (var cf : chain) {
            for (var field : cf.instanceFields()) {
                var type = Bindings.elementType(field.descriptor());
                boolean scalar = field.descriptor().length() == 1 || field.descriptor().equals("L" + Bindings.HALF_FLOAT + ";") || type instanceof Type.VectorType;
                if (!scalar || !(type instanceof Type.IntType || type instanceof Type.FloatType || type instanceof Type.VectorType)) {
                    throw refuse.apply("field " + field.name() + " holds a reference (" + field.descriptor() + "); only objects with primitive, HalfFloat and vector fields can live in a kernel");
                }
                if (names.contains(field.name())) {
                    throw refuse.apply("two fields are called " + field.name());
                }
                names.add(field.name());
                zeros.add(zeroOf(type));
            }
        }
        return builder.intrinsic(OBJECT_NEW, Immediates.of("fields", String.join(",", names)), Bindings.type("L" + className + ";"), zeros);
    }

    /**
     * A method of {@code chain} (superclass first) that overrides an instance method declared higher up
     * the chain, or a default method of an interface the chain implements, described; else empty.
     */
    private Optional<String> overriddenMethod(List<ClassFile> chain) {
        var declared = new HashMap<String, String>(); // name + descriptor -> the class or interface declaring it first
        var interfaces = new ArrayList<ClassFile>();
        var seen = new java.util.HashSet<String>();
        for (var cf : chain) {
            for (var m : cf.methods()) {
                if (m.isStatic() || m.isPrivate() || m.name().startsWith("<")) {
                    continue;
                }
                var key = m.name() + m.descriptor();
                var above = declared.putIfAbsent(key, cf.name());
                if (above != null) {
                    return Optional.of("class " + cf.name().replace('/', '.') + " overrides " + m.name() + " of " + above.replace('/', '.'));
                }
            }
            var pending = new ArrayDeque<>(cf.interfaces());
            while (!pending.isEmpty()) {
                var name = pending.poll();
                if (seen.add(name) && !name.startsWith("java/") && !name.startsWith("jdk/")) {
                    source.classFile(name).ifPresent(i -> {
                        interfaces.add(i);
                        pending.addAll(i.interfaces());
                    });
                }
            }
        }
        var defaults = new HashMap<String, String>();
        for (var i : interfaces) {
            for (var m : i.methods()) {
                if (m.isStatic() || m.isPrivate() || m.isAbstract() || m.name().startsWith("<")) {
                    continue;
                }
                var key = m.name() + m.descriptor();
                var other = declared.containsKey(key) ? declared.get(key) : defaults.putIfAbsent(key, i.name());
                if (other != null) {
                    return Optional.of(other.replace('/', '.') + " overrides the default method " + m.name() + " of " + i.name().replace('/', '.'));
                }
            }
        }
        return Optional.empty();
    }

    /** The descriptor's type, with enum classes as their ordinal ({@code i32}). */
    private Type typeOf(String descriptor) {
        var box = boxType(descriptor);
        if (box.isPresent()) {
            return box.get();
        }
        if (descriptor.startsWith("L") && source.enumInfo(descriptor.substring(1, descriptor.length() - 1)).isPresent()) {
            return Type.I32;
        }
        var type = Bindings.type(descriptor);
        if (type instanceof Type.ObjectType && descriptor.startsWith("L")) {
            var value = valueClass(descriptor.substring(1, descriptor.length() - 1), currentBci);
            if (value.isPresent()) {
                return value.get().type();
            }
        }
        return type;
    }

    // ---------------------------------------------------------------- value objects (JEP 401)

    /** The value class {@code internalName} (empty for an identity class); TC-E1020 for one TC cannot compile. */
    private Optional<ValueClasses.ValueClass> valueClass(String internalName, int bci) {
        var known = valueClasses.get(internalName);
        if (known != null) {
            return known;
        }
        try {
            var found = ValueClasses.of(source, internalName);
            valueClasses.put(internalName, found);
            return found;
        } catch (ValueClasses.Unsupported e) {
            throw error("TC-E1020", e.getMessage(), bci);
        }
    }

    /** Replaces every operand-stack entry that {@code matches} with {@code replacement}. */
    private void replaceOnStack(java.util.function.Predicate<Value> matches, Value replacement) {
        var rebuilt = new ArrayDeque<Value>();
        for (var v : stack) {
            rebuilt.addLast(matches.test(v) ? replacement : v);
        }
        stack = rebuilt;
    }

    /**
     * {@code new C(args)} or, in a constructor of C, {@code this(args)} or {@code super()}. A value
     * constructor is a function of the arguments that returns the object; the call's result replaces
     * every copy of the receiver: the copies {@code dup} left on the stack (also when they were merged
     * across a branch, as for {@code new C(c ? a : b)}), or local 0 for {@code this(args)}.
     */
    private void valueConstructorCall(uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef ref, List<Value> args, int bci) {
        var receiver = args.get(0);
        var made = valueClass(ref.owner(), bci);
        if (made.isEmpty()) {
            // super() at the end of a value constructor: Object and Record have no state.
            if (ref.owner().equals("java/lang/Object") || ref.owner().equals("java/lang/Record")) {
                return;
            }
            throw error("TC-E1020", "value class " + ((Type.ValueType) receiver.type()).className() + " calls the constructor of " + ref.owner().replace('/', '.'), bci);
        }
        var constructorArgs = new ArrayList<>(args.subList(1, args.size()));
        constructorArgs.stream().filter(a -> a.type() instanceof Type.VectorType).forEach(vectorsInValues::add);
        checkValueArguments(ref, args, false, bci);
        var callee = calleeName(ref.owner(), ref.name(), ref.descriptor());
        callees.put(callee, ref);
        var value = builder.call(callee, made.get().type(), constructorArgs);
        var origin = throughTrivialMerges(receiver);
        if (isUninitialised(origin)) {
            replaceOnStack(v -> v == receiver || throughTrivialMerges(v) == origin, value);
        } else if (constructing != null && made.get().type().equals(constructing)) {
            // this(args): the other constructor makes the object this one returns.
            ssa.write(localKey(0, 'A'), builder.block(), value);
            replaceOnStack(v -> v == receiver, value);
        } else {
            throw error("TC-E1020", "a value object of " + made.get().type().className() + " is constructed twice", bci);
        }
    }

    /**
     * A value object passed where the callee does not take that value class (as {@code Object}, an
     * interface or a type variable) cannot be split into fields: TC-E1020.
     */
    private void checkValueArguments(uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef ref, List<Value> args, boolean isStatic, int bci) {
        var params = new ArrayList<Type>();
        if (!isStatic) {
            params.add(ref.name().equals("<init>") ? null : typeOf("L" + ref.owner() + ";"));
        }
        parameterDescriptors(ref.descriptor()).forEach(d -> params.add(typeOf(d)));
        for (int k = 0; k < args.size() && k < params.size(); k++) {
            if (args.get(k).type() instanceof Type.ValueType value && params.get(k) != null && !value.equals(params.get(k))) {
                throw error("TC-E1020", "a value object (" + value.className() + ") is passed to " + ref.owner().replace('/', '.') + "." + ref.name()
                        + " as " + params.get(k).text() + ": value objects cannot be used as Object or an interface in kernels", bci);
            }
        }
    }

    /** A field value as the field holds it: sub-int fields keep Java's narrowing (and boolean its low bit). */
    private Value canonicalField(Value value, String descriptor) {
        return switch (descriptor.charAt(0)) {
            case 'Z' -> builder.binary(BinaryOp.AND, value, builder.constInt(Type.I32, 1));
            case 'B' -> builder.convert(ConvertOp.SEXT, builder.convert(ConvertOp.TRUNC, value, Type.I8), Type.I32);
            case 'S' -> builder.convert(ConvertOp.SEXT, builder.convert(ConvertOp.TRUNC, value, Type.I16), Type.I32);
            case 'C' -> builder.convert(ConvertOp.ZEXT, builder.convert(ConvertOp.TRUNC, value, Type.I16), Type.I32);
            default -> value;
        };
    }

    /** A value-class kernel parameter: the value object read field by field from the host object's device copy. */
    private Value valueFromObject(Value object, ValueClasses.ValueClass valueClass, String name) {
        var fields = new ArrayList<Value>();
        for (var field : valueClass.fields()) {
            var descriptor = field.descriptor();
            var nested = descriptor.startsWith("L") ? valueClass(descriptor.substring(1, descriptor.length() - 1), 0) : Optional.<ValueClasses.ValueClass>empty();
            if (nested.isPresent()) {
                // A value object in a field: the host copy holds it as a nested object, read in turn.
                fields.add(valueFromObject(builder.fieldLoad(object, field.name(), Bindings.type(descriptor)), nested.get(), name + "_" + field.name()));
                continue;
            }
            var loaded = builder.fieldLoad(object, field.name(), Bindings.elementType(descriptor));
            fields.add(switch (descriptor.charAt(0)) {
                case 'C', 'Z' -> builder.convert(ConvertOp.ZEXT, loaded, Type.I32);
                case 'B', 'S' -> builder.convert(ConvertOp.SEXT, loaded, Type.I32);
                default -> loaded;
            });
        }
        var value = builder.intrinsic(VALUE_MAKE, valueClass.type(), fields);
        value.setDerivedName(name);
        return value;
    }

    /**
     * {@code lhs == rhs} for value objects, as JEP 401 defines it: they are indistinguishable when they
     * are instances of the same value class, their primitive-typed fields store the same bit patterns
     * (so NaN equals the same NaN, and 0.0 is not -0.0), and their value-object fields are
     * indistinguishable in turn. Objects of different classes are never equal. A field of an identity class ({@code Float4} and the other
     * vectors, {@code HalfFloat}) is compared by identity in Java, which the kernel's copy of it does
     * not have: {@code ==} on such a value class is refused (TC-E1020).
     */
    private Value valueEquals(Value lhs, Value rhs, int bci) {
        if (!(lhs.type() instanceof Type.ValueType left) || !(rhs.type() instanceof Type.ValueType right)) {
            throw error("TC-E1020", "a value object is compared with == to something that is not one", bci);
        }
        if (!left.equals(right)) {
            return builder.constInt(Type.I1, 0);
        }
        Value all = null;
        for (var field : left.fields()) {
            var immediates = Immediates.of("field", field.name());
            var a = builder.intrinsic(VALUE_GET, immediates, field.type(), List.of(lhs));
            var c = builder.intrinsic(VALUE_GET, immediates, field.type(), List.of(rhs));
            if (field.type() instanceof Type.ValueType) {
                all = and(all, valueEquals(a, c, bci)); // a value object's fields compare as == would
            } else if (field.type() instanceof Type.VectorType || field.type() instanceof Type.FloatType f && f.bits() == 16) {
                throw error("TC-E1020", "== on value class " + left.className() + ": its field " + field.name() + " holds a "
                        + (field.type() instanceof Type.VectorType ? "TornadoVM vector" : "HalfFloat")
                        + ", an identity object that Java's == compares by identity, which a kernel cannot do; compare the fields you mean instead", bci);
            } else {
                all = and(all, sameBits(a, c));
            }
        }
        return all != null ? all : builder.constInt(Type.I1, 1); // no fields: all objects of the class are ==
    }

    private Value and(Value all, Value next) {
        return all == null ? next : builder.binary(BinaryOp.AND, all, next);
    }

    private Value sameBits(Value x, Value y) {
        if (x.type() instanceof Type.FloatType f) {
            var bits = f.bits() == 64 ? Type.I64 : f.bits() == 32 ? Type.I32 : Type.I16;
            x = builder.convert(ConvertOp.BITCAST, x, bits);
            y = builder.convert(ConvertOp.BITCAST, y, bits);
        }
        return builder.icmp(IntPredicate.EQ, x, y);
    }

    // ---------------------------------------------------------------- null-aware device functions

    /** The boxed classes a null-aware device function takes, returns and computes with, by their lane type. */
    private static final Map<String, Type> BOXES = Map.of("java/lang/Integer", Type.I32, "java/lang/Long", Type.I64, "java/lang/Short", Type.I16, "java/lang/Byte", Type.I8,
            "java/lang/Character", Type.I16, "java/lang/Boolean", Type.I8, "java/lang/Float", Type.F32, "java/lang/Double", Type.F64);
    /** Error codes of a device function's result, as cudf::errc (cudf/errc.hpp) numbers them; 3 is past its last. */
    static final int ERRC_OVERFLOW = 1, ERRC_DIVISION_BY_ZERO = 2, ERRC_NULL_POINTER = 3;
    private static final String FAIL = "tc.udf.fail";
    private static final String ARITHMETIC_EXCEPTION = "java/lang/ArithmeticException";
    /** The error code of each {@code new ArithmeticException(message)} on the stack, by the message. */
    private final Map<Value, Integer> exceptionCodes = new IdentityHashMap<>();

    /**
     * A boxed class's value in a null-aware device function (see {@link Frontend.DeviceFunctionModes}):
     * two lanes of its primitive type, lane 0 the validity (1, or 0 for null) and lane 1 the value.
     */
    private static Optional<Type.VectorType> boxType(String descriptor) {
        if (!Frontend.deviceFunctionModes().nullAware() || !descriptor.startsWith("L") || !descriptor.endsWith(";")) {
            return Optional.empty();
        }
        return Optional.ofNullable(BOXES.get(descriptor.substring(1, descriptor.length() - 1))).map(lane -> new Type.VectorType(lane, 2));
    }

    private static boolean isBox(Type type) {
        return Frontend.deviceFunctionModes().nullAware() && type instanceof Type.VectorType(var lane, var length) && length == 2 && BOXES.containsValue(lane);
    }

    private Value lane(Value box, int lane) {
        var element = ((Type.VectorType) box.type()).element();
        return builder.intrinsic("tornado.vector.lane", Immediates.of("lane", lane), element, List.of(box));
    }

    private Value laneConstant(Type lane, long v) {
        return lane.isFloat() ? builder.constFloat(lane, v) : builder.constInt(lane, v);
    }

    /** {@code null}, or a present value, of a box type. */
    private Value makeBox(Type.VectorType box, Value valid, Value value) {
        return builder.intrinsic("tornado.vector.make", box, List.of(valid, value));
    }

    /** Whether a box is null: its validity lane is zero. */
    private Value isNull(Value box) {
        var element = ((Type.VectorType) box.type()).element();
        var valid = lane(box, 0);
        return element.isFloat() ? builder.fcmp(FloatPredicate.OEQ, valid, laneConstant(element, 0)) : builder.icmp(IntPredicate.EQ, valid, laneConstant(element, 0));
    }

    /** Fails the row with {@code code} when {@code condition} holds (see {@link Frontend.DeviceFunctionModes}). */
    private void failIf(Value condition, int code) {
        builder.intrinsic(FAIL, Immediates.of("code", code), Type.VOID, List.of(condition));
    }

    /**
     * The type of the {@code null} at instruction {@code index}: bytecode does not say, so it is read
     * from where it goes -- returned, stored to a local the class file describes (javac -g), or
     * returned after a jump -- else from the method's descriptor when that has a single box type.
     */
    private Optional<Type.VectorType> nullBoxType(int index) {
        var returnDescriptor = method.descriptor().substring(method.descriptor().indexOf(')') + 1);
        for (int k = index + 1, hops = 0; k < insns.size() && hops < 4; hops++) {
            var next = insns.get(k);
            int op = next.opcode();
            if (op == ARETURN) {
                return boxType(returnDescriptor);
            }
            int slot = op == ASTORE ? next.index() : op >= ASTORE_0 && op <= ASTORE_3 ? op - ASTORE_0 : -1;
            if (slot >= 0) {
                var local = code.localAt(slot, k + 1 < insns.size() ? insns.get(k + 1).bci() : next.bci());
                if (local.isPresent()) {
                    return boxType(local.get().descriptor());
                }
                break;
            }
            if ((op == GOTO || op == GOTO_W) && indexOfBci.containsKey(next.targets()[0])) {
                k = indexOfBci.get(next.targets()[0]);
                continue;
            }
            break;
        }
        var kinds = new java.util.LinkedHashSet<Type.VectorType>();
        parameterDescriptors(method.descriptor()).forEach(d -> boxType(d).ifPresent(kinds::add));
        boxType(returnDescriptor).ifPresent(kinds::add);
        return kinds.size() == 1 ? Optional.of(kinds.iterator().next()) : Optional.empty();
    }

    /**
     * A call on a boxed class in a null-aware device function: {@code valueOf} boxes, the
     * {@code xxxValue()} getters unbox (failing the row on null, as Java throws a
     * NullPointerException), and anything else that takes or returns a box is refused.
     * Returns false for a call that has nothing to do with boxes.
     */
    private boolean boxCall(uk.ac.manchester.tornado.tc.frontend.classfile.ConstantPool.MemberRef ref, List<Value> args, int opcode, int bci) {
        var owner = ref.owner();
        boolean ownerIsBox = BOXES.containsKey(owner) || owner.equals("java/lang/Number");
        boolean mentionsBox = BOXES.keySet().stream().anyMatch(b -> ref.descriptor().contains("L" + b + ";"));
        if (!ownerIsBox && !mentionsBox) {
            return false;
        }
        var returnDescriptor = ref.descriptor().substring(ref.descriptor().indexOf(')') + 1);
        if (opcode == INVOKESTATIC && ref.name().equals("valueOf") && args.size() == 1 && !args.get(0).type().equals(ApiTypes.STRING) && boxType(returnDescriptor).isPresent()) {
            var box = boxType(returnDescriptor).get();
            var value = args.get(0);
            var lane = box.element();
            if (!value.type().equals(lane)) {
                value = builder.convert(ConvertOp.TRUNC, value, lane); // byte, short, char, boolean: an int on the JVM stack
            }
            push(makeBox(box, laneConstant(lane, 1), value));
            return true;
        }
        if (opcode != INVOKESTATIC && ref.name().endsWith("Value") && ref.descriptor().startsWith("()") && args.size() == 1 && isBox(args.get(0).type())) {
            var box = args.get(0);
            failIf(isNull(box), ERRC_NULL_POINTER);
            var lane = ((Type.VectorType) box.type()).element();
            Value value = lane(box, 1);
            // On the JVM stack: an int for the narrow lanes (char and boolean unsigned).
            char from = lane.equals(Type.I64) ? 'J' : lane.equals(Type.F32) ? 'F' : lane.equals(Type.F64) ? 'D' : 'I';
            if (lane.equals(Type.I8) || lane.equals(Type.I16)) {
                boolean unsigned = owner.equals("java/lang/Character") || owner.equals("java/lang/Boolean");
                value = builder.convert(unsigned ? ConvertOp.ZEXT : ConvertOp.SEXT, value, Type.I32);
            }
            push(value);
            char to = returnDescriptor.charAt(0);
            char wide = "BSCZ".indexOf(to) >= 0 ? 'I' : to;
            if (from != wide) {
                convert(conversion(from, wide), bci);
            }
            if ("BSC".indexOf(to) >= 0) {
                convert(conversion('I', to), bci); // byteValue() and the like: idempotent on a lane that is already that width
            }
            return true;
        }
        throw error("TC-E3505", "call to " + owner.replace('/', '.') + "." + ref.name() + ref.descriptor()
                + ": boxed values are used through valueOf, the xxxValue() getters and comparisons with null", bci);
    }

    /** The opcode of the JVM conversion {@code from}2{@code to} ({@code i2l}, {@code d2i}, {@code i2b}, ...). */
    private static int conversion(char from, char to) {
        var names = List.of("i2l", "i2f", "i2d", "l2i", "l2f", "l2d", "f2i", "f2l", "f2d", "d2i", "d2l", "d2f", "i2b", "i2c", "i2s");
        // Descriptor letters to the mnemonics' (J is long: l2d).
        var name = (from == 'J' ? 'l' : Character.toLowerCase(from)) + "2" + (to == 'J' ? 'l' : Character.toLowerCase(to));
        int k = names.indexOf(name);
        if (k < 0) {
            throw new IllegalArgumentException("no conversion " + name);
        }
        return I2L + k;
    }

    /** The zero of a type, for the return after a failure (never stored: the function has ended). */
    private Value zeroOf(Type type) {
        return switch (type) {
            case Type.VectorType vec -> builder.intrinsic("tornado.vector.make", vec, java.util.Collections.nCopies(vec.length(), laneConstant(vec.element(), 0)));
            case Type.ValueType value -> builder.intrinsic(VALUE_MAKE, value, value.fields().stream().map(f -> zeroOf(f.type())).toList());
            default -> laneConstant(type, 0);
        };
    }

    /** A primitive field of an enum value (an ordinal): the constants' values, selected by ordinal. */
    private Value enumField(Value ordinal, List<Number> values, Type type) {
        Value result = constantOf(type, values.get(values.size() - 1));
        for (int k = values.size() - 2; k >= 0; k--) {
            if (values.get(k).equals(values.get(values.size() - 1)) && result instanceof Inst c && (c.opcode() instanceof Opcode.ConstInt || c.opcode() instanceof Opcode.ConstFloat)) {
                continue;
            }
            var is = builder.icmp(IntPredicate.EQ, ordinal, builder.constInt(Type.I32, k));
            result = builder.select(is, constantOf(type, values.get(k)), result);
        }
        return result;
    }

    private Value constantOf(Type type, Number v) {
        return type.isFloat() ? builder.constFloat(type, v.doubleValue()) : builder.constInt(type, v.longValue());
    }

    /**
     * Local arrays of value types are the only reference arrays kernels use: {@code HalfFloat[]}
     * holds f16 values, {@code Half2[]} half2 vectors.
     */
    private Optional<Type> halfElements(Value array) {
        if (array.type() instanceof Type.ArrayType(var element) && element.equals(Type.F16)) {
            return Optional.of(Type.F16); // a HalfFloat[] parameter of an inlined helper
        }
        return localValueArrayElement(array, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /**
     * Whether {@code v} is a local {@code HalfFloat[]}. A block argument (the array read after an
     * if or in a loop) is one when a definition reaching it on an incoming path is: block arguments
     * only collapse to their single incoming value once translation has finished.
     */
    private Optional<Type> localValueArrayElement(Value v, Set<Value> visited) {
        if (!visited.add(v)) {
            return Optional.empty();
        }
        if (v instanceof Inst inst) {
            return LocalArrays.element(inst).filter(e -> e.equals(Type.F16) || e instanceof Type.VectorType);
        }
        if (!(v instanceof BlockArg arg) || ssa.keyOf(arg) == null) {
            return Optional.empty();
        }
        var key = ssa.keyOf(arg);
        for (var pred : preds.getOrDefault(arg.block(), List.of())) {
            var reaching = ssa.reachingDefinition(key, pred, false, Collections.newSetFromMap(new IdentityHashMap<>()));
            var element = reaching == null ? Optional.<Type>empty() : localValueArrayElement(reaching, visited);
            if (element.isPresent()) {
                return element;
            }
        }
        return Optional.empty();
    }

    /** Local (shared or private) arrays are pointers: element i is {@code ptr.index T %p[%i]}. */
    private Value pointerLoad(Value pointer, Value index, Type element) {
        return builder.load(elementPointer(pointer, index, element), element);
    }

    private Value elementPointer(Value pointer, Value index, Type element) {
        return builder.pointerIndex(pointer, index, element);
    }

    private void arithmetic(int op) {
        var rhs = pop();
        var lhs = pop();
        int base = (op - IADD) / 4; // add, sub, mul, div, rem
        boolean isFloat = lhs.type().isFloat();
        var binary = switch (base) {
            case 0 -> isFloat ? BinaryOp.FADD : BinaryOp.ADD;
            case 1 -> isFloat ? BinaryOp.FSUB : BinaryOp.SUB;
            case 2 -> isFloat ? BinaryOp.FMUL : BinaryOp.MUL;
            case 3 -> isFloat ? BinaryOp.FDIV : BinaryOp.DIV;
            default -> isFloat ? BinaryOp.FREM : BinaryOp.REM;
        };
        if ((binary == BinaryOp.DIV || binary == BinaryOp.REM) && Frontend.deviceFunctionModes().errors()) {
            // Java throws ArithmeticException("/ by zero"): the device function fails the row.
            failIf(builder.icmp(IntPredicate.EQ, rhs, builder.constInt(rhs.type(), 0)), ERRC_DIVISION_BY_ZERO);
        }
        push(builder.binary(binary, lhs, rhs));
    }

    private void bitwise(int op) {
        var rhs = pop();
        var lhs = pop();
        var binary = switch ((op - ISHL) / 2) {
            case 0 -> BinaryOp.SHL;
            case 1 -> BinaryOp.SHR;
            case 2 -> BinaryOp.USHR;
            case 3 -> BinaryOp.AND;
            case 4 -> BinaryOp.OR;
            default -> BinaryOp.XOR;
        };
        if ((binary == BinaryOp.SHL || binary == BinaryOp.SHR || binary == BinaryOp.USHR) && !rhs.type().equals(lhs.type())) {
            // Java long shifts take an int count.
            rhs = builder.convert(ConvertOp.SEXT, rhs, lhs.type());
        }
        push(builder.binary(binary, lhs, rhs));
    }

    private void convert(int op, int bci) {
        var v = pop();
        var b = builder;
        push(switch (Bytecode.name(op)) {
            case "i2l" -> b.convert(ConvertOp.SEXT, v, Type.I64);
            case "i2f" -> b.convert(ConvertOp.I2F, v, Type.F32);
            case "i2d", "l2d" -> b.convert(ConvertOp.I2F, v, Type.F64);
            case "l2i" -> b.convert(ConvertOp.TRUNC, v, Type.I32);
            case "l2f" -> b.convert(ConvertOp.I2F, v, Type.F32);
            case "f2i", "d2i" -> b.convert(ConvertOp.F2I_SAT, v, Type.I32);
            case "f2l", "d2l" -> b.convert(ConvertOp.F2I_SAT, v, Type.I64);
            case "f2d" -> b.convert(ConvertOp.FEXT, v, Type.F64);
            case "d2f" -> b.convert(ConvertOp.FTRUNC, v, Type.F32);
            case "i2b" -> b.convert(ConvertOp.SEXT, b.convert(ConvertOp.TRUNC, v, Type.I8), Type.I32);
            case "i2c" -> b.convert(ConvertOp.ZEXT, b.convert(ConvertOp.TRUNC, v, Type.I16), Type.I32);
            case "i2s" -> b.convert(ConvertOp.SEXT, b.convert(ConvertOp.TRUNC, v, Type.I16), Type.I32);
            default -> throw error("TC-E1002", "bytecode '" + Bytecode.name(op) + "' is not supported in kernels", bci);
        });
    }

    /** {@code lcmp}/{@code fcmp*}/{@code dcmp*} whose result is used as an int: -1, 0 or 1. */
    private Value threeWayCompare(int op, Value lhs, Value rhs) {
        var b = builder;
        boolean isFloat = op != LCMP;
        var lt = isFloat ? b.fcmp(op == FCMPG || op == DCMPG ? FloatPredicate.OLT : FloatPredicate.ULT, lhs, rhs) : b.icmp(IntPredicate.SLT, lhs, rhs);
        var eq = isFloat ? b.fcmp(FloatPredicate.OEQ, lhs, rhs) : b.icmp(IntPredicate.EQ, lhs, rhs);
        var minusOne = b.constInt(Type.I32, -1);
        var zero = b.constInt(Type.I32, 0);
        var one = b.constInt(Type.I32, 1);
        return b.select(lt, minusOne, b.select(eq, zero, one));
    }

    private static final String WRITE_ONLY_PACKAGE = "uk/ac/manchester/tornado/api/types/matrix/";
    private static final String WRITE_ONLY = "tc.write_only_object";

    private static boolean isWriteOnly(Value value) {
        return value instanceof Inst i && i.opcode() instanceof Opcode.Intrinsic(var name) && name.equals(WRITE_ONLY);
    }

    /**
     * A matrix the kernel allocates and only passes to its constructor and to void methods taking
     * primitives (set, fill, clear) changes nothing anyone reads: the allocation and those calls are
     * dropped (dead-allocation elimination, as escape analysis would do). Any other use observes it.
     */
    private void removeWriteOnlyObjects() {
        boolean removed = false;
        for (var block : function.blocks()) {
            for (var object : List.copyOf(block.insts())) {
                if (!isWriteOnly(object)) {
                    continue;
                }
                for (var user : object.users()) {
                    boolean mutator = user.opcode() instanceof Opcode.Call(var callee) && user.type().equals(Type.VOID) && user.operand(0) == object
                            && user.operands().stream().skip(1).allMatch(v -> v != object && (v.type().isInteger() || v.type().isFloat()))
                            && java.util.regex.Pattern.matches(".*\\.(_init_|set\\w*|fill|clear)_[^.]*", callee);
                    if (!mutator) {
                        throw error("TC-E1011", "allocating an object (" + object.type().text() + ") is not supported in kernels: only its constructor and setters may use it", user.loc().bci());
                    }
                }
                for (var user : List.copyOf(object.users())) {
                    user.erase();
                }
                object.erase();
                removed = true;
            }
        }
        if (removed) {
            // The dropped calls' bodies are no longer needed by the inliner.
            var called = new java.util.HashSet<String>();
            for (var block : function.blocks()) {
                for (var inst : block.insts()) {
                    if (inst.opcode() instanceof Opcode.Call(var callee)) {
                        called.add(callee);
                    }
                }
            }
            callees.keySet().retainAll(called);
        }
    }

    private void invoke(Insn insn) {
        var ref = classFile.constants().member(insn.index());
        // Java-exact math: the StrictMath-specified functions are inlined (to FdLibm), not bound.
        var binding = source.javaMath() && Bindings.javaExact(ref.owner(), ref.name(), ref.descriptor()) ? Optional.<Bindings.Binding>empty()
                : Bindings.method(ref.owner(), ref.name(), ref.descriptor());
        int argCount = parameterDescriptors(ref.descriptor()).size() + (insn.opcode() == INVOKESTATIC ? 0 : 1);
        var args = new ArrayList<Value>();
        for (int k = 0; k < argCount; k++) {
            args.add(0, pop());
        }
        var returnType = typeOf(ref.descriptor().substring(ref.descriptor().indexOf(')') + 1));
        if (ref.owner().equals(ARITHMETIC_EXCEPTION) && ref.name().equals("<init>") && !args.isEmpty() && exceptionCodes.containsKey(args.get(0))) {
            // new ArithmeticException(message): the message says which error code it is ("/ by zero").
            if (args.size() > 1 && args.get(1) instanceof Inst m && m.opcode() instanceof Opcode.Intrinsic(var n) && n.equals(STRING)
                    && m.immediates().requireString("value").contains("by zero")) {
                exceptionCodes.put(args.get(0), ERRC_DIVISION_BY_ZERO);
            }
            return;
        }
        if (Frontend.deviceFunctionModes().nullAware() && boxCall(ref, args, insn.opcode(), insn.bci())) {
            return;
        }
        if (ref.name().equals("<init>") && !args.isEmpty() && args.get(0).type() instanceof Type.ValueType) {
            valueConstructorCall(ref, args, insn.bci());
            return;
        }
        if (ref.name().equals("<init>") && (ref.owner().equals("java/lang/Object") || ref.owner().equals("java/lang/Record")) && !args.isEmpty() && args.get(0).type() instanceof Type.ObjectType) {
            return; // super() of an object the kernel allocates: Object and Record have no state
        }
        var enumOwner = source.enumInfo(ref.owner());
        if (enumOwner.isPresent() && ref.name().equals("ordinal") && ref.descriptor().equals("()I")) {
            push(args.get(0));
            return;
        }
        var collection = Bindings.collection(ref.owner());
        if (ref.name().equals("<init>") && ref.descriptor().equals("(I)V") && collection.isPresent()) {
            var c = collection.get();
            var n = args.get(1);
            var width = builder.constInt(Type.I32, c.width());
            var storage = localArray(AddressSpace.PRIVATE, c.element(), builder.binary(BinaryOp.MUL, n, width));
            rebind(args.get(0), builder.intrinsic(LocalCollections.NAME, args.get(0).type(), List.of(storage, n, width)));
            return;
        }
        if (ref.owner().equals(Bindings.DEBUG) && ref.name().equals("printf")) {
            var what = "Debug.printf needs a constant format string and its arguments passed directly";
            var format = compileTime(args.get(0), STRING, what, insn.bci()).immediates().requireString("value");
            var values = varargValues(compileTime(args.get(1), VARARGS, what, insn.bci()), "Debug.printf", insn.bci());
            // The format is kept as the Java string: each dialect spells (escapes) it itself.
            builder.intrinsic("tornado.printf", Immediates.of("format", format), Type.VOID, values);
            return;
        }
        if (ref.owner().equals(Bindings.KERNEL_CONTEXT) && (ref.name().equals("launch") || ref.name().equals("launch3D"))) {
            deviceLaunch(ref, args, insn.bci());
            return;
        }
        if (binding.isEmpty() || binding.get() instanceof Bindings.InlineJava) {
            // Static calls, and instance calls on objects: resolved against the static type (the
            // runtime checks object arguments have exactly their declared class) and inlined.
            if (insn.opcode() == INVOKESTATIC || (!args.isEmpty() && args.get(0).type() instanceof Type.ObjectType o && !o.equals(ApiTypes.KERNEL_CONTEXT)) || enumOwner.isPresent()
                    || (!args.isEmpty() && args.get(0).type() instanceof Type.ValueType) || binding.filter(Bindings.InlineJava.class::isInstance).isPresent()) {
                checkValueArguments(ref, args, insn.opcode() == INVOKESTATIC, insn.bci());
                var callee = calleeName(ref.owner(), ref.name(), ref.descriptor());
                callees.put(callee, ref);
                var fromCallee = returnedBy(callee, ref, returnType, args);
                var call = builder.call(callee, returnType, args);
                if (call.type() instanceof Type.VectorType && args.stream().anyMatch(a -> a.type() instanceof Type.ValueType)) {
                    vectorsInValues.add(call); // possibly a vector the value object holds (an accessor)
                }
                if (call.producesValue()) {
                    push(call);
                }
                if (!fromCallee.always().isEmpty()) {
                    rebind(args.get(fromCallee.always().get(0)), call); // v = f(v): f's changes are the vector's
                } else if (!fromCallee.sometimes().isEmpty()) {
                    vectors.mayReturn(call, fromCallee);
                }
                return;
            }
            throw error("TC-E1003", "call to " + ref.owner().replace('/', '.') + "." + ref.name() + ref.descriptor() + " is not supported in kernels yet", insn.bci());
        }
        switch (binding.get()) {
            case Intrinsic(var name, var type, var immediates) -> {
                var operands = insn.opcode() == INVOKESTATIC ? args : args.subList(1, args.size());
                checkMmaShape(name, operands, insn.bci());
                checkSwizzledRowLength(name, operands, insn.bci());
                var result = builder.intrinsic(name, immediates, type, operands);
                if (result.producesValue()) {
                    push(result);
                }
            }
            case ArrayGet g -> {
                // Sub-int elements widen to int on the JVM operand stack (char unsigned, others signed).
                var loaded = builder.arrayLoad(args.get(0), args.get(1));
                var element = loaded.type();
                push(element.equals(Type.I8) || element.equals(Type.I16) ? builder.convert(ref.descriptor().endsWith(")C") ? ConvertOp.ZEXT : ConvertOp.SEXT, loaded, Type.I32) : loaded);
            }
            case ArraySet s -> {
                var element = args.get(0).type() instanceof Type.ArrayType(var e) ? e : args.get(2).type();
                var value = args.get(2);
                builder.arrayStore(args.get(0), args.get(1), element.equals(value.type()) ? value : builder.convert(ConvertOp.TRUNC, value, element));
            }
            case ArraySize(var type) -> push(builder.arrayLength(args.get(0), type));
            case Bindings.Convert(var op, var result) -> push(builder.convert(op, args.get(args.size() - 1), result));
            case Bindings.ValueInit(var from, var op, var result) -> {
                // args.get(0) is the placeholder pushed by `new`: every copy of it (from `dup`) becomes the value.
                var arg = args.get(1);
                var narrowed = arg.type().equals(from) ? arg : builder.convert(ConvertOp.TRUNC, arg, from);
                var value = builder.convert(op, narrowed, result);
                var placeholder = args.get(0);
                var rebuilt = new ArrayDeque<Value>();
                for (var v : stack) {
                    rebuilt.addLast(v == placeholder ? value : v);
                }
                stack = rebuilt;
            }
            case Bindings.InlineJava j -> throw error("TC-E9002", "inline-Java binding reached the intrinsic switch", insn.bci());
            case Bindings.Atomic(var name, var value, var returnsPrevious) -> {
                // args: context, array, index, values... A local array is a pointer: pass the element's
                // address; a global array stays (array, index) until ABI lowering gives its address.
                var array = args.get(1);
                var operands = new ArrayList<Value>();
                if (array.type() instanceof Type.PointerType) {
                    operands.add(elementPointer(array, args.get(2), value));
                } else {
                    operands.add(array);
                    operands.add(args.get(2));
                }
                operands.addAll(args.subList(3, args.size()));
                var result = builder.intrinsic("tornado.atomic." + name, returnsPrevious ? value : Type.VOID, operands);
                if (returnsPrevious) {
                    push(result);
                }
            }
            case Bindings.ByteView(var type, var store) -> {
                if (store) {
                    builder.arrayStore(args.get(0), args.get(1), args.get(2));
                } else {
                    push(builder.arrayLoad(args.get(0), args.get(1), type));
                }
            }
            case Bindings.AtomicNew a -> {
                var initial = args.size() > 1 ? args.get(1) : builder.constInt(Type.I32, 0);
                rebind(args.get(0), builder.intrinsic("tornado.atomic_int.new", ApiTypes.ATOMIC_INTEGER, List.of(initial)));
            }
            case Bindings.AtomicOp(var name, var delta) -> {
                var operands = new ArrayList<Value>(List.of(args.get(0)));
                operands.add(args.size() > 1 ? args.get(1) : builder.constInt(Type.I32, delta));
                var result = builder.intrinsic("tornado.atomic_int." + name, name.equals("set") ? Type.VOID : Type.I32, operands);
                if (result.producesValue()) {
                    push(result);
                }
            }
            case Bindings.VectorInit(var vec) -> {
                var element = vec.element();
                var lanes = new ArrayList<Value>();
                for (int l = 0; l < vec.length(); l++) {
                    lanes.add(args.size() > 1 ? narrow(args.get(1 + l), element) : zero(element));
                }
                var value = builder.intrinsic("tornado.vector.make", vec, lanes);
                rebind(args.get(0), value);
            }
            case Bindings.VectorGet(var lane) -> {
                var vector = args.get(0);
                var element = ((Type.VectorType) vector.type()).element();
                var known = lane >= 0 ? java.util.OptionalLong.of(lane) : Constants.integer(throughTrivialMerges(args.get(1)));
                // A lane by a loop index (Float8.add's loop) stays an operand until unrolling makes it a
                // constant; legality refuses one that is still variable after optimisation (TC-E1010).
                var value = known.isPresent() ? builder.intrinsic("tornado.vector.lane", Immediates.of("lane", known.getAsLong()), element, List.of(vector))
                        : builder.intrinsic("tornado.vector.lane_at", element, List.of(vector, args.get(1)));
                push(element.equals(Type.I8) || element.equals(Type.I16) ? builder.convert(ConvertOp.SEXT, value, Type.I32) : value);
            }
            case Bindings.ReceiverIntrinsic(var name, var type) -> {
                var result = builder.intrinsic(name, type, args);
                if (result.producesValue()) {
                    push(result);
                }
            }
            case Bindings.VectorWhole(var op) -> {
                var vector = args.get(0);
                var vec = (Type.VectorType) vector.type();
                switch (op) {
                    case "set" -> rebind(vector, vectors.copy(builder, args.get(1))); // its own object from here on
                    case "fill" -> rebind(vector, builder.intrinsic("tornado.vector.make", vec, java.util.Collections.nCopies(vec.length(), narrow(args.get(1), vec.element()))));
                    default -> push(builder.constInt(Type.I32, vec.length()));
                }
            }
            case Bindings.VectorSlice(var start, var count) -> {
                var vector = args.get(0);
                var element = ((Type.VectorType) vector.type()).element();
                var lanes = new java.util.ArrayList<Value>();
                for (int l = start; l < start + count; l++) {
                    lanes.add(builder.intrinsic("tornado.vector.lane", Immediates.of("lane", l), element, List.of(vector)));
                }
                push(builder.intrinsic("tornado.vector.make", new Type.VectorType(element, count), lanes));
            }
            case Bindings.VectorSet(var lane) -> {
                var vector = args.get(0);
                var element = ((Type.VectorType) vector.type()).element();
                var known = lane >= 0 ? java.util.OptionalLong.of(lane) : Constants.integer(throughTrivialMerges(args.get(1)));
                var value = narrow(args.get(args.size() - 1), element);
                var updated = known.isPresent() ? builder.intrinsic("tornado.vector.insert", Immediates.of("lane", known.getAsLong()), vector.type(), List.of(vector, value))
                        : builder.intrinsic("tornado.vector.insert_at", vector.type(), List.of(vector, args.get(1), value));
                rebind(vector, updated);
            }
            case Bindings.HalfBits h -> push(builder.convert(ConvertOp.SEXT, builder.convert(ConvertOp.BITCAST, args.get(0), Type.I16), Type.I32));
            case Bindings.HalfArith(var op) -> {
                var a = builder.convert(ConvertOp.FEXT, args.get(0), Type.F32);
                var c = builder.convert(ConvertOp.FEXT, args.get(1), Type.F32);
                push(builder.convert(ConvertOp.FTRUNC, builder.binary(op, a, c), Type.F16));
            }
            case SharedArray(var element) -> push(localArray(AddressSpace.SHARED, element, args.get(1)));
            case Identity i -> push(args.get(0));
        }
    }

    /**
     * A local or shared array. A constant length gives the allocation now; any other length (a scalar
     * argument, say) gives a pending allocation that value specialisation may make constant
     * ({@link LocalArrays} materialises it, or reports TC-E1004).
     */
    private Value localArray(AddressSpace space, Type element, Value length) {
        if (length instanceof Inst inst && inst.opcode() instanceof Opcode.ConstInt(var v) && v > 0) {
            return builder.alloca(space, element, (int) v);
        }
        return builder.intrinsic(LocalArrays.PENDING, LocalArrays.pendingImmediates(space, element), new Type.PointerType(space), List.of(length));
    }

    /**
     * A constant table ({@link ConstantTables}): a pointer to constant memory holding its values
     * ({@code tc.table}), which the dialects declare once as a read-only array. Reads go through it as
     * through any array.
     */
    private Value constantTable(ConstantTables.Table table) {
        var element = switch (table.newarrayType()) {
            case 4, 8 -> Type.I8;
            case 5, 9 -> Type.I16;
            case 6 -> Type.F32;
            case 7 -> Type.F64;
            case 10 -> Type.I32;
            default -> Type.I64;
        };
        var bits = new StringBuilder();
        for (var v : table.values()) {
            if (!bits.isEmpty()) {
                bits.append(',');
            }
            // Raw bits for floating point, so -0.0, NaN payloads and every last digit survive the text.
            bits.append(v instanceof Double d ? Double.doubleToRawLongBits(d) : v instanceof Float f ? Float.floatToRawIntBits(f) : v.longValue());
        }
        return builder.intrinsic(TABLE, Immediates.of("elem", element.text(), "count", (long) table.values().size(), "values", bits.toString()),
                new Type.PointerType(AddressSpace.CONSTANT), List.of());
    }

    // ---------------------------------------------------------------- helpers

    private void push(Value v) {
        stack.addLast(v);
    }

    private Value pop() {
        return stack.removeLast();
    }

    private static int category(Value v) {
        return v.type().equals(Type.I64) || v.type().equals(Type.F64) ? 2 : 1;
    }

    private static Local localKey(int slot, char kind) {
        return new Local(slot, kind);
    }

    private static char descriptorKind(String descriptor) {
        return switch (descriptor.charAt(0)) {
            case 'L', '[' -> 'A';
            case 'J' -> 'J';
            case 'F' -> 'F';
            case 'D' -> 'D';
            default -> 'I';
        };
    }

    private static Type primitive(char kind) {
        return switch (kind) {
            case 'I' -> Type.I32;
            case 'J' -> Type.I64;
            case 'F' -> Type.F32;
            default -> Type.F64;
        };
    }

    private static IntPredicate intPredicate(int condition) {
        return switch (condition) {
            case 0 -> IntPredicate.EQ;
            case 1 -> IntPredicate.NE;
            case 2 -> IntPredicate.SLT;
            case 3 -> IntPredicate.SGE;
            case 4 -> IntPredicate.SGT;
            default -> IntPredicate.SLE;
        };
    }

    /**
     * The predicate of {@code xcmpl/xcmpg} followed by {@code if<cond>}: {@code cmpl} yields -1 for
     * NaN, {@code cmpg} yields 1, which decides whether the fused comparison is ordered or unordered.
     */
    private static FloatPredicate floatPredicate(int condition, boolean nanIsGreater) {
        return switch (condition) {
            case 0 -> FloatPredicate.OEQ;
            case 1 -> FloatPredicate.UNE;
            case 2 -> nanIsGreater ? FloatPredicate.OLT : FloatPredicate.ULT;
            case 3 -> nanIsGreater ? FloatPredicate.UGE : FloatPredicate.OGE;
            case 4 -> nanIsGreater ? FloatPredicate.UGT : FloatPredicate.OGT;
            default -> nanIsGreater ? FloatPredicate.OLE : FloatPredicate.ULE;
        };
    }

    static List<String> parameterDescriptors(String descriptor) {
        var result = new ArrayList<String>();
        int i = 1;
        while (descriptor.charAt(i) != ')') {
            int start = i;
            while (descriptor.charAt(i) == '[') {
                i++;
            }
            if (descriptor.charAt(i) == 'L') {
                i = descriptor.indexOf(';', i);
            }
            i++;
            result.add(descriptor.substring(start, i));
        }
        return result;
    }

    /** The one {@code MMAShape} each fixed-shape MMA intrinsic computes, by intrinsic name. */
    private static final java.util.Map<String, String> MMA_SHAPES = java.util.Map.of("tornado.mma.m16n8k8_tf32", "M16N8K8");

    /**
     * Refuses an MMA call whose {@code MMAShape} argument (an enum constant, so its ordinal here) is not
     * the shape the intrinsic computes: the shape operand is otherwise ignored, so a wrong one would run
     * the other shape without a word.
     */
    private void checkMmaShape(String name, List<Value> operands, int bci) {
        var expected = MMA_SHAPES.get(name);
        if (expected == null || !(operands.get(operands.size() - 1) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var ordinal))) {
            return;
        }
        var shapes = source.enumInfo(Bindings.MMA_SHAPE);
        if (shapes.isPresent() && ordinal != shapes.get().constants().indexOf(expected)) {
            throw error("TC-E1016", "this MMA computes MMAShape." + expected + "; the call passes MMAShape." + shapes.get().constants().get((int) ordinal), bci);
        }
    }

    /** Smallest {@code tileN} of {@code mmaLoadBPairSwizzled}: rows of 128 bytes, so the XOR stays in the row. */
    private static final int MIN_SWIZZLED_TILE_N = 64;

    /**
     * Refuses a constant {@code tileN} of {@code mmaLoadBPairSwizzled} that is not a power of two of at
     * least 64: the device code takes the row of an offset as a shift by log2 of the row length, so
     * another length would read the wrong chunks without a word.
     */
    private void checkSwizzledRowLength(String name, List<Value> operands, int bci) {
        if (!name.equals("tornado.mma.load_b.pair.swizzled") || !(operands.get(1) instanceof Inst c && c.opcode() instanceof Opcode.ConstInt(var tileN))) {
            return;
        }
        if (tileN < MIN_SWIZZLED_TILE_N || Long.bitCount(tileN) != 1) {
            throw error("TC-E1017", "mmaLoadBPairSwizzled needs tileN to be a power of two of at least " + MIN_SWIZZLED_TILE_N + "; the call passes " + tileN, bci);
        }
    }

    private FrontendError error(String code, String message, int bci) {
        return new FrontendError(new Diagnostic(code, message, method.name() + method.descriptor() + " at bci " + bci, new Loc(sourceFile, this.code.lineAt(bci), bci)));
    }
}
