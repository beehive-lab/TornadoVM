package valhalla.poc;

/**
 * Whether an array of 128-bit value objects ({@code float4}) can be stored flat in JDK 28. Uses JDK
 * internals ({@code jdk.internal.value.ValueClass} and {@code @LooselyConsistentValue}) that stand in
 * for what the draft "null-restricted value class types" JEP would make public: a {@code Float4![]}
 * whose elements are 16 contiguous bytes, which is the layout a GPU {@code float4[]} has.
 * Compiled separately (it needs --add-exports, which --release does not allow).
 */
public class FlatArrayProbe {

    @jdk.internal.vm.annotation.LooselyConsistentValue
    public value record LooseFloat4(float x, float y, float z, float w) {
    }

    public value record Float4V(float x, float y, float z, float w) {
    }

    public static void main(String[] args) throws Exception {
        var valueClass = Class.forName("jdk.internal.value.ValueClass");
        var nonAtomic = valueClass.getMethod("newNullRestrictedNonAtomicArray", Class.class, int.class, Object.class);
        var atomic = valueClass.getMethod("newNullRestrictedAtomicArray", Class.class, int.class, Object.class);
        var nullable = valueClass.getMethod("newNullableAtomicArray", Class.class, int.class);
        var isFlat = valueClass.getMethod("isFlatArray", Object[].class);
        int n = 1_000_000;
        System.out.printf("%n  %-58s %6s %11s%n", "array of 1M 128-bit value objects (internal JDK API)", "flat?", "bytes/elem");
        Object[][] cases = { //
                { "value record, nullable (what new Float4V[n] gives)", nullable.invoke(null, Float4V.class, n) }, //
                { "value record, null-restricted, atomic", atomic.invoke(null, Float4V.class, n, new Float4V(0, 0, 0, 0)) }, //
                { "value record, null-restricted, non-atomic", nonAtomic.invoke(null, Float4V.class, n, new Float4V(0, 0, 0, 0)) }, //
                { "loosely consistent value record, null-restricted, non-atomic", null }, //
        };
        for (var c : cases) {
            var runtime = Runtime.getRuntime();
            System.gc();
            long before = runtime.totalMemory() - runtime.freeMemory();
            Object[] array = c[1] != null ? (Object[]) c[1] : (Object[]) nonAtomic.invoke(null, LooseFloat4.class, n, new LooseFloat4(0, 0, 0, 0));
            for (int i = 0; i < n; i++) {
                array[i] = array instanceof LooseFloat4[] ? new LooseFloat4(i, i, i, i) : new Float4V(i, i, i, i);
            }
            System.gc();
            long after = runtime.totalMemory() - runtime.freeMemory();
            System.out.printf("  %-58s %6s %11.1f%n", c[0], isFlat.invoke(null, (Object) array), (double) (after - before) / n);
            java.lang.ref.Reference.reachabilityFence(array);
        }
    }
}
