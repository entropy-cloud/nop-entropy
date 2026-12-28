/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Objects;

/**
 * Closed canonical value expression AST.
 *
 * <p>Authoring surface expressions are lowered to these nodes by the compiler (roadmap WI2).
 * {@code FactCall} is the only path to the {@code IFactResolver}; {@code Select} provides the
 * element binder consumed by {@code Aggregate}. Evaluation semantics belong to the engine
 * (roadmap WI3); WI1 defines the immutable node types only.
 * See {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 4.2.</p>
 *
 * <p>Variant constructors and static factories are package-private: outside this package the nodes
 * are only reachable through a {@link ConstraintModelDraft} built by the
 * {@link ConstraintModelBuilder}.</p>
 */
public sealed interface ValueExpr permits ValueExpr.Literal, ValueExpr.Var, ValueExpr.Derived,
        ValueExpr.Nav, ValueExpr.Arith, ValueExpr.Select, ValueExpr.Aggregate, ValueExpr.ListLiteral,
        ValueExpr.FactCall, ValueExpr.OpaqueExpr {

    /**
     * Scalar literal value.
     */
    final class Literal implements ValueExpr {

        private final Object value;

        Literal(Object value) {
            this.value = Guard.notNull(value, "value");
        }

        static Literal of(Object value) {
            return new Literal(value);
        }

        public Object value() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Literal && value.equals(((Literal) o).value));
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }

        @Override
        public String toString() {
            return "ValueExpr.Literal[" + value + "]";
        }
    }

    /**
     * Variable reference: {@code $this}, {@code $root}, params, {@code Let} bindings or element
     * variables. {@code $parent} is not in v1.
     */
    final class Var implements ValueExpr {

        private final String name;

        Var(String name) {
            this.name = Guard.notNull(name, "name");
        }

        static Var of(String name) {
            return new Var(name);
        }

        public String name() {
            return name;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Var && name.equals(((Var) o).name));
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return "ValueExpr.Var[" + name + "]";
        }
    }

    /**
     * Reference to a derived property resolved via the declared derived properties or the property
     * resolver.
     */
    final class Derived implements ValueExpr {

        private final String name;

        Derived(String name) {
            this.name = Guard.notNull(name, "name");
        }

        static Derived of(String name) {
            return new Derived(name);
        }

        public String name() {
            return name;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Derived && name.equals(((Derived) o).name));
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return "ValueExpr.Derived[" + name + "]";
        }
    }

    /**
     * Single path segment navigation on a value.
     */
    final class Nav implements ValueExpr {

        private final ValueExpr target;
        private final PathSegment segment;

        Nav(ValueExpr target, PathSegment segment) {
            this.target = Guard.notNull(target, "target");
            this.segment = Guard.notNull(segment, "segment");
        }

        static Nav of(ValueExpr target, PathSegment segment) {
            return new Nav(target, segment);
        }

        public ValueExpr target() {
            return target;
        }

        public PathSegment segment() {
            return segment;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Nav))
                return false;
            Nav other = (Nav) o;
            return target.equals(other.target) && segment.equals(other.segment);
        }

        @Override
        public int hashCode() {
            return Objects.hash(target, segment);
        }

        @Override
        public String toString() {
            return "ValueExpr.Nav[target=" + target + ", segment=" + segment + "]";
        }
    }

    /**
     * Binary arithmetic expression.
     */
    final class Arith implements ValueExpr {

        private final ArithOp op;
        private final ValueExpr left;
        private final ValueExpr right;

        Arith(ArithOp op, ValueExpr left, ValueExpr right) {
            this.op = Guard.notNull(op, "op");
            this.left = Guard.notNull(left, "left");
            this.right = Guard.notNull(right, "right");
        }

        static Arith of(ArithOp op, ValueExpr left, ValueExpr right) {
            return new Arith(op, left, right);
        }

        public ArithOp op() {
            return op;
        }

        public ValueExpr left() {
            return left;
        }

        public ValueExpr right() {
            return right;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Arith))
                return false;
            Arith other = (Arith) o;
            return op == other.op && left.equals(other.left) && right.equals(other.right);
        }

        @Override
        public int hashCode() {
            return Objects.hash(op, left, right);
        }

        @Override
        public String toString() {
            return "ValueExpr.Arith[op=" + op + ", left=" + left + ", right=" + right + "]";
        }
    }

    /**
     * Collection comprehension: binds {@code elementVar} over {@code domain}, projects {@code value},
     * optionally filtered by {@code where} (null when absent). Missing/null domain yields UNKNOWN;
     * an empty domain yields an empty sequence.
     */
    final class Select implements ValueExpr {

        private final ValueExpr domain;
        private final String elementVar;
        private final ValueExpr value;
        private final BoolExpr where;

        Select(ValueExpr domain, String elementVar, ValueExpr value, BoolExpr where) {
            this.domain = Guard.notNull(domain, "domain");
            this.elementVar = Guard.notNull(elementVar, "elementVar");
            this.value = Guard.notNull(value, "value");
            this.where = where;
        }

        static Select of(ValueExpr domain, String elementVar, ValueExpr value, BoolExpr where) {
            return new Select(domain, elementVar, value, where);
        }

        public ValueExpr domain() {
            return domain;
        }

        public String elementVar() {
            return elementVar;
        }

        public ValueExpr value() {
            return value;
        }

        /**
         * Optional filter over the bound element; null when absent.
         */
        public BoolExpr where() {
            return where;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Select))
                return false;
            Select other = (Select) o;
            return domain.equals(other.domain) && elementVar.equals(other.elementVar)
                    && value.equals(other.value) && Objects.equals(where, other.where);
        }

        @Override
        public int hashCode() {
            return Objects.hash(domain, elementVar, value, where);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("ValueExpr.Select[domain=").append(domain)
                    .append(", elementVar=").append(elementVar).append(", value=").append(value);
            if (where != null)
                sb.append(", where=").append(where);
            return sb.append(']').toString();
        }
    }

    /**
     * Aggregate over a collection or a {@link Select}: {@code COUNT} counts elements;
     * {@code SUM}/{@code MIN}/{@code MAX} ignore null/missing. {@code AVG} is not in v1.
     */
    final class Aggregate implements ValueExpr {

        private final AggregateKind kind;
        private final ValueExpr collection;

        Aggregate(AggregateKind kind, ValueExpr collection) {
            this.kind = Guard.notNull(kind, "kind");
            this.collection = Guard.notNull(collection, "collection");
        }

        static Aggregate of(AggregateKind kind, ValueExpr collection) {
            return new Aggregate(kind, collection);
        }

        public AggregateKind kind() {
            return kind;
        }

        public ValueExpr collection() {
            return collection;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Aggregate))
                return false;
            Aggregate other = (Aggregate) o;
            return kind == other.kind && collection.equals(other.collection);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, collection);
        }

        @Override
        public String toString() {
            return "ValueExpr.Aggregate[kind=" + kind + ", collection=" + collection + "]";
        }
    }

    /**
     * Ordered list of value expressions.
     */
    final class ListLiteral implements ValueExpr {

        private final List<ValueExpr> items;

        ListLiteral(List<ValueExpr> items) {
            this.items = List.copyOf(Guard.notNull(items, "items"));
        }

        static ListLiteral of(List<ValueExpr> items) {
            return new ListLiteral(items);
        }

        public List<ValueExpr> items() {
            return items;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof ListLiteral && items.equals(((ListLiteral) o).items));
        }

        @Override
        public int hashCode() {
            return items.hashCode();
        }

        @Override
        public String toString() {
            return "ValueExpr.ListLiteral" + items;
        }
    }

    /**
     * Fact call with declared argument types and result type; the only path to the
     * {@code IFactResolver}. Non-{@code VALUE} fact results map to UNKNOWN.
     */
    final class FactCall implements ValueExpr {

        private final String name;
        private final List<ValueExpr> args;
        private final TypeRef resultType;

        FactCall(String name, List<ValueExpr> args, TypeRef resultType) {
            this.name = Guard.notNull(name, "name");
            this.args = List.copyOf(Guard.notNull(args, "args"));
            this.resultType = Guard.notNull(resultType, "resultType");
        }

        static FactCall of(String name, List<ValueExpr> args, TypeRef resultType) {
            return new FactCall(name, args, resultType);
        }

        public String name() {
            return name;
        }

        public List<ValueExpr> args() {
            return args;
        }

        public TypeRef resultType() {
            return resultType;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof FactCall))
                return false;
            FactCall other = (FactCall) o;
            return name.equals(other.name) && args.equals(other.args) && resultType.equals(other.resultType);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, args, resultType);
        }

        @Override
        public String toString() {
            return "ValueExpr.FactCall[name=" + name + ", args=" + args + ", resultType=" + resultType + "]";
        }
    }

    /**
     * Runtime-only expression: carries the recompilable source and expected result type; the runtime
     * {@code IEvalAction} binding is engine work (roadmap WI3). Proof returns
     * {@code UNPROVABLE(UNSUPPORTED_EXPR)}; it must not be used to bypass type checking.
     */
    final class OpaqueExpr implements ValueExpr {

        private final String source;
        private final TypeRef resultType;

        OpaqueExpr(String source, TypeRef resultType) {
            this.source = Guard.notNull(source, "source");
            this.resultType = Guard.notNull(resultType, "resultType");
        }

        static OpaqueExpr of(String source, TypeRef resultType) {
            return new OpaqueExpr(source, resultType);
        }

        public String source() {
            return source;
        }

        public TypeRef resultType() {
            return resultType;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof OpaqueExpr))
                return false;
            OpaqueExpr other = (OpaqueExpr) o;
            return source.equals(other.source) && resultType.equals(other.resultType);
        }

        @Override
        public int hashCode() {
            return Objects.hash(source, resultType);
        }

        @Override
        public String toString() {
            return "ValueExpr.OpaqueExpr[source=" + source + ", resultType=" + resultType + "]";
        }
    }
}
