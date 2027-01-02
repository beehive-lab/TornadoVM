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
package uk.ac.manchester.tornado.tc.codegen;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import uk.ac.manchester.tornado.tc.codegen.CEmitter.EmitException;
import uk.ac.manchester.tornado.tc.ir.AddressSpace;
import uk.ac.manchester.tornado.tc.ir.Function;
import uk.ac.manchester.tornado.tc.ir.Inst;
import uk.ac.manchester.tornado.tc.ir.Loc;
import uk.ac.manchester.tornado.tc.ir.Opcode;
import uk.ac.manchester.tornado.tc.ir.Opcode.BinaryOp;
import uk.ac.manchester.tornado.tc.ir.Opcode.FloatPredicate;
import uk.ac.manchester.tornado.tc.ir.Type;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps.Dialect;
import uk.ac.manchester.tornado.tc.lower.S;

/**
 * Prints TC-S (post-ABI) as a WGSL compute shader.
 *
 * <p>WGSL is not a C dialect: it has no pointer casts, no pointers to storage that can be passed or
 * stored, no {@code goto} and no storage narrower than 32 bits (16 for {@code f16}). So a pointer is
 * the memory it points into, known at compile time, and a byte offset ({@code u32}) held in a variable
 * where the program needs one. Each array has one storage type, chosen from all its accesses: the
 * element type when every access has it, else 32-bit words, from which narrower and wider values are
 * put together. Stores narrower than a word are atomic updates of the word, since other threads may
 * write its other bytes.</p>
 *
 * <p>Values of {@code i8} and {@code i16} are {@code i32}s holding the sign-extended value.</p>
 *
 * <p><b>Bindings</b>, all in group 0 (a binding the kernel does not use is not declared):
 * {@value #ARGUMENTS_BINDING} is the uniform {@code tc_args}: {@value #GEOMETRY_WORDS} words of launch
 * geometry (global size, thread offset, group offset and group count, three each), then the scalar
 * parameters in order, two words for a 64-bit one and one for any other; {@value #ATOMICS_BINDING} is the region
 * of {@code AtomicInteger}s; the array parameters follow in order from {@value #FIRST_BUFFER_BINDING}.
 * The work-group size is the overridable constants {@code tc_local_x}, {@code tc_local_y} and
 * {@code tc_local_z}.</p>
 */
public final class WgslEmitter {

    public static final int ARGUMENTS_BINDING = 0;
    public static final int ATOMICS_BINDING = 1;
    public static final int FIRST_BUFFER_BINDING = 2;
    public static final int GEOMETRY_WORDS = 12;

    private static final int GLOBAL_SIZE = 0, THREAD_OFFSET = 3, GROUP_OFFSET = 6, GROUP_COUNT = 9;

    /** How an array is declared. */
    private enum Storage {
        /** An array of the one type every access has. */
        ELEMENTS,
        /** A local or private array of narrow integers, one {@code i32} for each. */
        WIDENED,
        /** {@code i32} words. */
        WORDS,
        /** {@code atomic<i32>} words. */
        ATOMIC_WORDS
    }

    /** An array: a kernel parameter, a local or private array, or a table of constants. */
    private static final class Memory {
        final String name;
        final AddressSpace space;
        /** Of a local or private array, else null. */
        final Type element;
        final int count;
        final Set<Type> accesses = new LinkedHashSet<>();
        boolean narrowStores;
        boolean atomics;
        Storage storage;
        /** The type of the elements when the storage is {@link Storage#ELEMENTS}. */
        Type type;

        Memory(String name, AddressSpace space, Type element, int count) {
            this.name = name;
            this.space = space;
            this.element = element;
            this.count = count;
        }

        void access(Type t, boolean store) {
            accesses.add(t);
            narrowStores |= store && size(scalar(t)) < Integer.BYTES;
        }

        void choose() {
            var only = accesses.size() == 1 ? accesses.iterator().next() : null;
            if (element != null && accesses.isEmpty()) {
                only = element;
            }
            boolean local = element != null;
            if (atomics) {
                storage = Storage.ATOMIC_WORDS;
            } else if (only != null && (!local || only.equals(element)) && (local || !(only instanceof Type.VectorType)) && size(scalar(only)) >= (scalar(only).isFloat() ? 2 : 4)) {
                storage = Storage.ELEMENTS;
                type = only;
            } else if (local && only != null && only.equals(element) && !(only instanceof Type.VectorType)) {
                storage = Storage.WIDENED;
            } else {
                storage = narrowStores && space != AddressSpace.PRIVATE ? Storage.ATOMIC_WORDS : Storage.WORDS;
            }
        }
    }

    private sealed interface Frame {
    }

    private record LoopFrame(String label, Set<String> breakTargets, Set<String> continueTargets, List<FlagJump> flagged) implements Frame {
    }

    /** A switch, or a labelled block written as one so that {@code break} leaves it. */
    private record SwitchFrame(Set<String> breakTargets, List<FlagJump> flagged) implements Frame {
    }

    private record LabelFrame(String label) implements Frame {
    }

    /** A jump that leaves several statements: each is left with {@code break} until the jump can be written. */
    private record FlagJump(int id, String label, boolean isBreak) {
    }

    private final boolean lineComments;
    private final Set<String> wrapped;
    private final Set<String> toWrap = new HashSet<>();
    private final Set<String> used = new HashSet<>();
    private final Map<S.Var, String> names = new IdentityHashMap<>();
    private final Map<S.Var, Memory> pointers = new IdentityHashMap<>();
    private final Map<Object, Memory> memories = new IdentityHashMap<>();
    private final Map<String, String> helpers = new LinkedHashMap<>();
    private final StringBuilder out = new StringBuilder();
    private final List<S.Stmt> origins = new ArrayList<>();
    private final Deque<Frame> frames = new ArrayDeque<>();
    private final Set<String> builtins = new java.util.TreeSet<>();
    private S.Stmt current;
    private boolean half;
    private boolean atomicsRegion;
    private boolean arguments;
    private int flagJumps;
    private String jumpFlag;

    private WgslEmitter(boolean lineComments, Set<String> wrapped) {
        this.lineComments = lineComments;
        this.wrapped = wrapped;
    }

    public static CEmitter.Result emit(S.Kernel kernel, boolean lineComments) {
        var wrapped = new HashSet<String>();
        while (true) {
            var emitter = new WgslEmitter(lineComments, Set.copyOf(wrapped));
            var result = emitter.kernel(kernel);
            if (emitter.toWrap.isEmpty() || !wrapped.addAll(emitter.toWrap)) {
                return result;
            }
        }
    }

    // ---------------------------------------------------------------- kernel

    private CEmitter.Result kernel(S.Kernel k) {
        var f = k.source();
        if (f.kind() != Function.Kind.KERNEL) {
            throw new EmitException("TC-E4001", "device functions are not supported on WebGPU");
        }
        var entry = CEmitter.entryName(f);
        used.add(entry);
        var naming = Naming.of(Dialect.WEBGPU);
        k.params().forEach(v -> names.put(v, naming.identifier(v.name(), used)));
        k.locals().forEach(v -> names.put(v, naming.identifier(v.name(), used)));
        jumpFlag = naming.identifier("jump", used);
        for (var p : k.params()) {
            if (p.type() instanceof Type.PointerType(var space)) {
                var memory = new Memory(names.get(p), space, null, 0);
                memories.put(p, memory);
                pointers.put(p, memory);
            }
        }
        for (var alloca : k.allocas()) {
            var a = alloca.kind();
            memories.put(alloca, new Memory(naming.identifier(alloca.name(), used), a.space(), a.element(), a.count()));
        }
        for (var block : f.blocks()) {
            for (var inst : block.insts()) {
                if (inst.opcode() instanceof Opcode.Intrinsic(var n) && n.equals(CEmitter.TABLE)) {
                    var table = new Memory(naming.identifier("table", used), AddressSpace.CONSTANT, tableElement(inst), inst.immediates().requireInt("count"));
                    memories.put(inst, table);
                }
            }
        }
        resolvePointers(k.body());
        collect(k.body());
        memories.values().forEach(Memory::choose);

        var parameters = new ArrayList<String>();
        int word = GEOMETRY_WORDS;
        for (var p : k.params()) {
            if (p.type() instanceof Type.PointerType) {
                continue;
            }
            parameters.add("var " + names.get(p) + ": " + typeName(p.type()) + " = " + argument(p.type(), word) + ";");
            word += size(p.type()) == Long.BYTES ? 2 : 1;
        }
        int words = word;
        parameters.forEach(l -> line(1, l));
        for (var v : k.locals()) {
            line(1, "var " + names.get(v) + ": " + (v.type() instanceof Type.PointerType ? "u32" : typeName(v.type())) + ";");
        }
        int declarations = out.length();
        int declarationLines = origins.size();
        var body = k.body();
        if (!body.isEmpty() && body.get(body.size() - 1) instanceof S.Return) {
            body = body.subList(0, body.size() - 1);
        }
        statements(body, Set.of(), 1);
        if (flagJumps > 0) {
            out.insert(declarations, "  var " + jumpFlag + ": i32 = 0i;\n");
            origins.add(declarationLines, null);
        }
        out.append("}\n");

        var module = new StringBuilder();
        module.append("override tc_local_x: u32 = 1u;\noverride tc_local_y: u32 = 1u;\noverride tc_local_z: u32 = 1u;\n\n");
        if (arguments) {
            module.append(binding(ARGUMENTS_BINDING, "uniform")).append("tc_args: array<vec4<u32>, ").append((words + 3) / 4).append(">;\n");
        }
        if (atomicsRegion) {
            module.append(binding(ATOMICS_BINDING, "storage, read_write")).append("tc_atomics: array<atomic<i32>>;\n");
        }
        int index = FIRST_BUFFER_BINDING;
        for (var p : k.params()) {
            if (memories.get(p) instanceof Memory m) {
                if (!m.accesses.isEmpty()) {
                    // read_write even if only read: a dispatch may not bind one buffer as both, and an array can be passed twice
                    module.append(binding(index, "storage, read_write")).append(m.name).append(": array<").append(elementName(m)).append(">;\n");
                }
                index++;
            }
        }
        for (var alloca : k.allocas()) {
            var m = memories.get(alloca);
            module.append(m.space == AddressSpace.SHARED ? "var<workgroup> " : "var<private> ").append(m.name).append(": array<").append(elementName(m)).append(", ").append(length(m)).append(">;\n");
        }
        memories.forEach((key, m) -> {
            if (key instanceof Inst inst) {
                module.append("var<private> ").append(m.name).append(": array<").append(elementName(m)).append(", ").append(m.count).append("> = array<").append(elementName(m)).append(", ").append(m.count)
                        .append(">(").append(tableValues(m.element, inst.immediates().requireString("values"))).append(");\n");
            }
        });
        module.append('\n');
        helpers.values().forEach(h -> module.append(h).append('\n'));

        var header = "@compute @workgroup_size(tc_local_x, tc_local_y, tc_local_z)\nfn " + entry + "(" + String.join(", ", builtins) + ") {\n";
        var definition = header + out;
        var source = (half ? "enable f16;\n\n" : "") + module + definition;
        return new CEmitter.Result(source, entry, List.of(), List.of(), definition, "", Collections.unmodifiableList(new ArrayList<>(origins)));
    }

    private static String binding(int index, String space) {
        return "@group(0) @binding(" + index + ") var<" + space + "> ";
    }

    private String elementName(Memory m) {
        return switch (m.storage) {
            case ELEMENTS -> typeName(m.type);
            case WIDENED, WORDS -> "i32";
            case ATOMIC_WORDS -> "atomic<i32>";
        };
    }

    private static int length(Memory m) {
        return switch (m.storage) {
            case ELEMENTS, WIDENED -> m.count;
            case WORDS, ATOMIC_WORDS -> Math.toIntExact(((long) m.count * size(m.element) + 3) / 4);
        };
    }

    private String word(int index) {
        arguments = true;
        return "tc_args[" + index / 4 + "][" + index % 4 + "]";
    }

    /** A scalar parameter, from its words. */
    private String argument(Type type, int word) {
        return switch (type) {
            case Type.IntType(var bits) when bits == 1 -> word(word) + " != 0u";
            case Type.IntType(var bits) when bits == 64 -> join(word(word), word(word + 1));
            case Type.IntType i -> "bitcast<i32>(" + word(word) + ")";
            case Type.FloatType f when f.equals(Type.F32) -> "bitcast<f32>(" + word(word) + ")";
            case Type.FloatType f when f.equals(Type.F16) -> {
                half = true;
                yield "f16(unpack2x16float(" + word(word) + ").x)";
            }
            default -> throw new EmitException("TC-E4001", "a parameter of type " + type.text() + " is not supported on WebGPU");
        };
    }

    /** An {@code i64} from two {@code u32}s. */
    private static String join(String low, String high) {
        return "((i64(" + high + ") << 32u) | i64(" + low + "))";
    }

    // ---------------------------------------------------------------- memory

    /** Finds the array each pointer variable points into. */
    private void resolvePointers(List<S.Stmt> body) {
        var assignments = new ArrayList<S.Assign>();
        forEach(body, s -> {
            if (s instanceof S.Assign a && a.target().type() instanceof Type.PointerType) {
                assignments.add(a);
            }
        });
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var a : assignments) {
                var memory = memory(a.value());
                if (memory == null) {
                    continue;
                }
                var known = pointers.putIfAbsent(a.target(), memory);
                if (known == null) {
                    changed = true;
                } else if (known != memory) {
                    throw chosenAtRunTime();
                }
            }
        }
    }

    private static EmitException chosenAtRunTime() {
        return new EmitException("TC-E4001", "an array chosen at run time (one variable for two arrays) is not supported on WebGPU, whose shaders cannot hold a pointer to a buffer");
    }

    /** The array a pointer points into; null when it is not known (yet). */
    private Memory memory(S.Expr pointer) {
        return switch (pointer) {
            case S.VarRef(var v) -> pointers.get(v);
            case S.AllocaRef(var alloca) -> memories.get(alloca);
            case S.ElementAddress e -> memory(e.address());
            case S.Op(var inst, var ops) -> switch (inst.opcode()) {
                case Opcode.PointerOffset p -> memory(ops.get(0));
                case Opcode.PointerIndex p -> memory(ops.get(0));
                case Opcode.Select s -> {
                    var a = memory(ops.get(1));
                    var b = memory(ops.get(2));
                    if (a != null && b != null && a != b) {
                        throw chosenAtRunTime();
                    }
                    yield a != null ? a : b;
                }
                default -> memories.get(inst);
            };
            default -> null;
        };
    }

    private Memory requireMemory(S.Expr pointer) {
        var memory = memory(pointer);
        if (memory == null) {
            throw new EmitException("TC-E4001", "a pointer whose array is not known at compile time is not supported on WebGPU");
        }
        return memory;
    }

    private static void forEach(List<S.Stmt> body, java.util.function.Consumer<S.Stmt> visit) {
        for (var s : body) {
            visit.accept(s);
            switch (s) {
                case S.If(var c, var t, var e) -> {
                    forEach(t, visit);
                    forEach(e, visit);
                }
                case S.Loop(var l, var b, var u) -> forEach(b, visit);
                case S.Labelled(var l, var b) -> forEach(b, visit);
                case S.Switch(var sel, var cases, var d) -> {
                    cases.forEach(c -> forEach(c.body(), visit));
                    forEach(d, visit);
                }
                default -> {
                }
            }
        }
    }

    /** Records how each array is accessed. */
    private void collect(List<S.Stmt> body) {
        forEach(body, s -> {
            switch (s) {
                case S.Assign a -> collect(a.value());
                case S.Effect e -> collect(e.op());
                case S.If i -> collect(i.condition());
                case S.Switch w -> collect(w.selector());
                case S.Return r -> r.value().ifPresent(this::collect);
                default -> {
                }
            }
        });
    }

    private void collect(S.Expr e) {
        switch (e) {
            case S.ElementAddress a -> collect(a.address());
            case S.Op(var inst, var ops) -> {
                ops.forEach(this::collect);
                switch (inst.opcode()) {
                    case Opcode.Load l -> requireMemory(ops.get(0)).access(inst.type(), false);
                    case Opcode.Store s -> requireMemory(ops.get(0)).access(ops.get(1).type(), true);
                    case Opcode.Intrinsic(var name) when name.startsWith("tornado.atomic.") -> {
                        var memory = requireMemory(ops.get(0));
                        memory.access(ops.get(1).type(), true);
                        memory.atomics = true;
                    }
                    case Opcode.Intrinsic(var name) when name.equals("tornado.dp4a") -> {
                        requireMemory(ops.get(0)).access(Type.I32, false);
                        requireMemory(ops.get(2)).access(Type.I32, false);
                    }
                    case Opcode.Intrinsic(var name) when name.equals("tornado.local.load_float4") -> requireMemory(ops.get(0)).access(Type.F32, false);
                    default -> {
                    }
                }
            }
            default -> {
            }
        }
    }

    /** A pointer's offset in its array, in bytes. */
    private String offset(S.Expr pointer) {
        return switch (pointer) {
            case S.VarRef(var v) -> memories.containsKey(v) ? "0u" : names.get(v);
            case S.AllocaRef a -> "0u";
            case S.ElementAddress e -> offset(e.address());
            case S.Op(var inst, var ops) -> switch (inst.opcode()) {
                case Opcode.PointerOffset p -> plus(offset(ops.get(0)), unsigned(ops.get(1), 1));
                case Opcode.PointerIndex(var element) -> plus(offset(ops.get(0)), unsigned(ops.get(1), size(element)));
                case Opcode.Select s -> "select(" + offset(ops.get(2)) + ", " + offset(ops.get(1)) + ", " + expr(ops.get(0)) + ")";
                default -> "0u";
            };
            default -> throw new EmitException("TC-E4001", "unexpected pointer expression on WebGPU");
        };
    }

    private static String plus(String a, String b) {
        return a.equals("0u") ? b : b.equals("0u") ? a : "(" + a + " + " + b + ")";
    }

    private static String plus(String a, int bytes) {
        return plus(a, bytes + "u");
    }

    /** {@code value * scale} as a {@code u32}. */
    private String unsigned(S.Expr value, int scale) {
        if (value instanceof S.Const(var c) && c.opcode() instanceof Opcode.ConstInt(var v)) {
            return Integer.toUnsignedString((int) (v * scale)) + "u";
        }
        if (value instanceof S.Op(var inst, var ops) && inst.opcode() instanceof Opcode.Convert(var op) && op == Opcode.ConvertOp.SEXT && ops.get(0).type().equals(Type.I32)) {
            return unsigned(ops.get(0), scale);
        }
        var text = "u32(" + expr(value) + ")";
        return scale == 1 ? text : "(" + text + " * " + scale + "u)";
    }

    /** The index of the element of {@code size} bytes that {@code pointer} addresses. */
    private String index(S.Expr pointer, int size) {
        var p = pointer instanceof S.ElementAddress e ? e.address() : pointer;
        if (p instanceof S.Op(var inst, var ops) && inst.opcode() instanceof Opcode.PointerIndex(var element) && size(element) == size && offset(ops.get(0)).equals("0u")) {
            return unsigned(ops.get(1), 1);
        }
        return scaled(offset(pointer), size);
    }

    private static String scaled(String offset, int size) {
        if (offset.equals("0u")) {
            return offset;
        }
        return Integer.bitCount(size) == 1 ? "(" + offset + " >> " + Integer.numberOfTrailingZeros(size) + "u)" : "(" + offset + " / " + size + "u)";
    }

    private String load(S.Expr pointer, Type type) {
        var m = requireMemory(pointer);
        if (m.storage == Storage.ELEMENTS && m.type.equals(type)) {
            return m.name + "[" + index(pointer, size(type)) + "]";
        }
        if (m.storage == Storage.WIDENED) {
            var value = m.name + "[" + index(pointer, size(type)) + "]";
            return type.equals(Type.I1) ? "(" + value + " != 0i)" : value;
        }
        if (type instanceof Type.VectorType(var element, var length)) {
            var lanes = new ArrayList<String>();
            for (int i = 0; i < length; i++) {
                lanes.add(loadAt(m, plus(offset(pointer), i * size(element)), element));
            }
            return typeName(type) + "(" + String.join(", ", lanes) + ")";
        }
        return size(type) == Integer.BYTES && m.storage != Storage.ELEMENTS ? fromWord(wordAt(m, index(pointer, 4)), type) : loadAt(m, offset(pointer), type);
    }

    private String loadAt(Memory m, String offset, Type type) {
        if (m.storage == Storage.ELEMENTS) {
            return m.name + "[" + scaled(offset, size(type)) + "]"; // a vector's lane
        }
        return switch (size(type)) {
            case 1, 2 -> {
                int bits = 8 * size(type);
                var name = "tc_load" + bits + "_" + m.name;
                helpers.putIfAbsent(name, "fn " + name + "(o: u32) -> i32 {\n  return extractBits(" + wordAt(m, "o >> 2u") + ", (o & " + (bits == 8 ? 3 : 2) + "u) * 8u, " + bits + "u);\n}\n");
                var value = name + "(" + offset + ")";
                yield type.equals(Type.I1) ? "(" + value + " != 0i)" : type.equals(Type.F16) ? halfFromBits(value) : value;
            }
            case 4 -> fromWord(wordAt(m, scaled(offset, 4)), type);
            case 8 -> {
                var name = "tc_load64_" + m.name;
                helpers.putIfAbsent(name, "fn " + name + "(o: u32) -> i64 {\n  return " + join("bitcast<u32>(" + wordAt(m, "o >> 2u") + ")", wordAt(m, "(o >> 2u) + 1u")) + ";\n}\n");
                yield name + "(" + offset + ")";
            }
            default -> throw new EmitException("TC-E4001", "memory access of type " + type.text() + " is not supported on WebGPU");
        };
    }

    private static String wordAt(Memory m, String index) {
        return m.storage == Storage.ATOMIC_WORDS ? "atomicLoad(&" + m.name + "[" + index + "])" : m.name + "[" + index + "]";
    }

    private static String fromWord(String word, Type type) {
        return type.equals(Type.F32) ? "bitcast<f32>(" + word + ")" : word;
    }

    /** The statements that store {@code value}. */
    private List<String> store(S.Expr pointer, S.Expr value) {
        var m = requireMemory(pointer);
        var type = value.type();
        var text = expr(value);
        if (m.storage == Storage.ELEMENTS && m.type.equals(type)) {
            return List.of(m.name + "[" + index(pointer, size(type)) + "] = " + text + ";");
        }
        if (m.storage == Storage.WIDENED) {
            return List.of(m.name + "[" + index(pointer, size(type)) + "] = " + asInt(text, type) + ";");
        }
        if (type instanceof Type.VectorType(var element, var length)) {
            var lines = new ArrayList<String>();
            for (int i = 0; i < length; i++) {
                lines.add(storeAt(m, plus(offset(pointer), i * size(element)), "(" + text + ")[" + i + "]", element));
            }
            return lines;
        }
        return List.of(size(type) == Integer.BYTES ? storeWord(m, index(pointer, 4), toWord(text, type)) : storeAt(m, offset(pointer), text, type));
    }

    private String storeAt(Memory m, String offset, String value, Type type) {
        if (m.storage == Storage.ELEMENTS) {
            return m.name + "[" + scaled(offset, size(type)) + "] = " + value + ";";
        }
        return switch (size(type)) {
            case 1, 2 -> {
                int bits = 8 * size(type);
                var name = "tc_store" + bits + "_" + m.name;
                var mask = bits == 8 ? "255i" : "65535i";
                var shift = "  let s = (o & " + (bits == 8 ? 3 : 2) + "u) * 8u;\n";
                // Clear, then set: the thread's own bytes only, whatever other threads do to the rest of the word.
                helpers.putIfAbsent(name, "fn " + name + "(o: u32, v: i32) {\n" + shift + (m.storage == Storage.ATOMIC_WORDS
                        ? "  atomicAnd(&" + m.name + "[o >> 2u], ~(" + mask + " << s));\n  atomicOr(&" + m.name + "[o >> 2u], (v & " + mask + ") << s);\n"
                        : "  " + m.name + "[o >> 2u] = (" + m.name + "[o >> 2u] & ~(" + mask + " << s)) | ((v & " + mask + ") << s);\n") + "}\n");
                yield name + "(" + offset + ", " + (type.equals(Type.F16) ? halfToBits(value) : asInt(value, type)) + ");";
            }
            case 4 -> storeWord(m, scaled(offset, 4), toWord(value, type));
            case 8 -> {
                var name = "tc_store64_" + m.name;
                helpers.putIfAbsent(name, "fn " + name + "(o: u32, v: i64) {\n  " + storeWord(m, "o >> 2u", "i32(v)") + "\n  " + storeWord(m, "(o >> 2u) + 1u", "i32(v >> 32u)") + "\n}\n");
                yield name + "(" + offset + ", " + value + ");";
            }
            default -> throw new EmitException("TC-E4001", "memory access of type " + type.text() + " is not supported on WebGPU");
        };
    }

    private static String storeWord(Memory m, String index, String word) {
        return m.storage == Storage.ATOMIC_WORDS ? "atomicStore(&" + m.name + "[" + index + "], " + word + ");" : m.name + "[" + index + "] = " + word + ";";
    }

    private static String toWord(String value, Type type) {
        return type.equals(Type.F32) ? "bitcast<i32>(" + value + ")" : value;
    }

    private static String asInt(String value, Type type) {
        return type.equals(Type.I1) ? "select(0i, 1i, " + value + ")" : value;
    }

    private String halfFromBits(String bits) {
        half = true;
        return "f16(unpack2x16float(bitcast<u32>(" + bits + ")).x)";
    }

    private static String halfToBits(String value) {
        return "extractBits(bitcast<i32>(pack2x16float(vec2<f32>(f32(" + value + "), 0.0f))), 0u, 16u)";
    }

    // ---------------------------------------------------------------- statements

    private void statements(List<S.Stmt> body, Set<String> fallthrough, int depth) {
        for (int i = 0; i < body.size(); i++) {
            var s = body.get(i);
            var enclosing = current;
            current = s;
            statement(s, i == body.size() - 1 ? fallthrough : Set.of(), depth);
            current = enclosing;
            if (leaves(s)) {
                return; // WGSL rejects statements after a jump
            }
        }
    }

    private static boolean leaves(S.Stmt s) {
        return s instanceof S.Break || s instanceof S.Continue || s instanceof S.Return || s instanceof S.Unreachable;
    }

    private void statement(S.Stmt stmt, Set<String> fallthrough, int depth) {
        switch (stmt) {
            case S.Assign a -> line(depth, assignment(a) + ";" + comment(a.loc()));
            case S.Effect(var op, var loc) -> effect(op, loc, depth);
            case S.ZeroFill(var alloca, var loc) -> {
                var m = memories.get(alloca);
                line(depth, "for (var tc_z = 0u; tc_z < " + length(m) + "u; tc_z++) { " + m.name + "[tc_z] = " + (m.storage == Storage.ELEMENTS ? typeName(m.type) + "()" : "0i") + "; }" + comment(loc));
            }
            case S.If(var c, var t, var e) -> {
                if (t.isEmpty() && e.isEmpty()) {
                    return;
                }
                line(depth, "if (" + (t.isEmpty() ? "!" + expr(c) : bare(expr(c))) + ") {");
                statements(t.isEmpty() ? e : t, fallthrough, depth + 1);
                if (!t.isEmpty() && !e.isEmpty()) {
                    line(depth, "} else {");
                    statements(e, fallthrough, depth + 1);
                }
                line(depth, "}");
            }
            case S.Labelled(var label, var b) -> {
                var inner = new HashSet<>(fallthrough);
                inner.add(label);
                if (!wrapped.contains(label)) {
                    frames.push(new LabelFrame(label));
                    statements(b, inner, depth);
                    frames.pop();
                    return;
                }
                var frame = new SwitchFrame(inner, new ArrayList<>());
                frames.push(frame);
                line(depth, "switch (0i) {");
                line(depth, "default: {");
                statements(b, inner, depth + 1);
                line(depth, "}");
                line(depth, "}");
                frames.pop();
                repeatFlagged(frame.flagged(), depth);
            }
            case S.Loop(var label, var b, var unroll) -> loop(label, b, fallthrough, depth);
            case S.Break(var label) -> line(depth, jump(label, true));
            case S.Continue(var label) -> line(depth, jump(label, false));
            case S.Switch(var selector, var cases, var d) -> {
                var frame = new SwitchFrame(fallthrough, new ArrayList<>());
                frames.push(frame);
                line(depth, "switch (" + bare(expr(selector)) + ") {");
                for (var c : cases) {
                    line(depth, "case " + integer(c.key(), selector.type()) + ": {");
                    statements(c.body(), fallthrough, depth + 1);
                    line(depth, "}");
                }
                line(depth, "default: {");
                statements(d, fallthrough, depth + 1);
                line(depth, "}");
                line(depth, "}");
                frames.pop();
                repeatFlagged(frame.flagged(), depth);
            }
            case S.Return r -> line(depth, "return;");
            case S.Unreachable u -> line(depth, "return;");
        }
    }

    private String assignment(S.Assign a) {
        return names.get(a.target()) + " = " + (a.target().type() instanceof Type.PointerType ? offset(a.value()) : bare(expr(a.value())));
    }

    private void loop(String label, List<S.Stmt> body, Set<String> fallthrough, int depth) {
        var latch = latch(label, body);
        var inner = latch.isEmpty() ? body : body.subList(0, body.size() - latch.size());
        // `{ block L { ... break L; ... } i = i + step; }`: leaving the block is `continue`, and the rest is `continuing`.
        var continueTargets = latch.isEmpty() ? Set.<String>of() : Set.of(((S.Labelled) inner.get(inner.size() - 1)).label());
        var frame = new LoopFrame(label, fallthrough, continueTargets, new ArrayList<>());
        frames.push(frame);
        line(depth, "loop {");
        statements(inner, Set.of(), depth + 1);
        if (!latch.isEmpty()) {
            line(depth + 1, "continuing {");
            for (var s : latch) {
                line(depth + 2, assignment((S.Assign) s) + ";");
            }
            line(depth + 1, "}");
        }
        line(depth, "}");
        frames.pop();
        repeatFlagged(frame.flagged(), depth);
    }

    private static List<S.Stmt> latch(String loop, List<S.Stmt> body) {
        int k = body.size();
        while (k > 0 && body.get(k - 1) instanceof S.Assign) {
            k--;
        }
        var continues = new boolean[1];
        forEach(body, s -> continues[0] |= s instanceof S.Continue(var label) && label.equals(loop));
        return k == 0 || !(body.get(k - 1) instanceof S.Labelled) || continues[0] ? List.of() : body.subList(k, body.size());
    }

    private String jump(String label, boolean isBreak) {
        var structured = structuredJump(label, isBreak);
        if (structured != null) {
            return structured;
        }
        var flagged = new FlagJump(++flagJumps, label, isBreak);
        return flagBreak(flagged) ? jumpFlag + " = " + flagged.id() + "i; break;" : "// emitted again with its block wrapped";
    }

    /** The jump as a plain {@code break} or {@code continue}, or null. */
    private String structuredJump(String label, boolean isBreak) {
        for (var frame : frames) {
            if (isBreak && (frame instanceof LoopFrame(var l, var targets, var c, var f) && targets.contains(label) || frame instanceof SwitchFrame(var t, var g) && t.contains(label))) {
                return "break;";
            }
            if (!(frame instanceof LabelFrame)) {
                break; // break leaves only the innermost loop or switch
            }
        }
        for (var frame : frames) {
            if (frame instanceof LoopFrame(var l, var targets, var continueTargets, var f)) {
                return (isBreak ? continueTargets.contains(label) : l.equals(label)) ? "continue;" : null;
            }
        }
        return null;
    }

    private boolean flagBreak(FlagJump jump) {
        for (var frame : frames) {
            switch (frame) {
                case LabelFrame(var l) -> {
                    if (l.equals(jump.label())) {
                        toWrap.add(l);
                        return false;
                    }
                }
                case LoopFrame loop -> {
                    return loop.flagged().add(jump);
                }
                case SwitchFrame s -> {
                    return s.flagged().add(jump);
                }
            }
        }
        toWrap.add(jump.label());
        return false;
    }

    private void repeatFlagged(List<FlagJump> flagged, int depth) {
        for (var jump : flagged) {
            var structured = structuredJump(jump.label(), jump.isBreak());
            if (structured != null || flagBreak(jump)) {
                line(depth, "if (" + jumpFlag + " == " + jump.id() + "i) {");
                if (structured != null) {
                    line(depth + 1, jumpFlag + " = 0i;");
                }
                line(depth + 1, structured != null ? structured : "break;");
                line(depth, "}");
            }
        }
    }

    private void effect(S.Op op, Loc loc, int depth) {
        var ops = op.operands();
        switch (op.inst().opcode()) {
            case Opcode.Store s -> store(ops.get(0), ops.get(1)).forEach(l -> line(depth, l + comment(loc)));
            case Opcode.Intrinsic(var name) when name.equals("tornado.printf") -> line(depth, "// Debug.printf: not supported on this target" + comment(loc));
            case Opcode.Intrinsic(var name) when name.equals("tornado.barrier.local") -> line(depth, "workgroupBarrier();" + comment(loc));
            case Opcode.Intrinsic(var name) when name.equals("tornado.barrier.global") -> line(depth, "storageBarrier();" + comment(loc));
            case Opcode.Intrinsic(var name) when name.equals("tornado.sched_barrier") -> {
                // a hint for other compilers' schedulers
            }
            default -> line(depth, "_ = " + bare(expr(op)) + ";" + comment(loc));
        }
    }

    private String comment(Loc loc) {
        return lineComments && loc.isKnown() && loc.line() >= 0 ? "  // " + loc.file() + ":" + loc.line() : "";
    }

    private void line(int depth, String text) {
        out.append("  ".repeat(depth)).append(text).append('\n');
        origins.add(current);
    }

    // ---------------------------------------------------------------- expressions

    /** Every compound expression is in parentheses: WGSL does not let some operators mix without them. */
    private String expr(S.Expr e) {
        return switch (e) {
            case S.VarRef(var v) -> v.type() instanceof Type.PointerType ? offset(e) : names.get(v);
            case S.Const(var inst) -> constant(inst);
            case S.AllocaRef a -> offset(a);
            case S.ElementAddress a -> offset(a);
            case S.Op(var inst, var ops) -> inst.type() instanceof Type.PointerType ? offset(e) : op(inst, ops);
        };
    }

    /** {@code text} without the parentheses around all of it. */
    private static String bare(String text) {
        if (!text.startsWith("(") || !text.endsWith(")")) {
            return text;
        }
        int depth = 0;
        for (int i = 0; i < text.length() - 1; i++) {
            depth += text.charAt(i) == '(' ? 1 : text.charAt(i) == ')' ? -1 : 0;
            if (depth == 0) {
                return text;
            }
        }
        return text.substring(1, text.length() - 1);
    }

    private String op(Inst inst, List<S.Expr> ops) {
        return switch (inst.opcode()) {
            case Opcode.Binary(var op) -> binary(op, inst.type(), ops.get(0), ops.get(1));
            case Opcode.Unary(var op) -> switch (op) {
                case NEG -> narrow("(" + integer(0, inst.type()) + " - " + expr(ops.get(0)) + ")", inst.type()); // -MIN_VALUE wraps
                case FNEG -> "(-" + expr(ops.get(0)) + ")";
                case NOT -> (inst.type().equals(Type.I1) ? "(!" : "(~") + expr(ops.get(0)) + ")";
            };
            case Opcode.ICmp(var p) -> {
                var symbol = switch (p) {
                    case EQ -> "==";
                    case NE -> "!=";
                    case SLT, ULT -> "<";
                    case SLE, ULE -> "<=";
                    case SGT, UGT -> ">";
                    case SGE, UGE -> ">=";
                };
                boolean unsigned = switch (p) {
                    case ULT, ULE, UGT, UGE -> true;
                    default -> false;
                };
                var type = ops.get(0).type();
                yield "(" + (unsigned ? toUnsigned(expr(ops.get(0)), type) : expr(ops.get(0))) + " " + symbol + " " + (unsigned ? toUnsigned(expr(ops.get(1)), type) : expr(ops.get(1))) + ")";
            }
            case Opcode.FCmp(var p) -> compare(p, ops.get(0), ops.get(1));
            case Opcode.Select s -> "select(" + bare(expr(ops.get(2))) + ", " + bare(expr(ops.get(1))) + ", " + bare(expr(ops.get(0))) + ")";
            case Opcode.Convert(var op) -> convert(op, ops.get(0), inst.type());
            case Opcode.Load l -> load(ops.get(0), inst.type());
            case Opcode.Intrinsic(var name) -> intrinsic(name, inst, ops);
            default -> throw new EmitException("TC-E4001", "'" + inst.opcode().mnemonic() + "' is not supported on WebGPU");
        };
    }

    private String binary(BinaryOp op, Type type, S.Expr left, S.Expr right) {
        var a = expr(left);
        var b = expr(right);
        if ((op == BinaryOp.DIV || op == BinaryOp.REM) && right instanceof S.Const(var c) && c.opcode() instanceof Opcode.ConstInt(var v) && v == 0) {
            return integer(0, type); // Java throws; WGSL refuses the shader
        }
        var wide = type.equals(Type.I64);
        if (wide && (op == BinaryOp.DIV || op == BinaryOp.REM)) {
            // Not the operators: wgpu's Metal back end prints 64-bit division as a call Metal finds ambiguous.
            helper("tc_div64");
            helper("tc_rem64");
            return (op == BinaryOp.DIV ? "tc_div64(" : "tc_rem64(") + bare(a) + ", " + bare(b) + ")";
        }
        return switch (op) {
            case ADD, SUB, MUL, DIV, REM -> {
                var symbol = op == BinaryOp.ADD ? "+" : op == BinaryOp.SUB ? "-" : op == BinaryOp.MUL ? "*" : op == BinaryOp.DIV ? "/" : "%";
                yield narrow("(" + a + " " + symbol + " " + b + ")", type);
            }
            case FADD -> "(" + a + " + " + b + ")";
            case FSUB -> "(" + a + " - " + b + ")";
            case FMUL -> "(" + a + " * " + b + ")";
            case FDIV -> "(" + a + " / " + b + ")";
            case FREM -> "(" + a + " % " + b + ")";
            case AND -> "(" + a + (type.equals(Type.I1) ? " && " : " & ") + b + ")";
            case OR -> "(" + a + (type.equals(Type.I1) ? " || " : " | ") + b + ")";
            case XOR -> "(" + a + (type.equals(Type.I1) ? " != " : " ^ ") + b + ")";
            case SHL -> narrow("(" + a + " << " + shiftCount(right, wide) + ")", type);
            case SHR -> "(" + a + " >> " + shiftCount(right, wide) + ")";
            case USHR -> narrow((wide ? "bitcast<i64>(" : "bitcast<i32>(") + toUnsigned(a, type) + " >> " + shiftCount(right, wide) + ")", type);
        };
    }

    /** Java masks the shift count to the operand width; WGSL takes it as a {@code u32}. */
    private String shiftCount(S.Expr count, boolean wide) {
        int mask = wide ? 63 : 31;
        if (count instanceof S.Const(var c) && c.opcode() instanceof Opcode.ConstInt(var v)) {
            return (v & mask) + "u";
        }
        return "(u32(" + expr(count) + ") & " + mask + "u)";
    }

    /** An {@code i32} result wrapped to the narrower {@code type} it stands for. */
    private static String narrow(String value, Type type) {
        return type.equals(Type.I8) ? "extractBits(" + value + ", 0u, 8u)" : type.equals(Type.I16) ? "extractBits(" + value + ", 0u, 16u)" : value;
    }

    private static String toUnsigned(String value, Type type) {
        return (type.equals(Type.I64) ? "bitcast<u64>(" : "bitcast<u32>(") + value + ")";
    }

    /** Comparisons that hold for NaN test for it by its bits, since the shader's compiler may assume there is none. */
    private String compare(FloatPredicate p, S.Expr left, S.Expr right) {
        var a = expr(left);
        var b = expr(right);
        boolean same = a.equals(b);
        var nan = same ? isNaN(a, left.type()) : "(" + isNaN(a, left.type()) + " || " + isNaN(b, right.type()) + ")";
        return switch (p) {
            case OEQ -> same ? "(!" + nan + ")" : "(" + a + " == " + b + ")";
            case OLE -> same ? "(!" + nan + ")" : "(" + a + " <= " + b + ")";
            case OGE -> same ? "(!" + nan + ")" : "(" + a + " >= " + b + ")";
            case OLT -> "(" + a + " < " + b + ")";
            case OGT -> "(" + a + " > " + b + ")";
            case ONE -> "((" + a + " < " + b + ") || (" + a + " > " + b + "))";
            case UNE -> same ? nan : "(" + nan + " || (" + a + " != " + b + "))";
            case UEQ -> "(" + nan + " || (" + a + " == " + b + "))";
            case ULT -> "(" + nan + " || (" + a + " < " + b + "))";
            case ULE -> "(" + nan + " || (" + a + " <= " + b + "))";
            case UGT -> "(" + nan + " || (" + a + " > " + b + "))";
            case UGE -> "(" + nan + " || (" + a + " >= " + b + "))";
            case ORD -> "(!" + nan + ")";
            case UNO -> nan;
        };
    }

    private String isNaN(String value, Type type) {
        helper("tc_isnan");
        return "tc_isnan(" + (type.equals(Type.F32) ? value : "f32(" + value + ")") + ")";
    }

    private String convert(Opcode.ConvertOp op, S.Expr value, Type to) {
        var from = value.type();
        var v = expr(value);
        return switch (op) {
            case SEXT, ZEXT -> {
                if (from.equals(Type.I1)) {
                    yield to.equals(Type.I64) ? "select(0li, 1li, " + v + ")" : "select(0i, 1i, " + v + ")";
                }
                if (op == Opcode.ConvertOp.ZEXT) {
                    v = from.equals(Type.I8) ? "(" + v + " & 255i)" : from.equals(Type.I16) ? "(" + v + " & 65535i)" : "bitcast<u32>(" + v + ")";
                }
                yield to.equals(Type.I64) ? "i64(" + bare(v) + ")" : v;
            }
            case TRUNC -> to.equals(Type.I1) ? "(" + v + " != " + integer(0, from) + ")" : narrow(from.equals(Type.I64) ? "i32(" + bare(v) + ")" : v, to);
            case F2I_SAT -> {
                var name = to.equals(Type.I64) ? "tc_f2l" : "tc_f2i";
                helper("tc_isnan");
                helper(name);
                yield narrow(name + "(" + (from.equals(Type.F32) ? bare(v) : "f32(" + bare(v) + ")") + ")", to);
            }
            case I2F, FEXT, FTRUNC -> typeName(to) + "(" + (from.equals(Type.I1) ? "select(0i, 1i, " + v + ")" : bare(v)) + ")";
            case BITCAST -> {
                if (from.equals(Type.F16) && to.isInteger()) {
                    yield halfToBits(v);
                }
                if (to.equals(Type.F16)) {
                    yield halfFromBits(v);
                }
                yield from.equals(to) ? v : "bitcast<" + typeName(to) + ">(" + bare(v) + ")";
            }
        };
    }

    private String constant(Inst inst) {
        return switch (inst.opcode()) {
            case Opcode.ConstInt(var value) -> integer(value, inst.type());
            case Opcode.ConstFloat(var value) -> floating(value, inst.type());
            default -> throw new EmitException("TC-E4001", "not a constant");
        };
    }

    private static String integer(long value, Type type) {
        if (type.equals(Type.I1)) {
            return value != 0 ? "true" : "false";
        }
        if (type.equals(Type.I64)) {
            return value == Long.MIN_VALUE ? "(-9223372036854775807li - 1li)" : value < 0 ? "(" + value + "li)" : value + "li";
        }
        int narrow = type.equals(Type.I8) ? (byte) value : type.equals(Type.I16) ? (short) value : (int) value;
        return narrow == Integer.MIN_VALUE ? "(-2147483647i - 1i)" : narrow < 0 ? "(" + narrow + "i)" : narrow + "i";
    }

    private String floating(double value, Type type) {
        float f = (float) value;
        String text;
        if (Float.isNaN(f) || Float.isInfinite(f) || f != 0 && Math.abs(f) < Float.MIN_NORMAL) {
            // WGSL has no literals for these and refuses constant expressions that give them.
            helper("tc_bits");
            text = "tc_bits(0x" + Integer.toHexString(Float.floatToRawIntBits(f)) + "u)";
        } else {
            text = (Float.floatToRawIntBits(f) < 0 ? "(" + f + "f)" : f + "f").replace('E', 'e');
        }
        if (type.equals(Type.F16)) {
            half = true;
            if (Math.abs(f) >= 65520f) {
                helper("tc_bits");
                return "f16(tc_bits(0x" + Integer.toHexString(Float.floatToRawIntBits(f)) + "u))";
            }
            return "f16(" + bare(text) + ")";
        }
        return text;
    }

    private static final Map<String, String> UNARY_MATH = Map.ofEntries(Map.entry("sqrt", "sqrt"), Map.entry("rsqrt", "inverseSqrt"), Map.entry("exp", "exp"), Map.entry("log", "log"), Map.entry("sin", "sin"),
            Map.entry("cos", "cos"), Map.entry("tan", "tan"), Map.entry("floor", "floor"), Map.entry("ceil", "ceil"), Map.entry("rint", "round"), Map.entry("atan", "atan"), Map.entry("asin", "asin"),
            Map.entry("acos", "acos"), Map.entry("sinh", "sinh"), Map.entry("cosh", "cosh"), Map.entry("asinh", "asinh"), Map.entry("acosh", "acosh"), Map.entry("atanh", "atanh"));

    private String math(String name, Inst inst, List<S.Expr> ops) {
        var type = inst.type();
        var a = bare(expr(ops.get(0)));
        if (type.isInteger()) {
            return switch (name) {
                case "min", "max" -> name + "(" + a + ", " + bare(expr(ops.get(1))) + ")";
                case "abs" -> "abs(" + a + ")"; // abs(MIN_VALUE) is MIN_VALUE, as in Java
                default -> throw unknown("math." + name, type);
            };
        }
        boolean f16 = type.equals(Type.F16);
        if (UNARY_MATH.containsKey(name)) {
            return UNARY_MATH.get(name) + "(" + a + ")";
        }
        return switch (name) {
            case "abs" -> "abs(" + a + ")";
            case "toRadians" -> "((" + a + ") * 0.017453292519943295f)";
            case "log10" -> f16 ? "(log(" + a + ") * 0.4342944819032518h)" : "(log(" + a + ") * 0.4342944819032518f)";
            case "atan2" -> "atan2(" + a + ", " + bare(expr(ops.get(1))) + ")";
            case "fma" -> "fma(" + a + ", " + bare(expr(ops.get(1))) + ", " + bare(expr(ops.get(2))) + ")";
            case "min", "max" -> {
                helper("tc_isnan");
                helper("tc_f" + name);
                yield "tc_f" + name + "(" + a + ", " + bare(expr(ops.get(1))) + ")";
            }
            case "pow" -> {
                helper("tc_pow");
                yield "tc_pow(" + a + ", " + bare(expr(ops.get(1))) + ")";
            }
            case "tanh", "cbrt", "sinpi" -> {
                helper("tc_" + name);
                yield f16 ? "f16(tc_" + name + "(f32(" + a + ")))" : "tc_" + name + "(" + a + ")";
            }
            case "cospi" -> {
                helper("tc_sinpi");
                // cos(pi x) = sin(pi (1/2 - |x|)); reduced first, so that the subtraction is exact enough
                yield f16 ? "f16(tc_sinpi(0.5f - abs(f32(" + a + "))))" : "tc_sinpi(0.5f - abs(" + a + "))";
            }
            default -> throw unknown("math." + name, type);
        };
    }

    private static EmitException unknown(String intrinsic, Type type) {
        return new EmitException("TC-E4002", "no WEBGPU spelling for intrinsic " + intrinsic + " on " + type.text());
    }

    private String builtin(String name, String wgsl) {
        builtins.add("@builtin(" + wgsl + ") " + name + ": vec3<u32>");
        return name;
    }

    private String intrinsic(String name, Inst inst, List<S.Expr> ops) {
        if (name.startsWith("math.")) {
            return math(name.substring("math.".length()), inst, ops);
        }
        if (name.startsWith("tornado.atomic.")) {
            return atomic(name.substring("tornado.atomic.".length()), ops);
        }
        if (name.startsWith("tornado.atomic_int.")) {
            atomicsRegion = true;
            var counter = "&tc_atomics[" + expr(ops.get(0)) + "]";
            var by = ops.size() > 1 ? expr(ops.get(1)) : "";
            return switch (name.substring("tornado.atomic_int.".length())) {
                case "add_get" -> "(atomicAdd(" + counter + ", " + by + ") + " + by + ")";
                case "get_add" -> "atomicAdd(" + counter + ", " + by + ")";
                case "sub_get" -> "(atomicSub(" + counter + ", " + by + ") - " + by + ")";
                case "get_sub" -> "atomicSub(" + counter + ", " + by + ")";
                case "get" -> "atomicLoad(" + counter + ")";
                case "set" -> "atomicExchange(" + counter + ", " + by + ")";
                default -> throw unknown(name, inst.type());
            };
        }
        return switch (name) {
            case "tornado.thread_id.global" -> {
                int d = inst.immediates().requireInt("dim");
                yield "i32(" + builtin("tc_thread", "global_invocation_id") + "[" + d + "] + " + word(THREAD_OFFSET + d) + ")";
            }
            case "tornado.thread_id.local" -> "i32(" + builtin("tc_local_thread", "local_invocation_id") + "[" + inst.immediates().requireInt("dim") + "])";
            case "tornado.group_id" -> {
                int d = inst.immediates().requireInt("dim");
                yield "i32(" + builtin("tc_group", "workgroup_id") + "[" + d + "] + " + word(GROUP_OFFSET + d) + ")";
            }
            case "tornado.group_size.local" -> "i32(tc_local_" + "xyz".charAt(inst.immediates().requireInt("dim")) + ")";
            case "tornado.global_size" -> "i32(" + word(GLOBAL_SIZE + inst.immediates().requireInt("dim")) + ")";
            case "tornado.group_count" -> "i32(" + word(GROUP_COUNT + inst.immediates().requireInt("dim")) + ")";
            case "tornado.vector.make" -> typeName(inst.type()) + "(" + String.join(", ", ops.stream().map(o -> bare(expr(o))).toList()) + ")";
            case "tornado.vector.lane" -> expr(ops.get(0)) + "[" + inst.immediates().requireInt("lane") + "]";
            case "tornado.vector.insert" -> {
                int lane = inst.immediates().requireInt("lane");
                var lanes = new ArrayList<String>();
                for (int i = 0; i < ((Type.VectorType) inst.type()).length(); i++) {
                    lanes.add(i == lane ? bare(expr(ops.get(1))) : expr(ops.get(0)) + "[" + i + "]");
                }
                yield typeName(inst.type()) + "(" + String.join(", ", lanes) + ")";
            }
            case "tornado.local.load_float4" -> {
                var m = requireMemory(ops.get(0));
                var at = plus(offset(ops.get(0)), unsigned(ops.get(1), 4));
                yield "vec4<f32>(" + loadAt(m, at, Type.F32) + ", " + loadAt(m, plus(at, 4), Type.F32) + ", " + loadAt(m, plus(at, 8), Type.F32) + ", " + loadAt(m, plus(at, 12), Type.F32) + ")";
            }
            case "tornado.dp4a" -> dot(loadAt(requireMemory(ops.get(0)), plus(offset(ops.get(0)), unsigned(ops.get(1), 1)), Type.I32),
                    loadAt(requireMemory(ops.get(2)), plus(offset(ops.get(2)), unsigned(ops.get(3), 1)), Type.I32), expr(ops.get(4)));
            case "tornado.dp4a.packed" -> dot(expr(ops.get(0)), expr(ops.get(1)), expr(ops.get(2)));
            case "tornado.simd.sum" -> "subgroupAdd(" + expr(ops.get(0)) + ")";
            case "tornado.simd.shuffle_down" -> "subgroupShuffleDown(" + expr(ops.get(0)) + ", " + unsigned(ops.get(1), 1) + ")";
            case "tornado.simd.shuffle" -> "subgroupShuffle(" + expr(ops.get(0)) + ", " + unsigned(ops.get(1), 1) + ")";
            case "tornado.simd.broadcast_first" -> "subgroupBroadcastFirst(" + expr(ops.get(0)) + ")";
            case "tornado.simd.any" -> asInt("subgroupAny(" + truth(ops.get(0)) + ")", Type.I1);
            case "tornado.simd.all" -> asInt("subgroupAll(" + truth(ops.get(0)) + ")", Type.I1);
            case "tornado.simd.ballot" -> "bitcast<i32>(subgroupBallot(" + truth(ops.get(0)) + ").x)";
            default -> throw unknown(name, inst.type());
        };
    }

    private String truth(S.Expr value) {
        return value.type().equals(Type.I1) ? expr(value) : "(" + expr(value) + " != 0i)";
    }

    private static String dot(String a, String b, String accumulator) {
        return "(dot4I8Packed(bitcast<u32>(" + a + "), bitcast<u32>(" + b + ")) + " + accumulator + ")";
    }

    /** An atomic update; its value is what was there before. */
    private String atomic(String operation, List<S.Expr> ops) {
        var m = requireMemory(ops.get(0));
        var type = ops.get(ops.size() - 1).type();
        var value = bare(expr(ops.get(1)));
        if (type.equals(Type.I32)) {
            var at = index(ops.get(0), 4);
            var word = "&" + m.name + "[" + at + "]";
            return switch (operation) {
                case "add" -> "atomicAdd(" + word + ", " + value + ")";
                case "exchange" -> "atomicExchange(" + word + ", " + value + ")";
                case "min" -> "atomicMin(" + word + ", " + value + ")";
                case "max" -> "atomicMax(" + word + ", " + value + ")";
                case "cas" -> {
                    var name = "tc_cas_" + m.name;
                    // The weak exchange may fail for no reason: try again while the old value is the expected one.
                    helpers.putIfAbsent(name, "fn " + name + "(i: u32, expected: i32, v: i32) -> i32 {\n  var old = expected;\n  loop {\n    let r = atomicCompareExchangeWeak(&" + m.name
                            + "[i], expected, v);\n    old = r.old_value;\n    if (r.exchanged || old != expected) { break; }\n  }\n  return old;\n}\n");
                    yield name + "(" + at + ", " + value + ", " + bare(expr(ops.get(2))) + ")";
                }
                default -> throw unknown("tornado.atomic." + operation, type);
            };
        }
        if (operation.equals("add") && type.equals(Type.F32)) {
            var name = "tc_add_f32_" + m.name;
            helpers.putIfAbsent(name, "fn " + name + "(i: u32, v: f32) -> f32 {\n  var old = atomicLoad(&" + m.name + "[i]);\n  loop {\n    let r = atomicCompareExchangeWeak(&" + m.name
                    + "[i], old, bitcast<i32>(bitcast<f32>(old) + v));\n    if (r.exchanged) { break; }\n    old = r.old_value;\n  }\n  return bitcast<f32>(old);\n}\n");
            return name + "(" + index(ops.get(0), 4) + ", " + value + ")";
        }
        if (operation.equals("add") && type.equals(Type.I64)) {
            // The low words' carry goes to the high word: the sum is exact, though a thread that reads between the two updates can see one without the other.
            var name = "tc_add_i64_" + m.name;
            helpers.putIfAbsent(name, "fn " + name + "(o: u32, v: i64) -> i64 {\n  let i = o >> 2u;\n  let low = bitcast<u32>(atomicAdd(&" + m.name
                    + "[i], i32(v)));\n  let carry = select(0i, 1i, low + bitcast<u32>(i32(v)) < low);\n  let high = atomicAdd(&" + m.name + "[i + 1u], i32(v >> 32u) + carry);\n  return "
                    + join("low", "high") + ";\n}\n");
            return name + "(" + offset(ops.get(0)) + ", " + value + ")";
        }
        throw unknown("tornado.atomic." + operation, type);
    }

    // ---------------------------------------------------------------- helpers

    private void helper(String name) {
        helpers.putIfAbsent(name, HELPERS.get(name));
    }

    private static final Map<String, String> HELPERS = Map.ofEntries( //
            Map.entry("tc_isnan", "fn tc_isnan(x: f32) -> bool {\n  return (bitcast<u32>(x) & 0x7fffffffu) > 0x7f800000u;\n}\n"), //
            // through a variable: a constant expression may not give NaN or infinity
            Map.entry("tc_bits", "fn tc_bits(b: u32) -> f32 {\n  var bits = b;\n  return bitcast<f32>(bits);\n}\n"), //
            Map.entry("tc_f2i", """
                    fn tc_f2i(x: f32) -> i32 {
                      if (tc_isnan(x)) { return 0i; }
                      if (x >= 2147483648.0f) { return 2147483647i; }
                      if (x <= -2147483648.0f) { return -2147483647i - 1i; }
                      return i32(x);
                    }
                    """), //
            Map.entry("tc_f2l", """
                    fn tc_f2l(x: f32) -> i64 {
                      if (tc_isnan(x)) { return 0li; }
                      if (x >= 9223372036854775808.0f) { return 9223372036854775807li; }
                      if (x <= -9223372036854775808.0f) { return -9223372036854775807li - 1li; }
                      return i64(x);
                    }
                    """), //
            // Java: NaN if either is NaN, and -0 is less than +0
            Map.entry("tc_fmin", """
                    fn tc_fmin(a: f32, b: f32) -> f32 {
                      if (tc_isnan(a)) { return a; }
                      if (tc_isnan(b)) { return b; }
                      if (a == b) { return bitcast<f32>(bitcast<u32>(a) | bitcast<u32>(b)); }
                      return select(b, a, a < b);
                    }
                    """), //
            Map.entry("tc_fmax", """
                    fn tc_fmax(a: f32, b: f32) -> f32 {
                      if (tc_isnan(a)) { return a; }
                      if (tc_isnan(b)) { return b; }
                      if (a == b) { return bitcast<f32>(bitcast<u32>(a) & bitcast<u32>(b)); }
                      return select(b, a, a > b);
                    }
                    """), //
            // WGSL's pow is not defined for a negative base
            Map.entry("tc_pow", """
                    fn tc_pow(x: f32, y: f32) -> f32 {
                      if (y == 0.0f) { return 1.0f; }
                      if (x >= 0.0f || floor(y) != y) { return pow(x, y); }
                      let p = pow(-x, y);
                      return select(p, -p, abs(y) < 16777216.0f && (i32(y) & 1i) == 1i);
                    }
                    """), //
            // some implementations overflow for large arguments
            Map.entry("tc_tanh", "fn tc_tanh(x: f32) -> f32 {\n  return tanh(clamp(x, -20.0f, 20.0f));\n}\n"), //
            Map.entry("tc_cbrt", "fn tc_cbrt(x: f32) -> f32 {\n  if (x == 0.0f) { return x; }\n  let r = sign(x) * pow(abs(x), 0.33333334f);\n  return r - (r * r * r - x) / (3.0f * r * r);\n}\n"), //
            Map.entry("tc_sinpi", "fn tc_sinpi(x: f32) -> f32 {\n  return sin((x - 2.0f * round(x * 0.5f)) * 3.1415927f);\n}\n"), //
            // shift and subtract, from the dividend's highest set bit; most values take the 32-bit way out
            Map.entry("tc_div64", """
                    fn tc_div64(a: i64, b: i64) -> i64 {
                      if (b == 0li) { return 0li; }
                      let n = bitcast<u64>(select(a, 0li - a, a < 0li));
                      let d = bitcast<u64>(select(b, 0li - b, b < 0li));
                      let high = u32(n >> 32u);
                      var q = 0lu;
                      if (high == 0u && u32(d >> 32u) == 0u) {
                        q = u64(u32(n) / u32(d));
                      } else {
                        var r = 0lu;
                        for (var i = select(31i, 63i - i32(countLeadingZeros(high)), high != 0u); i >= 0i; i--) {
                          r = (r << 1u) | ((n >> u32(i)) & 1lu);
                          q = q << 1u;
                          if (r >= d) { r = r - d; q = q | 1lu; }
                        }
                      }
                      let s = bitcast<i64>(q);
                      return select(s, 0li - s, (a < 0li) != (b < 0li));
                    }
                    """), //
            Map.entry("tc_rem64", "fn tc_rem64(a: i64, b: i64) -> i64 {\n  return a - tc_div64(a, b) * b;\n}\n"));

    // ---------------------------------------------------------------- types

    private String typeName(Type type) {
        return switch (type) {
            case Type.IntType(var bits) -> bits == 1 ? "bool" : bits == 64 ? "i64" : "i32";
            case Type.FloatType f when f.equals(Type.F32) -> "f32";
            case Type.FloatType f when f.equals(Type.F16) -> {
                half = true;
                yield "f16";
            }
            case Type.VectorType(var element, var length) when length <= 4 -> "vec" + length + "<" + typeName(element) + ">";
            case Type.VectorType v -> throw new EmitException("TC-E4001", "WGSL vectors have at most 4 lanes (" + type.text() + ")");
            default -> throw new EmitException("TC-E4001", "type " + type.text() + " is not supported on WebGPU");
        };
    }

    private static Type scalar(Type type) {
        return type instanceof Type.VectorType(var element, var length) ? element : type;
    }

    /** The size the host gives a value of this type. */
    private static int size(Type type) {
        return switch (type) {
            case Type.IntType(var bits) -> Math.max(1, bits / 8);
            case Type.FloatType f -> f.bits() / 8;
            case Type.VectorType(var element, var length) -> size(element) * length;
            default -> throw new EmitException("TC-E4001", "type " + type.text() + " is not supported on WebGPU");
        };
    }

    private static Type tableElement(Inst inst) {
        var name = inst.immediates().requireString("elem");
        return switch (name) {
            case "i8" -> Type.I8;
            case "i16" -> Type.I16;
            case "i32" -> Type.I32;
            case "i64" -> Type.I64;
            case "f32" -> Type.F32;
            default -> throw new EmitException("TC-E4001", "a constant table of " + name + " is not supported on WebGPU");
        };
    }

    private String tableValues(Type element, String bits) {
        var values = new ArrayList<String>();
        for (var word : bits.isEmpty() ? new String[0] : bits.split(",")) {
            long raw = Long.parseLong(word);
            values.add(element.equals(Type.F32) ? floating(Float.intBitsToFloat((int) raw), element) : integer(raw, element));
        }
        return String.join(", ", values);
    }
}
