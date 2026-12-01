/*
 * This file is part of Tornado: A heterogeneous programming framework:
 * https://github.com/beehive-lab/tornadovm
 *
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
package uk.ac.manchester.tornado.runtime.interpreter;

import java.util.ArrayList;
import java.util.List;

/**
 * Text helpers for the bytecode table: colours that can be switched
 * off, the visible width of a string, padding and byte counts.
 */
final class TerminalText {

    static final String RESET = "\u001B[0m";
    static final String BOLD = "\u001B[1m";
    static final String DIM = "\u001B[2m";
    static final String RED = "\u001B[31m";
    static final String GREEN = "\u001B[32m";
    static final String YELLOW = "\u001B[33m";
    static final String BLUE = "\u001B[34m";
    static final String MAGENTA = "\u001B[35m";
    static final String CYAN = "\u001B[36m";

    private final boolean colour;

    TerminalText(boolean colour) {
        this.colour = colour;
    }

    /** {@code text} in the given colour, or as it is when colours are off. */
    String paint(String style, String text) {
        if (!colour || style == null || style.isEmpty() || text.isEmpty()) {
            return text;
        }
        return style + text + RESET;
    }

    /** The number of terminal columns a string takes: its code points, without the colour codes. */
    static int width(String text) {
        final String plain = text.replaceAll("\u001B\\[[;\\d]*m", "");
        return plain.codePointCount(0, plain.length());
    }

    static String padRight(String text, int width) {
        return text + " ".repeat(Math.max(0, width - width(text)));
    }

    static String padLeft(String text, int width) {
        return " ".repeat(Math.max(0, width - width(text))) + text;
    }

    /** {@code text} cut to {@code width} columns, with an ellipsis where it was cut. Plain text only. */
    static String truncate(String text, int width) {
        if (width(text) <= width) {
            return text;
        }
        if (width <= 1) {
            return "\u2026";
        }
        final int end = text.offsetByCodePoints(0, width - 1);
        return text.substring(0, end) + "\u2026";
    }

    /** A byte count with binary units: {@code 512 B}, {@code 4.0 KiB}, {@code 1.5 GiB}. */
    static String bytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        final String[] units = { "KiB", "MiB", "GiB", "TiB" };
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format("%.1f %s", value, units[unit]);
    }

    /** The terminal width: {@code $COLUMNS} when the shell exports it, otherwise 140 columns. */
    static int terminalWidth() {
        final String columns = System.getenv("COLUMNS");
        if (columns != null) {
            try {
                final int width = Integer.parseInt(columns.strip());
                if (width >= 40) {
                    return width;
                }
            } catch (NumberFormatException e) {
                // fall through to the default
            }
        }
        return 140;
    }

    /**
     * Draws {@code lines} in a rounded box with {@code title} in the top border and
     * {@code footer} in the bottom one.
     */
    String box(String title, List<String> lines, String footer) {
        int inner = 0;
        for (String line : lines) {
            inner = Math.max(inner, width(line));
        }
        inner = Math.max(inner, width(title) + 3);
        inner = Math.max(inner, width(footer) + 3);
        final List<String> out = new ArrayList<>();
        out.add(paint(DIM, "\u256d\u2500 ") + title + " " + paint(DIM, "\u2500".repeat(inner - width(title) - 1) + "\u256e"));
        for (String line : lines) {
            out.add(paint(DIM, "\u2502") + " " + padRight(line, inner) + " " + paint(DIM, "\u2502"));
        }
        out.add(paint(DIM, "\u2570\u2500 ") + footer + " " + paint(DIM, "\u2500".repeat(inner - width(footer) - 1) + "\u256f"));
        return String.join("\n", out);
    }
}
