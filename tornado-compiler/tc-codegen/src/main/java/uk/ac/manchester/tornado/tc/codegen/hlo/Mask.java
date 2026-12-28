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
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Which points of the computation run a block: a disjunction of conjunctions of conditions. Kept
 * symbolic so that the two sides of a branch join to the mask before it, and code every point runs
 * needs no select.
 */
record Mask(Set<Set<Mask.Literal>> terms) {

    /** Condition {@code value}, or its negation. */
    record Literal(Tensor value, boolean positive) {
        Literal negated() {
            return new Literal(value, !positive);
        }
    }

    private static final int MAX_TERMS = 12;

    static final Mask ALL = new Mask(Set.of(Set.of()));
    static final Mask NONE = new Mask(Set.of());

    boolean isAll() {
        return terms.contains(Set.of());
    }

    boolean isNone() {
        return terms.isEmpty();
    }

    /** Whether the mask is large enough to be worth computing once and naming. */
    boolean isLarge() {
        return terms.size() > MAX_TERMS || terms.stream().mapToInt(Collection::size).sum() > 4;
    }

    Mask and(Literal literal) {
        var result = new ArrayList<Set<Literal>>();
        for (var term : terms) {
            if (term.contains(literal.negated())) {
                continue;
            }
            var extended = new HashSet<>(term);
            extended.add(literal);
            result.add(extended);
        }
        return simplify(result);
    }

    Mask or(Mask other) {
        var all = new ArrayList<>(terms);
        all.addAll(other.terms);
        return simplify(all);
    }

    private static Mask simplify(List<? extends Set<Literal>> input) {
        var terms = new ArrayList<Set<Literal>>(new LinkedHashSet<>(input));
        boolean changed = true;
        while (changed) {
            changed = false;
            search:
            for (int i = 0; i < terms.size(); i++) {
                for (int j = 0; j < terms.size(); j++) {
                    if (i == j) {
                        continue;
                    }
                    var a = terms.get(i);
                    var b = terms.get(j);
                    if (b.containsAll(a)) {
                        terms.remove(j);
                        changed = true;
                        break search;
                    }
                    // a = x and rest, b contains rest and not x: b holds without its literal.
                    for (var literal : a) {
                        if (b.contains(literal.negated())) {
                            var rest = new HashSet<>(a);
                            rest.remove(literal);
                            if (b.containsAll(rest)) {
                                var reduced = new HashSet<>(b);
                                reduced.remove(literal.negated());
                                terms.set(j, reduced);
                                changed = true;
                                break search;
                            }
                        }
                    }
                }
            }
        }
        return new Mask(Set.copyOf(terms));
    }
}
