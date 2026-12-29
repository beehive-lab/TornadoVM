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
package uk.ac.manchester.tornado.tc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import uk.ac.manchester.tornado.tc.frontend.Frontend;
import uk.ac.manchester.tornado.tc.frontend.classfile.Bytecode;
import uk.ac.manchester.tornado.tc.frontend.classfile.ClassFile;
import uk.ac.manchester.tornado.tc.ir.target.TargetCaps;

/**
 * Kernels using Java value classes (JEP 401, a preview feature from Java 28): value objects are
 * split into their fields after inlining, so every backend compiles them to plain scalars. The
 * kernels are compiled from source here, with preview features on, so the test runs only on a JDK
 * that has value classes; TC itself never loads the classes.
 */
public class ValhallaKernelsTest {

    private static final String KERNELS = """
            package valhalla;

            import uk.ac.manchester.tornado.api.KernelContext;
            import uk.ac.manchester.tornado.api.annotations.Parallel;
            import uk.ac.manchester.tornado.api.types.HalfFloat;
            import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
            import uk.ac.manchester.tornado.api.types.arrays.IntArray;
            import uk.ac.manchester.tornado.api.types.vectors.Float4;

            public class Kernels {

                public value record Complex(float re, float im) {
                    Complex add(Complex o) {
                        return new Complex(re + o.re, im + o.im);
                    }

                    Complex mul(Complex o) {
                        return new Complex(re * o.re - im * o.im, re * o.im + im * o.re);
                    }

                    float abs2() {
                        return re * re + im * im;
                    }
                }

                public static value class Vec3 {
                    final float x, y, z;

                    Vec3(float x, float y, float z) {
                        this.x = x;
                        this.y = y;
                        this.z = z;
                    }

                    Vec3() {
                        this(1f, 2f, 3f);
                    }

                    Vec3 add(Vec3 o) {
                        return new Vec3(x + o.x, y + o.y, z + o.z);
                    }

                    Vec3 scale(float s) {
                        return new Vec3(x * s, y * s, z * s);
                    }

                    float dot(Vec3 o) {
                        return x * o.x + y * o.y + z * o.z;
                    }
                }

                public static value class Clamped {
                    final float v;

                    Clamped(float x) {
                        this.v = x < 0f ? 0f : x;
                    }
                }

                public static value class Chained {
                    final int a;
                    final int b;

                    Chained(int x) {
                        this.a = this.b = x;
                    }
                }

                // JEP 513 prologue: strict fields written before an explicit super() (early larval).
                public static value class Scaled {
                    final float v;
                    final float twice;

                    Scaled(float x) {
                        float t = x * 2f;
                        this.v = x;
                        this.twice = t;
                        super();
                    }
                }

                public value record Small(short s, byte b, char c, boolean z) {
                }

                public value record Particle(Float4 pos, HalfFloat mass) {
                    float weighted() {
                        return pos.getX() * mass.getFloat32();
                    }
                }

                public value record Ray(Vec3 origin, Vec3 dir) {
                    Vec3 at(float t) {
                        return origin.add(dir.scale(t));
                    }
                }

                public value record Link(float v, Link next) {
                }

                public record IdentityComplex(float re, float im) {
                }

                public abstract value static class Shape {
                    abstract float area();
                }

                public value static class Square extends Shape {
                    final float side;

                    Square(float side) {
                        this.side = side;
                    }

                    float area() {
                        return side * side;
                    }
                }

                public static void mandelbrot(IntArray out, int size, int maxIter) {
                    for (@Parallel int i = 0; i < size; i++) {
                        for (@Parallel int j = 0; j < size; j++) {
                            Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
                            Complex z = new Complex(0f, 0f);
                            int n = 0;
                            while (n < maxIter && z.abs2() <= 4f) {
                                z = z.mul(z).add(c);
                                n++;
                            }
                            out.set(i * size + j, n);
                        }
                    }
                }

                public static void nbody(FloatArray pos, FloatArray acc, int n) {
                    for (@Parallel int i = 0; i < n; i++) {
                        Vec3 p = new Vec3(pos.get(3 * i), pos.get(3 * i + 1), pos.get(3 * i + 2));
                        Vec3 a = new Vec3(0f, 0f, 0f);
                        for (int j = 0; j < n; j++) {
                            Vec3 d = new Vec3(pos.get(3 * j), pos.get(3 * j + 1), pos.get(3 * j + 2)).add(p.scale(-1f));
                            float r2 = d.dot(d) + 0.01f;
                            a = a.add(d.scale(1f / (r2 * (float) Math.sqrt(r2))));
                        }
                        acc.set(3 * i, a.x);
                        acc.set(3 * i + 1, a.y);
                        acc.set(3 * i + 2, a.z);
                    }
                }

                public static void delegation(FloatArray out) {
                    Vec3 v = new Vec3();
                    out.set(0, v.x + v.y + v.z);
                }

                public static void ternaryArgument(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        out.set(i, new Complex(in.get(i) > 0f ? in.get(i) : -in.get(i), 1f).re());
                    }
                }

                public static void ternaryField(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        out.set(i, new Clamped(in.get(i)).v);
                    }
                }

                public static void prologue(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Scaled s = new Scaled(in.get(i));
                        out.set(i, s.v + s.twice);
                    }
                }

                public static void chained(IntArray out) {
                    Chained c = new Chained(7);
                    out.set(0, c.a + c.b);
                }

                public static void small(IntArray in, IntArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        int x = in.get(i);
                        Small s = new Small((short) x, (byte) x, (char) x, (x & 1) == 1);
                        out.set(i, s.s() + s.b() + s.c() + (s.z() ? 1 : 0));
                    }
                }

                public static void equality(FloatArray a, FloatArray b, IntArray out) {
                    for (@Parallel int i = 0; i < a.getSize(); i++) {
                        Complex p = new Complex(a.get(i), 1f);
                        Complex q = new Complex(b.get(i), 1f);
                        out.set(i, (p == q ? 1 : 0) + (p != q ? 10 : 0));
                    }
                }

                public static void ternaryValue(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Complex z = in.get(i) > 0f ? new Complex(in.get(i), 2f) : new Complex(3f, in.get(i));
                        out.set(i, z.re() + z.im());
                    }
                }

                public static void fields(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Particle p = new Particle(new Float4(in.get(i), 1f, 2f, 3f), new HalfFloat(2f));
                        out.set(i, p.weighted());
                    }
                }

                public static void rays(FloatArray t, FloatArray out, int steps) {
                    for (@Parallel int i = 0; i < t.getSize(); i++) {
                        Ray r = new Ray(new Vec3(i, 0f, 0f), new Vec3(0f, 1f, 2f));
                        for (int k = 0; k < steps; k++) {
                            r = new Ray(r.at(t.get(i)), r.dir());
                        }
                        Ray same = new Ray(r.origin(), r.dir());
                        out.set(i, r.origin().x + r.origin().y + r.origin().z + (r == same ? 1f : 0f));
                    }
                }

                public static void selfContaining(FloatArray out) {
                    Link l = new Link(1f, null);
                    out.set(0, l.v());
                }

                public static void identityRecord(FloatArray out) {
                    IdentityComplex c = new IdentityComplex(1f, 2f);
                    out.set(0, c.re());
                }

                public static void sharedVector(FloatArray out) {
                    Float4 f = new Float4(1f, 2f, 3f, 4f);
                    Particle p = new Particle(f, new HalfFloat(1f));
                    f.setX(5f);
                    out.set(0, p.pos().getX());
                }

                static Object box(Complex c) {
                    return c;
                }

                public static void boxed(FloatArray out) {
                    Object o = box(new Complex(1f, 2f));
                    out.set(0, 1f);
                }

                public static void superclass(FloatArray out) {
                    Square s = new Square(2f);
                    out.set(0, s.area());
                }

                public value record Holder(Float4 v, float s) {
                }

                public value record Half(HalfFloat h) {
                }

                public value record Wrapped(Holder holder) {
                }

                // == on value objects holding an identity object (Float4, HalfFloat): Java compares that
                // field by identity, so two objects built alike are not ==; refused.
                public static void eqVector(KernelContext ctx, IntArray in, IntArray out) {
                    int i = ctx.globalIdx;
                    if (i < in.getSize()) {
                        Holder a = new Holder(new Float4(in.get(i), 1f, 2f, 3f), 1f);
                        Holder b = new Holder(new Float4(in.get(i), 1f, 2f, 3f), 1f);
                        out.set(i, a == b ? 1 : 0);
                    }
                }

                public static void eqHalf(KernelContext ctx, IntArray in, IntArray out) {
                    int i = ctx.globalIdx;
                    if (i < in.getSize()) {
                        Half a = new Half(new HalfFloat((float) in.get(i)));
                        Half b = new Half(new HalfFloat((float) in.get(i)));
                        out.set(i, a == b ? 1 : 0);
                    }
                }

                public static void eqNestedVector(IntArray in, IntArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Wrapped a = new Wrapped(new Holder(new Float4(in.get(i), 1f, 2f, 3f), 1f));
                        Wrapped b = new Wrapped(new Holder(new Float4(in.get(i), 1f, 2f, 3f), 1f));
                        out.set(i, a == b ? 1 : 0);
                    }
                }

                // A vector read from a value object and changed in a loop or after ?: : Java changes the
                // object's vector too; refused.
                public static void loopChangesHeldVector(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Holder h = new Holder(new Float4(in.get(i), 0f, 0f, 0f), 1f);
                        Float4 f = h.v();
                        for (int k = 0; k < 4; k++) {
                            f.setX(f.getX() + 1f);
                        }
                        out.set(i, h.v().getX());
                    }
                }

                public static void ternaryChangesHeldVector(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Holder a = new Holder(new Float4(in.get(i), 0f, 0f, 0f), 1f);
                        Holder b = new Holder(new Float4(0f, in.get(i), 0f, 0f), 2f);
                        Float4 f = in.get(i) > 0f ? a.v() : b.v();
                        f.setX(100f);
                        out.set(i, a.v().getX() + b.v().getX());
                    }
                }

                static Float4 pick(Float4 a, Float4 b, boolean first) {
                    return first ? a : b;
                }

                public static void helperReturnsHeldVector(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Holder h = new Holder(new Float4(in.get(i), 0f, 0f, 0f), 1f);
                        Float4 f = pick(h.v(), new Float4(0f, 0f, 0f, 0f), in.get(i) > 0f);
                        f.setX(100f);
                        out.set(i, h.v().getX());
                    }
                }

                // A vector of the kernel's own changed in a loop next to a value object: allowed, and the
                // value object stays one.
                public static void vectorBesideValueObject(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Holder h = new Holder(new Float4(in.get(i), 0f, 0f, 0f), 1f);
                        Float4 g = new Float4(0f, 0f, 0f, 0f);
                        for (int k = 0; k < 4; k++) {
                            g.setX(g.getX() + h.s());
                        }
                        out.set(i, g.getX() + h.s() + h.v().getX());
                    }
                }

                public static void contextMandelbrot(KernelContext ctx, IntArray out, int size, int maxIter) {
                    int i = ctx.globalIdy;
                    int j = ctx.globalIdx;
                    Complex c = new Complex(-2f + 3f * j / size, -1.5f + 3f * i / size);
                    Complex z = new Complex(0f, 0f);
                    int n = 0;
                    while (n < maxIter && z.abs2() <= 4f) {
                        z = z.mul(z).add(c);
                        n++;
                    }
                    out.set(i * size + j, n);
                }

                // JEP 401: a variable of a value class may hold null. Kernels have no null value objects.
                public static void nullValue(FloatArray in, FloatArray out) {
                    for (@Parallel int i = 0; i < in.getSize(); i++) {
                        Complex z = in.get(i) > 0f ? new Complex(in.get(i), 0f) : null;
                        out.set(i, z == null ? 0f : z.re());
                    }
                }

                public static void equalsCall(IntArray out) {
                    Complex z = new Complex(1f, 2f);
                    Complex w = new Complex(1f, 2f);
                    out.set(0, z.equals(w) ? 1 : 0);
                }
            }
            """;

    private static Path classes;

    @BeforeAll
    public static void compileKernels() throws IOException {
        int feature = Runtime.version().feature();
        assumeTrue(feature >= 28, "value classes need JDK 28 or later");
        var javac = ToolProvider.getSystemJavaCompiler();
        assumeTrue(javac != null, "no system Java compiler");
        var dir = Files.createTempDirectory("tc-valhalla");
        var source = dir.resolve("src/valhalla/Kernels.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, KERNELS);
        classes = Files.createDirectories(dir.resolve("classes"));
        var errors = new StringWriter();
        var options = List.of("--release", String.valueOf(feature), "--enable-preview", "-Xlint:-preview", "-g", "-cp", System.getProperty("java.class.path"), "-d", classes.toString());
        var files = javac.getStandardFileManager(null, null, null).getJavaFileObjects(source.toFile());
        assertTrue(javac.getTask(errors, null, null, options, null, files).call(), errors.toString());
    }

    private static TcCompiler.Compilation compile(String method, TargetCaps target) {
        var source = Frontend.BytecodeSource.classpath(classes.toString() + java.io.File.pathSeparator + System.getProperty("java.class.path"));
        return TcCompiler.compileJava(source, "valhalla.Kernels", method, target, TcOptions.DEFAULTS, List.of());
    }

    private static String compiles(String method) {
        String opencl = null;
        for (var target : List.of(TargetCaps.OPENCL_GENERIC, TargetCaps.CUDA_SM89, TargetCaps.METAL_APPLE)) {
            var c = compile(method, target);
            assertTrue(c.succeeded(), method + " on " + target.dialect() + ": " + c.diagnostics());
            // No object survives: no struct, and nothing named after the value classes.
            for (var name : List.of("Complex", "Vec3", "Clamped", "Chained", "Small", "Particle", "Ray", "struct ")) {
                assertFalse(c.source().contains(name), method + " on " + target.dialect() + " mentions " + name + ":\n" + c.source());
            }
            if (target == TargetCaps.OPENCL_GENERIC) {
                opencl = c.source();
            }
        }
        return opencl;
    }

    private static void fails(String method, String code, String message) {
        var c = compile(method, TargetCaps.OPENCL_GENERIC);
        assertFalse(c.succeeded(), method + " should not compile:\n" + c.source());
        assertEquals(code, c.diagnostics().get(0).code(), c.diagnostics().toString());
        assertTrue(c.diagnostics().get(0).message().contains(message), c.diagnostics().toString());
    }

    @Test
    public void loopCarriedValueObject() {
        var source = compiles("mandelbrot");
        assertTrue(source.contains("get_global_id"), source); // both loops stay @Parallel after the split
    }

    @Test
    public void helperMethodsReturningValueObjects() {
        compiles("nbody");
    }

    @Test
    public void constructorDelegation() {
        compiles("delegation");
    }

    @Test
    public void constructorArgumentAcrossBranches() {
        compiles("ternaryArgument");
    }

    @Test
    public void fieldAssignedAcrossBranches() {
        compiles("ternaryField");
    }

    @Test
    public void chainedFieldAssignment() {
        compiles("chained");
    }

    @Test
    public void subIntFields() {
        compiles("small");
    }

    @Test
    public void equalityComparesFieldBits() {
        var source = compiles("equality");
        assertTrue(source.contains("as_int"), source); // float fields compared by their bits
    }

    @Test
    public void valueObjectsMergedAtBranches() {
        compiles("ternaryValue");
    }

    @Test
    public void halfAndVectorFields() {
        compiles("fields");
    }

    @Test
    public void nestedValueObjects() {
        var source = compiles("rays");
        assertTrue(source.contains("r_origin_x") && source.contains("r_dir_z"), source); // the loop carries the scalar fields of both nested Vec3s
    }

    @Test
    public void valueClassContainingItself() {
        fails("selfContaining", "TC-E1020", "contains itself");
    }

    /** An identity record needs escape analysis to prove what a value record guarantees; this one stays in the kernel. */
    @Test
    public void identityRecordsGoThroughEscapeAnalysis() {
        var c = compile("identityRecord", TargetCaps.OPENCL_GENERIC);
        assertTrue(c.succeeded(), c.diagnostics().toString());
        assertFalse(c.source().contains("IdentityComplex"), c.source());
    }

    @Test
    public void vectorChangedWhileAValueObjectHoldsIt() {
        fails("sharedVector", "TC-E1020", "vector held by a value object");
    }

    @Test
    public void equalityRefusedForVectorFields() {
        fails("eqVector", "TC-E1020", "holds a TornadoVM vector");
    }

    @Test
    public void equalityRefusedForHalfFloatFields() {
        fails("eqHalf", "TC-E1020", "holds a HalfFloat");
    }

    @Test
    public void equalityRefusedForNestedVectorFields() {
        fails("eqNestedVector", "TC-E1020", "holds a TornadoVM vector");
    }

    @Test
    public void heldVectorChangedInALoop() {
        fails("loopChangesHeldVector", "TC-E1020", "vector held by a value object");
    }

    @Test
    public void heldVectorChangedAfterAConditional() {
        fails("ternaryChangesHeldVector", "TC-E1020", "vector held by a value object");
    }

    @Test
    public void heldVectorReturnedByAHelperAndChanged() {
        fails("helperReturnsHeldVector", "TC-E1020", "vector held by a value object");
    }

    @Test
    public void nullValueObjectInAKernel() {
        fails("nullValue", "TC-E1002", "null references are not supported");
    }

    @Test
    public void ownVectorChangedNextToAValueObject() {
        compiles("vectorBesideValueObject");
    }

    @Test
    public void kernelContextKernel() {
        compiles("contextMandelbrot");
    }

    @Test
    public void valueObjectAsObject() {
        fails("boxed", "TC-E1020", "as obj<java.lang.Object>");
    }

    @Test
    public void valueClassWithAValueSuperclass() {
        fails("superclass", "TC-E1020", "extends");
    }

    @Test
    public void recordEqualsIsNotCompiled() {
        fails("equalsCall", "TC-E1020", "as obj<java.lang.Object>");
    }

    /** {@code ACC_STRICT_INIT} (JEP 539): set by javac on every field of a value class. */
    private static final int ACC_STRICT_INIT = 0x0800;
    private static final int ACC_FINAL = 0x0010;

    private static ClassFile classFile(String simpleName) throws IOException {
        return ClassFile.parse(Files.readAllBytes(classes.resolve("valhalla/Kernels$" + simpleName + ".class")));
    }

    /**
     * Bytecode index of the first {@code putfield} and of the super() call ({@code invokespecial} of the
     * superclass's {@code <init>}: {@code Object}, or {@code Record} for a record) in the constructor
     * with {@code descriptor}: a value class writes its strict fields before super() (the early larval
     * state of JEP 401/539).
     */
    private static int[] fieldWritesAndSuperCall(ClassFile cf, String descriptor) {
        var code = cf.method("<init>", descriptor).orElseThrow().code().orElseThrow();
        int firstPut = -1;
        int superCall = -1;
        for (var insn : Bytecode.decode(code.bytes())) {
            if (insn.opcode() == 0xB5 && firstPut < 0) { // putfield
                firstPut = insn.bci();
            }
            if (insn.opcode() == 0xB7) { // invokespecial
                var m = cf.constants().member(insn.index());
                if (m.owner().equals(cf.superName().orElseThrow()) && m.name().equals("<init>")) {
                    superCall = insn.bci();
                }
            }
        }
        return new int[] { firstPut, superCall };
    }

    /**
     * The class files TC reads are the ones JDK 28 javac writes for JEP 401 and JEP 539: a preview
     * class file (minor 0xFFFF) of the running release, a value class without ACC_IDENTITY, every
     * instance field final and ACC_STRICT_INIT, and constructors that write the fields before super(). If a later build changes that shape, this fails before the kernels do.
     */
    @Test
    public void classFilesHaveTheJep401And539Shape() throws IOException {
        int major = 44 + Runtime.version().feature();
        for (var name : List.of("Complex", "Vec3", "Clamped", "Chained", "Scaled", "Small", "Ray")) {
            var cf = classFile(name);
            assertEquals(major, cf.majorVersion(), name);
            assertEquals(0xFFFF, cf.minorVersion(), name + " is not a preview class file");
            assertTrue(cf.isValueClass(), name + " should be a value class");
            assertEquals(0, cf.access() & ClassFile.ACC_IDENTITY, name + " has ACC_IDENTITY");
            assertFalse(cf.instanceFields().isEmpty(), name);
            for (var field : cf.instanceFields()) {
                assertEquals(ACC_STRICT_INIT | ACC_FINAL, field.access() & (ACC_STRICT_INIT | ACC_FINAL), name + "." + field.name() + " flags 0x" + Integer.toHexString(field.access()));
            }
        }
        var identity = classFile("IdentityComplex");
        assertFalse(identity.isValueClass(), "an identity record is not a value class");
        assertTrue((identity.access() & ClassFile.ACC_IDENTITY) != 0, "an identity record keeps ACC_IDENTITY");
    }

    @Test
    public void constructorsWriteStrictFieldsBeforeSuper() throws IOException {
        for (var c : List.of(new String[] { "Complex", "(FF)V" }, new String[] { "Vec3", "(FFF)V" }, new String[] { "Clamped", "(F)V" }, new String[] { "Chained", "(I)V" },
                new String[] { "Scaled", "(F)V" })) {
            int[] at = fieldWritesAndSuperCall(classFile(c[0]), c[1]);
            assertTrue(at[0] >= 0 && at[1] >= 0, c[0] + c[1] + ": putfield at " + at[0] + ", super() at " + at[1]);
            assertTrue(at[0] < at[1], c[0] + c[1] + ": a field is written after super() (putfield at " + at[0] + ", super() at " + at[1] + ")");
        }
        // Vec3() delegates with this(...): no super() call of its own.
        assertEquals(-1, fieldWritesAndSuperCall(classFile("Vec3"), "()V")[1]);
    }

    @Test
    public void explicitSuperAfterTheFields() {
        compiles("prologue");
    }
}
