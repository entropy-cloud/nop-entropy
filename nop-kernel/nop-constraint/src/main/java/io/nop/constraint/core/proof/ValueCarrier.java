/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.List;
import java.util.Objects;

/**
 * Value carrier of the proof IR: the lowering of a canonical {@code ValueExpr} into a position
 * inside an atomic obligation (literal, variable, path, arithmetic, list, or an embedded
 * obligation such as {@code Derived}/{@code Select}/{@code Aggregate}/{@code Fact}).
 *
 * <p>Immutable; list components are defensively copied.</p>
 */
public sealed interface ValueCarrier permits ValueCarrier.LiteralValue, ValueCarrier.VarValue,
        ValueCarrier.PathValue, ValueCarrier.ArithValue, ValueCarrier.ListValue,
        ValueCarrier.ObligationValue {

    /**
     * Embedded scalar literal.
     */
    record LiteralValue(Object value) implements ValueCarrier {

        public LiteralValue {
            if (value == null)
                throw new IllegalArgumentException("value must not be null");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof LiteralValue other && value.equals(other.value));
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }

        @Override
        public String toString() {
            return "LiteralValue[" + value + "]";
        }
    }

    /**
     * Carried variable reference ({@code $this}, params, let bindings, element variables).
     */
    record VarValue(String name) implements ValueCarrier {

        public VarValue {
            if (name == null || name.isEmpty())
                throw new IllegalArgumentException("name must not be empty");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof VarValue other && name.equals(other.name));
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return "VarValue[" + name + "]";
        }
    }

    /**
     * Navigated data path (single or chained segments), e.g. {@code items[].sku}.
     */
    record PathValue(String path) implements ValueCarrier {

        public PathValue {
            if (path == null || path.isEmpty())
                throw new IllegalArgumentException("path must not be empty");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof PathValue other && path.equals(other.path));
        }

        @Override
        public int hashCode() {
            return path.hashCode();
        }

        @Override
        public String toString() {
            return "PathValue[" + path + "]";
        }
    }

    /**
     * Binary arithmetic operand of an {@code ArithEq}/{@code Eq} obligation.
     */
    record ArithValue(String op, ValueCarrier left, ValueCarrier right) implements ValueCarrier {

        public ArithValue {
            if (op == null || op.isEmpty())
                throw new IllegalArgumentException("op must not be empty");
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof ArithValue other))
                return false;
            return op.equals(other.op) && left.equals(other.left) && right.equals(other.right);
        }

        @Override
        public int hashCode() {
            return Objects.hash(op, left, right);
        }

        @Override
        public String toString() {
            return "ArithValue[op=" + op + ", left=" + left + ", right=" + right + "]";
        }
    }

    /**
     * In-compatible ordered list of carriers (the lowering of {@code ListLiteral}).
     */
    record ListValue(List<ValueCarrier> items) implements ValueCarrier {

        public ListValue {
            if (items == null)
                throw new IllegalArgumentException("items must not be null");
            items = List.copyOf(items);
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof ListValue other && items.equals(other.items));
        }

        @Override
        public int hashCode() {
            return items.hashCode();
        }

        @Override
        public String toString() {
            return "ListValue" + items;
        }
    }

    /**
     * An embedded obligation used as a value (Derived / Select / aggregate / Fact).
     */
    record ObligationValue(ConstraintObligation obligation) implements ValueCarrier {

        public ObligationValue {
            if (obligation == null)
                throw new IllegalArgumentException("obligation must not be null");
        }

        @Override
        public boolean equals(Object o) {
            return this == o
                    || (o instanceof ObligationValue other && obligation.equals(other.obligation));
        }

        @Override
        public int hashCode() {
            return obligation.hashCode();
        }

        @Override
        public String toString() {
            return "ObligationValue[" + obligation + "]";
        }
    }
}
