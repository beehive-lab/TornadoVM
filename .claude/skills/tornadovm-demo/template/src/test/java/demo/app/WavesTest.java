package demo.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Needs a GPU. */
class WavesTest {

    private static final int DOTS = Waves.SIDE * Waves.SIDE;

    private static FloatArray finger() {
        return FloatArray.fromElements(200, 300, 0.6f);
    }

    @Test
    void theGpuAgreesWithPlainJava() throws Exception {
        var now = new FloatArray(DOTS);
        var before = new FloatArray(DOTS);
        var picture = new IntArray(DOTS);
        for (int run = 0; run < 20; run++) {
            for (int i = 0; i < DOTS; i++) {
                Waves.next(i % Waves.SIDE, i / Waves.SIDE, now, before, finger());
            }
            for (int i = 0; i < DOTS; i++) {
                Waves.next(i % Waves.SIDE, i / Waves.SIDE, before, now, finger());
            }
        }
        for (int i = 0; i < DOTS; i++) {
            Waves.colour(i % Waves.SIDE, i / Waves.SIDE, now, picture);
        }

        var onGpu = new IntArray(DOTS);
        try (var plan = Pond.plan(new FloatArray(DOTS), new FloatArray(DOTS), finger(), onGpu)) {
            for (int run = 0; run < 20; run++) {
                plan.execute();
            }
        }
        int bright = 0;
        for (int i = 0; i < DOTS; i++) {
            for (int shift = 0; shift < 24; shift += 8) {
                assertEquals(picture.get(i) >> shift & 0xff, onGpu.get(i) >> shift & 0xff, 2, "dot " + i);
            }
            bright += (picture.get(i) >> 8 & 0xff) > 150 ? 1 : 0;
        }
        assertTrue(bright > 100, "nothing happens in the picture: " + bright); // two empty pictures agree as well
    }
}
