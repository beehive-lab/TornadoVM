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
package uk.ac.manchester.tornado.tc.codegen.hlo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * An integer value known as {@code constant + sum(coefficient * axis)}, where every axis counts from 0
 * to its extent. Array indices in this form address a slice of the array instead of a gather.
 *
 * <p>No value wraps around: {@link #plus}, {@link #times}, {@link #min} and {@link #max} throw an
 * {@link ArithmeticException} when one does not fit in 64 bits.
 */
record Affine(long constant, SortedMap<Axis, Long> terms) {

    /** A dimension of the computation: a part of the launch grid, or the iterations of a loop. */
    static final class Axis implements Comparable<Axis> {
        final int id;
        final long extent;
        /** The part of the grid this axis is a digit of, or null for a loop. */
        final Object grid;

        Axis(int id, long extent, Object grid) {
            this.id = id;
            this.extent = extent;
            this.grid = grid;
        }

        @Override
        public int compareTo(Axis other) {
            return Integer.compare(id, other.id);
        }

        /** Parts of an axis are axes with its number: two that cover as much are the same. */
        @Override
        public boolean equals(Object other) {
            return other instanceof Axis axis && id == axis.id && extent == axis.extent;
        }

        @Override
        public int hashCode() {
            return 31 * id + Long.hashCode(extent);
        }

        @Override
        public String toString() {
            return "axis" + id + "[" + extent + "]";
        }
    }

    Affine {
        var kept = new TreeMap<Axis, Long>();
        terms.forEach((axis, k) -> {
            if (k != 0 && axis.extent > 1) {
                kept.put(axis, k);
            }
        });
        terms = Collections.unmodifiableSortedMap(kept);
    }

    static Affine of(long constant) {
        return new Affine(constant, new TreeMap<>());
    }

    static Affine of(Axis axis) {
        return new Affine(0, new TreeMap<>(Map.of(axis, 1L)));
    }

    boolean isConstant() {
        return terms.isEmpty();
    }

    long min() {
        return terms.entrySet().stream().mapToLong(e -> Math.min(0, Math.multiplyExact(e.getValue(), e.getKey().extent - 1))).reduce(constant, Math::addExact);
    }

    long max() {
        return terms.entrySet().stream().mapToLong(e -> Math.max(0, Math.multiplyExact(e.getValue(), e.getKey().extent - 1))).reduce(constant, Math::addExact);
    }

    Affine plus(Affine other) {
        var sum = new TreeMap<>(terms);
        other.terms.forEach((axis, k) -> sum.merge(axis, k, Math::addExact));
        return new Affine(Math.addExact(constant, other.constant), sum);
    }

    Affine times(long factor) {
        var product = new TreeMap<Axis, Long>();
        terms.forEach((axis, k) -> product.put(axis, Math.multiplyExact(k, factor)));
        return new Affine(Math.multiplyExact(constant, factor), product);
    }

    /** Thrown to restart the emission with grid axis {@code axis} as two digits, the lower of extent {@code inner}. */
    static final class SplitAxis extends RuntimeException {
        final transient Axis axis;
        final long inner;

        SplitAxis(Axis axis, long inner) {
            super(null, null, false, false);
            this.axis = axis;
            this.inner = inner;
        }
    }

    /**
     * Quotient and remainder by {@code divisor > 0} of a value that is never negative, when both are
     * affine: {@code id / n} and {@code id % n} are, once the axis of {@code id} is split at {@code n}.
     */
    Optional<Affine[]> divide(long divisor) {
        if (divisor <= 0 || min() < 0) {
            return Optional.empty();
        }
        var quotient = new TreeMap<Axis, Long>();
        var rest = new TreeMap<Axis, Long>();
        terms.forEach((axis, k) -> {
            if (k % divisor == 0) {
                quotient.put(axis, k / divisor);
            } else {
                rest.put(axis, k);
            }
        });
        var remainder = new Affine(constant % divisor, rest);
        if (remainder.min() >= 0 && remainder.max() < divisor) {
            return Optional.of(new Affine[] { new Affine(constant / divisor, quotient), remainder });
        }
        for (var e : rest.entrySet()) {
            var axis = e.getKey();
            long k = e.getValue();
            if (axis.grid != null && k > 0 && divisor % k == 0 && divisor / k < axis.extent && axis.extent % (divisor / k) == 0) {
                throw new SplitAxis(axis, divisor / k);
            }
        }
        return Optional.empty();
    }

    /** One dimension of a dense layout: axis (counted down when {@code reversed}) and the distance between its elements. */
    record Dimension(Axis axis, long stride, boolean reversed) {
    }

    /**
     * The value as the elements of a dense array: dimensions outermost first, starting at {@code start}
     * and covering {@code span} elements. No two points of the axes share an element.
     */
    record Layout(List<Dimension> dimensions, long start, long span) {

        /** Elements along dimension {@code i} between two steps of the dimension outside it. */
        long radix(int i) {
            return i == 0 ? dimensions.get(0).axis().extent : dimensions.get(i - 1).stride() / dimensions.get(i).stride();
        }

        /** Elements one step of the innermost dimension passes. */
        long innerStride() {
            return dimensions.isEmpty() ? 1 : dimensions.get(dimensions.size() - 1).stride();
        }

        /** Whether every element from start to start + span belongs to a point of the axes. */
        boolean dense() {
            for (int i = 0; i < dimensions.size(); i++) {
                if (radix(i) != dimensions.get(i).axis().extent) {
                    return false;
                }
            }
            return innerStride() == 1;
        }
    }

    Optional<Layout> layout() {
        var dimensions = new ArrayList<Dimension>();
        long start = constant;
        for (var e : terms.entrySet()) {
            long k = e.getValue();
            dimensions.add(new Dimension(e.getKey(), Math.abs(k), k < 0));
            if (k < 0) {
                start += k * (e.getKey().extent - 1);
            }
        }
        dimensions.sort(Comparator.comparingLong(Dimension::stride).reversed());
        for (int i = 1; i < dimensions.size(); i++) {
            var inner = dimensions.get(i);
            long outer = dimensions.get(i - 1).stride();
            if (outer % inner.stride() != 0 || inner.axis().extent * inner.stride() > outer) {
                return Optional.empty();
            }
        }
        long span = dimensions.isEmpty() ? 1 : dimensions.get(0).stride() * dimensions.get(0).axis().extent;
        return Optional.of(new Layout(List.copyOf(dimensions), start, span));
    }
}
