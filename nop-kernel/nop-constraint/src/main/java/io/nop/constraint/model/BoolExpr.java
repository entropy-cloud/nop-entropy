/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Objects;

/**
 * Closed canonical boolean expression AST.
 *
 * <p>Authoring surface expressions ({@code expr}/{@code filter-bean}) are lowered to these nodes by
 * the compiler (roadmap WI2); no second evaluator or filter semantics exist. {@code FactBool} is the
 * boolean form of {@code FactCall}, the only path to the {@code IFactResolver}. Evaluation semantics
 * belong to the engine (roadmap WI3); WI1 defines the immutable node types only.
 * See {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 4.1.</p>
 *
 * <p>Variant constructors and static factories are package-private: outside this package the nodes
 * are only reachable through a {@link ConstraintModelDraft} built by the
 * {@link ConstraintModelBuilder}.</p>
 */
public sealed interface BoolExpr permits BoolExpr.Literal, BoolExpr.Var, BoolExpr.FactBool,
        BoolExpr.Nav, BoolExpr.Compare, BoolExpr.And, BoolExpr.Or, BoolExpr.Not, BoolExpr.IsPresent,
        BoolExpr.IsNull, BoolExpr.IsMissing, BoolExpr.TypeOf, BoolExpr.Quantifier,
        BoolExpr.AggregateCompare, BoolExpr.OpaqueExpr {

    /**
     * Boolean literal.
     */
    final class Literal implements BoolExpr {

        private final Boolean value;

        Literal(Boolean value) {
            this.value = Guard.notNull(value, "value");
        }

        static Literal of(Boolean value) {
            return new Literal(value);
        }

        public Boolean value() {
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
            return "BoolExpr.Literal[" + value + "]";
        }
    }

    /**
     * Variable reference: {@code $this}, {@code $root}, params, {@code Let} bindings or
     * element variables of {@code ForEach}/{@code Quantifier}. {@code $parent} is not in v1.
     */
    final class Var implements BoolExpr {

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
            return "BoolExpr.Var[" + name + "]";
        }
    }

    /**
     * Boolean-result fact call; the only boolean path to the {@code IFactResolver}.
     */
    final class FactBool implements BoolExpr {

        private final String name;
        private final List<ValueExpr> args;

        FactBool(String name, List<ValueExpr> args) {
            this.name = Guard.notNull(name, "name");
            this.args = List.copyOf(Guard.notNull(args, "args"));
        }

        static FactBool of(String name, List<ValueExpr> args) {
            return new FactBool(name, args);
        }

        public String name() {
            return name;
        }

        public List<ValueExpr> args() {
            return args;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof FactBool))
                return false;
            FactBool other = (FactBool) o;
            return name.equals(other.name) && args.equals(other.args);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, args);
        }

        @Override
        public String toString() {
            return "BoolExpr.FactBool[name=" + name + ", args=" + args + "]";
        }
    }

    /**
     * Single path segment navigation on a value.
     */
    final class Nav implements BoolExpr {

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
            return "BoolExpr.Nav[target=" + target + ", segment=" + segment + "]";
        }
    }

    /**
     * Comparison of two values; comparison operators only (set/range sugar is compiler lowering).
     */
    final class Compare implements BoolExpr {

        private final CompareOp op;
        private final ValueExpr left;
        private final ValueExpr right;

        Compare(CompareOp op, ValueExpr left, ValueExpr right) {
            this.op = Guard.notNull(op, "op");
            this.left = Guard.notNull(left, "left");
            this.right = Guard.notNull(right, "right");
        }

        static Compare of(CompareOp op, ValueExpr left, ValueExpr right) {
            return new Compare(op, left, right);
        }

        public CompareOp op() {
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
            if (!(o instanceof Compare))
                return false;
            Compare other = (Compare) o;
            return op == other.op && left.equals(other.left) && right.equals(other.right);
        }

        @Override
        public int hashCode() {
            return Objects.hash(op, left, right);
        }

        @Override
        public String toString() {
            return "BoolExpr.Compare[op=" + op + ", left=" + left + ", right=" + right + "]";
        }
    }

    /**
     * Conjunction of boolean expressions.
     */
    final class And implements BoolExpr {

        private final List<BoolExpr> terms;

        And(List<BoolExpr> terms) {
            this.terms = List.copyOf(Guard.notNull(terms, "terms"));
        }

        static And of(List<BoolExpr> terms) {
            return new And(terms);
        }

        public List<BoolExpr> terms() {
            return terms;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof And && terms.equals(((And) o).terms));
        }

        @Override
        public int hashCode() {
            return terms.hashCode();
        }

        @Override
        public String toString() {
            return "BoolExpr.And" + terms;
        }
    }

    /**
     * Disjunction of boolean expressions.
     */
    final class Or implements BoolExpr {

        private final List<BoolExpr> terms;

        Or(List<BoolExpr> terms) {
            this.terms = List.copyOf(Guard.notNull(terms, "terms"));
        }

        static Or of(List<BoolExpr> terms) {
            return new Or(terms);
        }

        public List<BoolExpr> terms() {
            return terms;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Or && terms.equals(((Or) o).terms));
        }

        @Override
        public int hashCode() {
            return terms.hashCode();
        }

        @Override
        public String toString() {
            return "BoolExpr.Or" + terms;
        }
    }

    /**
     * Boolean negation.
     */
    final class Not implements BoolExpr {

        private final BoolExpr operand;

        Not(BoolExpr operand) {
            this.operand = Guard.notNull(operand, "operand");
        }

        static Not of(BoolExpr operand) {
            return new Not(operand);
        }

        public BoolExpr operand() {
            return operand;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Not && operand.equals(((Not) o).operand));
        }

        @Override
        public int hashCode() {
            return operand.hashCode();
        }

        @Override
        public String toString() {
            return "BoolExpr.Not[" + operand + "]";
        }
    }

    /**
     * Presence assertion with a {@link PresencePolicy}; {@code Required} sugar lowers to this node.
     */
    final class IsPresent implements BoolExpr {

        private final ValueExpr target;
        private final PresencePolicy policy;

        IsPresent(ValueExpr target, PresencePolicy policy) {
            this.target = Guard.notNull(target, "target");
            this.policy = Guard.notNull(policy, "policy");
        }

        static IsPresent of(ValueExpr target, PresencePolicy policy) {
            return new IsPresent(target, policy);
        }

        public ValueExpr target() {
            return target;
        }

        public PresencePolicy policy() {
            return policy;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof IsPresent))
                return false;
            IsPresent other = (IsPresent) o;
            return target.equals(other.target) && policy == other.policy;
        }

        @Override
        public int hashCode() {
            return Objects.hash(target, policy);
        }

        @Override
        public String toString() {
            return "BoolExpr.IsPresent[target=" + target + ", policy=" + policy + "]";
        }
    }

    /**
     * Path exists and value is null (distinct from missing).
     */
    final class IsNull implements BoolExpr {

        private final ValueExpr target;

        IsNull(ValueExpr target) {
            this.target = Guard.notNull(target, "target");
        }

        static IsNull of(ValueExpr target) {
            return new IsNull(target);
        }

        public ValueExpr target() {
            return target;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof IsNull && target.equals(((IsNull) o).target));
        }

        @Override
        public int hashCode() {
            return target.hashCode();
        }

        @Override
        public String toString() {
            return "BoolExpr.IsNull[" + target + "]";
        }
    }

    /**
     * Path does not exist (distinct from null).
     */
    final class IsMissing implements BoolExpr {

        private final ValueExpr target;

        IsMissing(ValueExpr target) {
            this.target = Guard.notNull(target, "target");
        }

        static IsMissing of(ValueExpr target) {
            return new IsMissing(target);
        }

        public ValueExpr target() {
            return target;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof IsMissing && target.equals(((IsMissing) o).target));
        }

        @Override
        public int hashCode() {
            return target.hashCode();
        }

        @Override
        public String toString() {
            return "BoolExpr.IsMissing[" + target + "]";
        }
    }

    /**
     * Type test of the target against a type reference; dynamic targets prove unprovable.
     */
    final class TypeOf implements BoolExpr {

        private final ValueExpr target;
        private final TypeRef type;

        TypeOf(ValueExpr target, TypeRef type) {
            this.target = Guard.notNull(target, "target");
            this.type = Guard.notNull(type, "type");
        }

        static TypeOf of(ValueExpr target, TypeRef type) {
            return new TypeOf(target, type);
        }

        public ValueExpr target() {
            return target;
        }

        public TypeRef type() {
            return type;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof TypeOf))
                return false;
            TypeOf other = (TypeOf) o;
            return target.equals(other.target) && type.equals(other.type);
        }

        @Override
        public int hashCode() {
            return Objects.hash(target, type);
        }

        @Override
        public String toString() {
            return "BoolExpr.TypeOf[target=" + target + ", type=" + type + "]";
        }
    }

    /**
     * Boolean quantifier node (see {@link ConstraintQuantifier}); returns a boolean, no diagnostics.
     */
    final class Quantifier implements BoolExpr {

        private final ConstraintQuantifier quantifier;

        Quantifier(ConstraintQuantifier quantifier) {
            this.quantifier = Guard.notNull(quantifier, "quantifier");
        }

        static Quantifier of(ConstraintQuantifier quantifier) {
            return new Quantifier(quantifier);
        }

        public ConstraintQuantifier quantifier() {
            return quantifier;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Quantifier && quantifier.equals(((Quantifier) o).quantifier));
        }

        @Override
        public int hashCode() {
            return quantifier.hashCode();
        }

        @Override
        public String toString() {
            return "BoolExpr.Quantifier[" + quantifier + "]";
        }
    }

    /**
     * Aggregate value compared against a right-hand side; the boolean form of {@code Aggregate}.
     */
    final class AggregateCompare implements BoolExpr {

        private final AggregateKind kind;
        private final ValueExpr collection;
        private final CompareOp op;
        private final ValueExpr rhs;

        AggregateCompare(AggregateKind kind, ValueExpr collection, CompareOp op, ValueExpr rhs) {
            this.kind = Guard.notNull(kind, "kind");
            this.collection = Guard.notNull(collection, "collection");
            this.op = Guard.notNull(op, "op");
            this.rhs = Guard.notNull(rhs, "rhs");
        }

        static AggregateCompare of(AggregateKind kind, ValueExpr collection, CompareOp op, ValueExpr rhs) {
            return new AggregateCompare(kind, collection, op, rhs);
        }

        public AggregateKind kind() {
            return kind;
        }

        public ValueExpr collection() {
            return collection;
        }

        public CompareOp op() {
            return op;
        }

        public ValueExpr rhs() {
            return rhs;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof AggregateCompare))
                return false;
            AggregateCompare other = (AggregateCompare) o;
            return kind == other.kind && collection.equals(other.collection) && op == other.op
                    && rhs.equals(other.rhs);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, collection, op, rhs);
        }

        @Override
        public String toString() {
            return "BoolExpr.AggregateCompare[kind=" + kind + ", collection=" + collection
                    + ", op=" + op + ", rhs=" + rhs + "]";
        }
    }

    /**
     * Runtime-only expression: carries the recompilable source and expected result type; the runtime
     * {@code IEvalAction} binding is engine work (roadmap WI3). Proof returns
     * {@code UNPROVABLE(UNSUPPORTED_EXPR)}; it must not be used to bypass type checking.
     */
    final class OpaqueExpr implements BoolExpr {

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
            return "BoolExpr.OpaqueExpr[source=" + source + ", resultType=" + resultType + "]";
        }
    }
}
