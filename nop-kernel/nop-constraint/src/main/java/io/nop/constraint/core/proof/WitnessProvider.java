/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.List;

/**
 * Seam for common-witness construction of composite violations: an {@code AnyOf}/
 * {@code ExactlyOne} composite violation needs one witness on the same ground value (complete
 * assignment), and independently-built branch witnesses must not be stitched together (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} sections 3 and 5).
 *
 * <p>The default seam ({@link #NONE}) cannot produce a common witness, so the combinator returns
 * {@code UNPROVABLE(COMMON_WITNESS_UNAVAILABLE)} instead of a fabricated violation. WI7 replaces
 * this seam with the real witness builder.</p>
 */
@FunctionalInterface
public interface WitnessProvider {

    /**
     * Builds a common witness over the given branch results, or null when no common witness can
     * be constructed on the same ground value.
     */
    Object commonWitness(List<PointwiseResult> branches);

    /**
     * Default seam: no common witness available.
     */
    WitnessProvider NONE = branches -> null;
}
