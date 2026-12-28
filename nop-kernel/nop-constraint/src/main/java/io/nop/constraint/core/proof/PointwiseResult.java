/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.Objects;

/**
 * Pointwise proof value: the four-valued {@code RuleResult} axis of the runtime plus the explicit
 * {@code UNPROVABLE} value (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} sections 1 and 4).
 *
 * <p>{@code UNPROVABLE} is a proof failure, not a truth value: it is never treated as satisfied or
 * violated. Composite combination normalizes it to UNKNOWN (a proof failure cannot prove or
 * refute a composite) except where it is the result itself
 * ({@code COMMON_WITNESS_UNAVAILABLE}).</p>
 */
public sealed interface PointwiseResult permits PointwiseResult.Satisfied, PointwiseResult.Violated,
        PointwiseResult.Unknown, PointwiseResult.NotApplicable, PointwiseResult.UnprovablePoint {

    /**
     * The pointwise rule result holds ({@code SATISFIED}).
     */
    record Satisfied() implements PointwiseResult {

        public static final Satisfied INSTANCE = new Satisfied();

        @Override
        public boolean equals(Object o) {
            return o instanceof Satisfied;
        }

        @Override
        public int hashCode() {
            return Satisfied.class.hashCode();
        }

        @Override
        public String toString() {
            return "Satisfied";
        }
    }

    /**
     * The pointwise rule result fails ({@code VIOLATED}); the witness slot is reserved for WI7
     * (null in WI6).
     */
    record Violated(Object witness) implements PointwiseResult {

        public static final Violated INSTANCE = new Violated(null);

        public Violated {
            // witness is null-tolerant: WI6 does not construct witnesses
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Violated other))
                return false;
            return Objects.equals(witness, other.witness);
        }

        @Override
        public int hashCode() {
            return Objects.hash(witness);
        }

        @Override
        public String toString() {
            return "Violated";
        }
    }

    /**
     * Proof failure at this point ({@code UNKNOWN}).
     */
    record Unknown() implements PointwiseResult {

        public static final Unknown INSTANCE = new Unknown();

        @Override
        public boolean equals(Object o) {
            return o instanceof Unknown;
        }

        @Override
        public int hashCode() {
            return Unknown.class.hashCode();
        }

        @Override
        public String toString() {
            return "Unknown";
        }
    }

    /**
     * No applicable rule ({@code NOT_APPLICABLE}); not a truth value, accepted by a proved goal.
     */
    record NotApplicable() implements PointwiseResult {

        public static final NotApplicable INSTANCE = new NotApplicable();

        @Override
        public boolean equals(Object o) {
            return o instanceof NotApplicable;
        }

        @Override
        public int hashCode() {
            return NotApplicable.class.hashCode();
        }

        @Override
        public String toString() {
            return "NotApplicable";
        }
    }

    /**
     * The point cannot be proven at all; the explicit unprovable reason is kept. This value is
     * never a truth value and never silently degraded inside the combinator results it produces.
     */
    record UnprovablePoint(UnprovableReason reason) implements PointwiseResult {

        public UnprovablePoint {
            if (reason == null)
                throw new IllegalArgumentException("reason must not be null");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof UnprovablePoint other && reason == other.reason;
        }

        @Override
        public int hashCode() {
            return reason.hashCode();
        }

        @Override
        public String toString() {
            return "UnprovablePoint[" + reason + "]";
        }
    }
}
