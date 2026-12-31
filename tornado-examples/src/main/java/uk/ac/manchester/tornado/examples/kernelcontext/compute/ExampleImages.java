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
package uk.ac.manchester.tornado.examples.kernelcontext.compute;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

import javax.imageio.ImageIO;

import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Reads and writes the pictures of the image examples, as packed 0xAARRGGBB pixels in row order. */
final class ExampleImages {

    private ExampleImages() {
    }

    /** The picture named by the first argument or, without one, a drawn test picture. */
    static BufferedImage open(String[] args) throws IOException {
        if (args.length == 0) {
            return testPicture(1920, 1080);
        }
        BufferedImage image = ImageIO.read(new File(args[0]));
        if (image == null) {
            throw new IOException("Not an image that Java can read: " + args[0]);
        }
        return image;
    }

    static IntArray pixels(BufferedImage image) {
        int width = image.getWidth();
        return IntArray.fromArray(image.getRGB(0, 0, width, image.getHeight(), null, 0, width));
    }

    /** Writes a PNG file named by the second argument, or {@code defaultName} in the temporary directory. */
    static void save(IntArray pixels, int width, int height, String[] args, String defaultName) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, pixels.toHeapArray(), 0, width);
        File file = args.length > 1 ? new File(args[1]) : new File(System.getProperty("java.io.tmpdir"), defaultName);
        ImageIO.write(image, "png", file);
        System.out.println("Wrote " + file);
    }

    private static BufferedImage testPicture(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setPaint(new GradientPaint(0, 0, Color.ORANGE, width, height, Color.BLUE));
        g.fillRect(0, 0, width, height);
        for (int i = 0; i < 12; i++) {
            g.setColor(Color.getHSBColor(i / 12f, 1, 1));
            g.fillOval(i * width / 12, (i % 4) * height / 4, height / 5, height / 5);
        }
        g.dispose();
        return image;
    }
}
