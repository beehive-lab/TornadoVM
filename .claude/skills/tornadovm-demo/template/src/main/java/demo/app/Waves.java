package demo.app;

import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.math.TornadoMath;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Water: each dot follows its four neighbours. Two kernels, one GPU thread for each dot. */
final class Waves {

    static final int SIDE = 512;

    private Waves() {
    }

    // tag::kernels[]
    /** @param finger x, y, and how hard it presses */
    static void step(KernelContext context, FloatArray now, FloatArray before, FloatArray finger) {
        next(context.globalIdx, context.globalIdy, now, before, finger);
    }

    static void paint(KernelContext context, FloatArray now, IntArray picture) {
        colour(context.globalIdx, context.globalIdy, now, picture);
    }

    /** The work of one thread. Plain Java too, so a test can call it in a loop and compare. */
    static void next(int x, int y, FloatArray now, FloatArray before, FloatArray finger) {
        int i = y * SIDE + x;
        float dx = x - finger.get(0);
        float dy = y - finger.get(1);
        float push = finger.get(2) * TornadoMath.exp(-(dx * dx + dy * dy) / 40);
        float height = 0; // the edge stands still
        if (x > 0 && y > 0 && x < SIDE - 1 && y < SIDE - 1) {
            float around = now.get(i - 1) + now.get(i + 1) + now.get(i - SIDE) + now.get(i + SIDE);
            height = (around * 0.5f - before.get(i)) * 0.996f + push;
        }
        before.set(i, height);
    }
    // end::kernels[]

    static void colour(int x, int y, FloatArray now, IntArray picture) {
        int i = y * SIDE + x;
        int left = x > 0 ? i - 1 : i;
        int above = y > 0 ? i - SIDE : i;
        float light = (now.get(i) - now.get(left)) + (now.get(i) - now.get(above));
        float shine = TornadoMath.clamp(0.35f + light * 2, 0, 1);
        int red = (int) (shine * shine * 200);
        int green = (int) (30 + shine * 200);
        int blue = (int) (70 + shine * 185);
        picture.set(i, 0xff000000 | blue << 16 | green << 8 | red);
    }
}
