/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.List;
import java.util.Objects;

/**
 * Result of a total lowering step: either the emitted obligations, or the reason why the node
 * cannot be lowered at all (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 3). Never null, never
 * an exception path.
 */
public sealed interface LoweringResult permits LoweringResult.Obligations, LoweringResult.Unprovable {

    /**
     * The obligations emitted for the node. The list is immutable; it may be empty for pure
     * value-carrier kinds (literal / variable / navigation / arithmetic / list) that impose no
     * standalone proof obligation &mdash; they are consumed inside their parent atom.
     */
    record Obligations(List<ConstraintObligation> obligations) implements LoweringResult {

        public Obligations {
            if (obligations == null)
                throw new IllegalArgumentException("obligations must not be null");
            obligations = List.copyOf(obligations);
        }

        public static Obligations of(ConstraintObligation obligation) {
            return new Obligations(List.of(obligation));
        }

        public static Obligations empty() {
            return new Obligations(List.of());
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Obligations other && obligations.equals(other.obligations));
        }

        @Override
        public int hashCode() {
            return obligations.hashCode();
        }

        @Override
        public String toString() {
            return "Obligations" + obligations;
        }
    }

    /**
     * The node cannot be proven; the unprovable reason and the offending canonical node are kept
     * (never silently approximated, never treated as true/false).
     */
    record Unprovable(UnprovableReason reason, Object node) implements LoweringResult {

        public Unprovable {
            if (reason == null)
                throw new IllegalArgumentException("reason must not be null");
            if (node == null)
                throw new IllegalArgumentException("node must not be null");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Unprovable other))
                return false;
            return reason == other.reason && Objects.equals(node, other.node);
        }

        @Override
        public int hashCode() {
            return Objects.hash(reason, node);
        }

        @Override
        public String toString() {
            return "Unprovable[" + reason + ", node=" + node + "]";
        }
    }
}
