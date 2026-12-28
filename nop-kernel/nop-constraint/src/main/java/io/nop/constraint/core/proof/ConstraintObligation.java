/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.KeyEquivalence;
import io.nop.constraint.model.KeyMissingPolicy;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.SortComparator;
import io.nop.constraint.model.SortDirection;
import io.nop.constraint.model.SortNullPolicy;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Proof target AST (proof IR): the obligation constructors of design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 3.
 *
 * <p>This is engine-generated proof IR, not a canonical authoring model: public static factories
 * are intentional and the nodes are immutable (defensive copies of every list/map component). No
 * variant has an empty body: composites require at least one child, and required scalar fields are
 * guarded non-null.</p>
 *
 * <p>Every obligation carries a nullable {@link #obligationId()} and a nullable
 * {@link #origin()} placeholder; WI8 fills them via the {@link ProofTracer} decorator over the
 * compiler-produced {@link TraceIndex} (nodes without a trace entry keep null, per the documented
 * policy).</p>
 *
 * <p>Capability-surface atoms {@code In}, {@code Range}, {@code Regex}, {@code Transition} and
 * {@code DynamicForAll} currently have no canonical emission path (the canonical CompareOp set has
 * only the six comparisons and there is no transition / dynamic-schema authoring surface yet); they
 * are registry-defined proof-IR capability surface for external proof engines, verified by direct
 * construction in the tests. They are real, immutable types &mdash; not hollow placeholders.</p>
 */
public sealed interface ConstraintObligation
        permits ConstraintObligation.And, ConstraintObligation.Or, ConstraintObligation.Not,
        ConstraintObligation.ExactlyOne, ConstraintObligation.When, ConstraintObligation.Cases,
        ConstraintObligation.RuleForAll, ConstraintObligation.QuantifierForAll,
        ConstraintObligation.QuantifierExists, ConstraintObligation.Let, ConstraintObligation.Ref,
        ConstraintObligation.Focus, ConstraintObligation.CollectionCheck, ConstraintObligation.Select,
        ConstraintObligation.Aggregate, ConstraintObligation.Fact, ConstraintObligation.Present,
        ConstraintObligation.Absent, ConstraintObligation.AnyPresent, ConstraintObligation.NotNull,
        ConstraintObligation.TypeOf, ConstraintObligation.In, ConstraintObligation.Range,
        ConstraintObligation.Regex, ConstraintObligation.Eq, ConstraintObligation.Size,
        ConstraintObligation.Unique, ConstraintObligation.Sorted, ConstraintObligation.Distinct,
        ConstraintObligation.ArithEq, ConstraintObligation.Invariant, ConstraintObligation.Transition,
        ConstraintObligation.DynamicForAll, ConstraintObligation.Sum, ConstraintObligation.Count,
        ConstraintObligation.Min, ConstraintObligation.Max, ConstraintObligation.Derived, Traced {

    /**
     * Stable semantic identity of this obligation; null until WI8 assigns it.
     */
    default String obligationId() {
        return null;
    }

    /**
     * Origin chain entry of this obligation; null until WI8 populates it.
     */
    default Origin origin() {
        return null;
    }

    // ----- composite obligations -----

    /**
     * Four-valued conjunction (rule-level {@code AllOf}).
     */
    record And(List<ConstraintObligation> parts) implements ConstraintObligation {

        public And {
            parts = List.copyOf(requireNonEmpty(parts, "And"));
        }

        public And(ConstraintObligation... parts) {
            this(List.of(parts));
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof And other && parts.equals(other.parts));
        }

        @Override
        public int hashCode() {
            return parts.hashCode();
        }

        @Override
        public String toString() {
            return "And" + parts;
        }
    }

    /**
     * Four-valued disjunction (rule-level {@code AnyOf}).
     */
    record Or(List<ConstraintObligation> parts) implements ConstraintObligation {

        public Or {
            parts = List.copyOf(requireNonEmpty(parts, "Or"));
        }

        public Or(ConstraintObligation... parts) {
            this(List.of(parts));
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Or other && parts.equals(other.parts));
        }

        @Override
        public int hashCode() {
            return parts.hashCode();
        }

        @Override
        public String toString() {
            return "Or" + parts;
        }
    }

    /**
     * Negation of a pure predicate obligation; {@code NOT_APPLICABLE} passes through.
     */
    record Not(ConstraintObligation part) implements ConstraintObligation {

        public Not {
            Guard.notNull(part, "part");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Not other && part.equals(other.part));
        }

        @Override
        public int hashCode() {
            return part.hashCode();
        }

        @Override
        public String toString() {
            return "Not[" + part + "]";
        }
    }

    /**
     * Four-valued exactly-one (rule-level {@code ExactlyOne}); only {@code PROVED} branches count.
     */
    record ExactlyOne(List<ConstraintObligation> parts) implements ConstraintObligation {

        public ExactlyOne {
            parts = List.copyOf(requireNonEmpty(parts, "ExactlyOne"));
        }

        public ExactlyOne(ConstraintObligation... parts) {
            this(List.of(parts));
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof ExactlyOne other && parts.equals(other.parts));
        }

        @Override
        public int hashCode() {
            return parts.hashCode();
        }

        @Override
        public String toString() {
            return "ExactlyOne" + parts;
        }
    }

    /**
     * Guarded obligation: guard proved &rarr; body result, guard violated &rarr;
     * {@code NOT_APPLICABLE}, guard unknown &rarr; {@code UNPROVABLE}. Not a material implication.
     */
    record When(ConstraintObligation guard, ConstraintObligation body) implements ConstraintObligation {

        public When {
            Guard.notNull(guard, "guard");
            Guard.notNull(body, "body");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof When other))
                return false;
            return guard.equals(other.guard) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(guard, body);
        }

        @Override
        public String toString() {
            return "When[guard=" + guard + ", body=" + body + "]";
        }
    }

    /**
     * Branch selection with the four-valued {@code Cases} semantics; the optional else body is
     * null when the cases have no else branch (zero true guards is then a violation).
     */
    record Cases(List<GuardedObligation> branches, ConstraintObligation elseBody)
            implements ConstraintObligation {

        public Cases {
            branches = List.copyOf(requireNonEmpty(branches, "Cases"));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Cases other))
                return false;
            return branches.equals(other.branches) && Objects.equals(elseBody, other.elseBody);
        }

        @Override
        public int hashCode() {
            return Objects.hash(branches, elseBody);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("Cases[branches=").append(branches.size());
            if (elseBody != null)
                sb.append(", else=").append(elseBody);
            return sb.append(']').toString();
        }

        /**
         * One guarded branch of a {@link Cases} obligation.
         */
        public record GuardedObligation(ConstraintObligation guard, ConstraintObligation body) {

            public GuardedObligation {
                Guard.notNull(guard, "guard");
                Guard.notNull(body, "body");
            }

            @Override
            public boolean equals(Object o) {
                if (this == o)
                    return true;
                if (!(o instanceof GuardedObligation other))
                    return false;
                return guard.equals(other.guard) && body.equals(other.body);
            }

            @Override
            public int hashCode() {
                return Objects.hash(guard, body);
            }

            @Override
            public String toString() {
                return "GuardedObligation[guard=" + guard + ", body=" + body + "]";
            }
        }
    }

    /**
     * Rule-level universal quantification of the {@code ForEach} rule: missing/null selection is
     * {@code NOT_APPLICABLE}, empty selection is proved.
     */
    record RuleForAll(Selection selection, String elementVar, String indexVar,
                      ConstraintObligation body) implements ConstraintObligation {

        public RuleForAll {
            Guard.notNull(selection, "selection");
            Guard.notEmpty(elementVar, "elementVar");
            Guard.notNull(body, "body");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof RuleForAll other))
                return false;
            return selection.equals(other.selection) && elementVar.equals(other.elementVar)
                    && Objects.equals(indexVar, other.indexVar) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(selection, elementVar, indexVar, body);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("RuleForAll[selection=").append(selection)
                    .append(", elementVar=").append(elementVar);
            if (indexVar != null)
                sb.append(", indexVar=").append(indexVar);
            return sb.append(", body=").append(body).append(']').toString();
        }
    }

    /**
     * Boolean universal quantifier ({@code QuantifierKind.ALL}): missing/null selection is an
     * {@code UNPROVABLE} path (incomplete domain), not vacuous truth.
     */
    record QuantifierForAll(Selection selection, String elementVar, TypeRef elementType,
                            ConstraintObligation body) implements ConstraintObligation {

        public QuantifierForAll {
            Guard.notNull(selection, "selection");
            Guard.notEmpty(elementVar, "elementVar");
            Guard.notNull(elementType, "elementType");
            Guard.notNull(body, "body");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof QuantifierForAll other))
                return false;
            return selection.equals(other.selection) && elementVar.equals(other.elementVar)
                    && elementType.equals(other.elementType) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(selection, elementVar, elementType, body);
        }

        @Override
        public String toString() {
            return "QuantifierForAll[selection=" + selection + ", elementVar=" + elementVar
                    + ", body=" + body + "]";
        }
    }

    /**
     * Boolean existential quantifier ({@code ANY}; {@code NONE} carries a negated body):
     * missing/null selection is an {@code UNPROVABLE} path (incomplete domain).
     */
    record QuantifierExists(Selection selection, String elementVar, TypeRef elementType,
                            ConstraintObligation body) implements ConstraintObligation {

        public QuantifierExists {
            Guard.notNull(selection, "selection");
            Guard.notEmpty(elementVar, "elementVar");
            Guard.notNull(elementType, "elementType");
            Guard.notNull(body, "body");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof QuantifierExists other))
                return false;
            return selection.equals(other.selection) && elementVar.equals(other.elementVar)
                    && elementType.equals(other.elementType) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(selection, elementVar, elementType, body);
        }

        @Override
        public String toString() {
            return "QuantifierExists[selection=" + selection + ", elementVar=" + elementVar
                    + ", body=" + body + "]";
        }
    }

    /**
     * Lexical binding: the carried canonical value expression is bound to {@code name} in the body
     * scope. The value is carried as the canonical {@link ValueExpr} (already checked to contain no
     * opaque sub-expression by the lowerer).
     */
    record Let(String name, ValueExpr value, ConstraintObligation body) implements ConstraintObligation {

        public Let {
            Guard.notEmpty(name, "name");
            Guard.notNull(value, "value");
            Guard.notNull(body, "body");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Let other))
                return false;
            return name.equals(other.name) && value.equals(other.value) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, value, body);
        }

        @Override
        public String toString() {
            return "Let[name=" + name + ", value=" + value + ", body=" + body + "]";
        }
    }

    /**
     * Application of a named constraint set: substitution constructor of the proof IR. The lowerer
     * inlines the referenced set body from the same compiled model, so the lowerer itself never
     * emits this node; it exists for external proof engines.
     */
    record Ref(String setId, Map<String, ValueCarrier> args) implements ConstraintObligation {

        public Ref {
            Guard.notEmpty(setId, "setId");
            args = Map.copyOf(Guard.notNull(args, "args"));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Ref other))
                return false;
            return setId.equals(other.setId) && args.equals(other.args);
        }

        @Override
        public int hashCode() {
            return Objects.hash(setId, args);
        }

        @Override
        public String toString() {
            return "Ref[setId=" + setId + ", args=" + args + "]";
        }
    }

    /**
     * Single-object focus move; a selection, not a quantifier.
     */
    record Focus(String path, ConstraintObligation body) implements ConstraintObligation {

        public Focus {
            Guard.notEmpty(path, "path");
            Guard.notNull(body, "body");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Focus other))
                return false;
            return path.equals(other.path) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(path, body);
        }

        @Override
        public String toString() {
            return "Focus[path=" + path + ", body=" + body + "]";
        }
    }

    /**
     * Composite collection-check shell of the proof IR. The lowerer never emits it (a canonical
     * {@code CollectionCheck} rule lowers to exactly one {@link Size}/{@link Unique}/{@link Sorted}
     * /{@link Distinct} atom carrying the spec fields); the shell exists for external proof
     * engines that address checks as a unit.
     */
    record CollectionCheck(CollectionCheckSpec spec) implements ConstraintObligation {

        public CollectionCheck {
            Guard.notNull(spec, "spec");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof CollectionCheck other && spec.equals(other.spec));
        }

        @Override
        public int hashCode() {
            return spec.hashCode();
        }

        @Override
        public String toString() {
            return "CollectionCheck[" + spec + "]";
        }
    }

    /**
     * Element binder: binds {@code elementVar} over the domain carrier, projects {@code value},
     * optionally filtered by the {@code where} obligation (null when absent).
     */
    record Select(ValueCarrier domain, String elementVar, ValueCarrier value,
                  ConstraintObligation where) implements ConstraintObligation {

        public Select {
            Guard.notNull(domain, "domain");
            Guard.notEmpty(elementVar, "elementVar");
            Guard.notNull(value, "value");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Select other))
                return false;
            return domain.equals(other.domain) && elementVar.equals(other.elementVar)
                    && value.equals(other.value) && Objects.equals(where, other.where);
        }

        @Override
        public int hashCode() {
            return Objects.hash(domain, elementVar, value, where);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("Select[domain=").append(domain)
                    .append(", elementVar=").append(elementVar).append(", value=").append(value);
            if (where != null)
                sb.append(", where=").append(where);
            return sb.append(']').toString();
        }
    }

    /**
     * Composite aggregate shell of the proof IR. The lowerer emits the dedicated
     * {@link Sum}/{@link Count}/{@link Min}/{@link Max} atoms instead; the shell exists for
     * external proof engines.
     */
    record Aggregate(AggregateKind kind, ValueCarrier collection) implements ConstraintObligation {

        public Aggregate {
            Guard.notNull(kind, "kind");
            Guard.notNull(collection, "collection");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Aggregate other))
                return false;
            return kind == other.kind && collection.equals(other.collection);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, collection);
        }

        @Override
        public String toString() {
            return "Aggregate[kind=" + kind + ", collection=" + collection + "]";
        }
    }

    /**
     * External fact assumption; without a fact assumption the proof is
     * {@code UNPROVABLE(MISSING_FACT)} (assumption judgement is WI7 work).
     */
    record Fact(String name, List<ValueCarrier> args) implements ConstraintObligation {

        public Fact {
            Guard.notEmpty(name, "name");
            args = List.copyOf(Guard.notNull(args, "args"));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Fact other))
                return false;
            return name.equals(other.name) && args.equals(other.args);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, args);
        }

        @Override
        public String toString() {
            return "Fact[name=" + name + ", args=" + args + "]";
        }
    }

    // ----- atomic obligations -----

    /**
     * Path satisfies the presence policy ({@code EXISTS}/{@code NOT_NULL}/{@code NOT_BLANK}/
     * {@code NOT_EMPTY}).
     */
    record Present(String path, PresencePolicy policy) implements ConstraintObligation {

        public Present {
            Guard.notEmpty(path, "path");
            Guard.notNull(policy, "policy");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Present other))
                return false;
            return path.equals(other.path) && policy == other.policy;
        }

        @Override
        public int hashCode() {
            return Objects.hash(path, policy);
        }

        @Override
        public String toString() {
            return "Present[path=" + path + ", policy=" + policy + "]";
        }
    }

    /**
     * Path does not exist (distinct from null).
     */
    record Absent(String path) implements ConstraintObligation {

        public Absent {
            Guard.notEmpty(path, "path");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Absent other && path.equals(other.path));
        }

        @Override
        public int hashCode() {
            return path.hashCode();
        }

        @Override
        public String toString() {
            return "Absent[path=" + path + "]";
        }
    }

    /**
     * At least one of the paths satisfies {@code Present}.
     */
    record AnyPresent(List<String> paths) implements ConstraintObligation {

        public AnyPresent {
            paths = List.copyOf(requireNonEmpty(paths, "AnyPresent"));
        }

        public AnyPresent(String... paths) {
            this(List.of(paths));
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof AnyPresent other && paths.equals(other.paths));
        }

        @Override
        public int hashCode() {
            return paths.hashCode();
        }

        @Override
        public String toString() {
            return "AnyPresent" + paths;
        }
    }

    /**
     * Path is neither missing nor null.
     */
    record NotNull(String path) implements ConstraintObligation {

        public NotNull {
            Guard.notEmpty(path, "path");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof NotNull other && path.equals(other.path));
        }

        @Override
        public int hashCode() {
            return path.hashCode();
        }

        @Override
        public String toString() {
            return "NotNull[path=" + path + "]";
        }
    }

    /**
     * Value at the path matches the schema type reference.
     */
    record TypeOf(String path, TypeRef type) implements ConstraintObligation {

        public TypeOf {
            Guard.notEmpty(path, "path");
            Guard.notNull(type, "type");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof TypeOf other))
                return false;
            return path.equals(other.path) && type.equals(other.type);
        }

        @Override
        public int hashCode() {
            return Objects.hash(path, type);
        }

        @Override
        public String toString() {
            return "TypeOf[path=" + path + ", type=" + type + "]";
        }
    }

    /**
     * Value belongs to the given value set. Currently reachable via the canonical
     * {@code Compare(EQ, x, ListLiteral)} lowering; also part of the registry-defined proof-IR
     * capability surface (no direct canonical enum-membership emitter exists yet).
     */
    record In(String path, List<ValueCarrier> values) implements ConstraintObligation {

        public In {
            Guard.notEmpty(path, "path");
            values = List.copyOf(requireNonEmpty(values, "In"));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof In other))
                return false;
            return path.equals(other.path) && values.equals(other.values);
        }

        @Override
        public int hashCode() {
            return Objects.hash(path, values);
        }

        @Override
        public String toString() {
            return "In[path=" + path + ", values=" + values + "]";
        }
    }

    /**
     * Numeric/date range atom. Registry-defined proof-IR capability surface: no canonical emitter
     * exists yet (the canonical CompareOp set has only the six comparisons); verified by direct
     * construction. min/max are null-tolerant (an open side is unbounded).
     */
    record Range(String path, ValueCarrier min, ValueCarrier max) implements ConstraintObligation {

        public Range {
            Guard.notEmpty(path, "path");
            if (min == null && max == null)
                throw new IllegalArgumentException("Range must have a min or a max bound");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Range other))
                return false;
            return path.equals(other.path) && Objects.equals(min, other.min)
                    && Objects.equals(max, other.max);
        }

        @Override
        public int hashCode() {
            return Objects.hash(path, min, max);
        }

        @Override
        public String toString() {
            return "Range[path=" + path + ", min=" + min + ", max=" + max + "]";
        }
    }

    /**
     * String pattern match atom with fixed pattern semantics. Registry-defined proof-IR capability
     * surface: no canonical emitter exists yet; verified by direct construction.
     */
    record Regex(String path, String pattern) implements ConstraintObligation {

        public Regex {
            Guard.notEmpty(path, "path");
            Guard.notEmpty(pattern, "pattern");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Regex other))
                return false;
            return path.equals(other.path) && pattern.equals(other.pattern);
        }

        @Override
        public int hashCode() {
            return Objects.hash(path, pattern);
        }

        @Override
        public String toString() {
            return "Regex[path=" + path + ", pattern=" + pattern + "]";
        }
    }

    /**
     * Value equality; type/precision follow the schema.
     */
    record Eq(ValueCarrier left, ValueCarrier right) implements ConstraintObligation {

        public Eq {
            Guard.notNull(left, "left");
            Guard.notNull(right, "right");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Eq other))
                return false;
            return left.equals(other.left) && right.equals(other.right);
        }

        @Override
        public int hashCode() {
            return Objects.hash(left, right);
        }

        @Override
        public String toString() {
            return "Eq[left=" + left + ", right=" + right + "]";
        }
    }

    /**
     * Collection size comparison over the collection path; missing/null policy is explicit via
     * the enclosing quantifier/collection semantics (NOT_APPLICABLE for collection checks).
     */
    record Size(String collection, Integer minSize, Integer maxSize) implements ConstraintObligation {

        public Size {
            Guard.notEmpty(collection, "collection");
            if (minSize == null && maxSize == null)
                throw new IllegalArgumentException("Size must have a minSize or a maxSize bound");
            if (minSize != null && maxSize != null && minSize > maxSize)
                throw new IllegalArgumentException("Size minSize must not be greater than maxSize: "
                        + minSize + " > " + maxSize);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Size other))
                return false;
            return collection.equals(other.collection) && Objects.equals(minSize, other.minSize)
                    && Objects.equals(maxSize, other.maxSize);
        }

        @Override
        public int hashCode() {
            return Objects.hash(collection, minSize, maxSize);
        }

        @Override
        public String toString() {
            return "Size[collection=" + collection + ", minSize=" + minSize + ", maxSize=" + maxSize
                    + "]";
        }
    }

    /**
     * Uniqueness atom with explicit key/ignoreNull/keyMissing/equivalence policies
     * ({@code key == null} means identity uniqueness).
     */
    record Unique(String collection, ValueExpr key, boolean ignoreNull,
                  KeyMissingPolicy keyMissing, KeyEquivalence equivalence)
            implements ConstraintObligation {

        public Unique {
            Guard.notEmpty(collection, "collection");
            Guard.notNull(keyMissing, "keyMissing");
            Guard.notNull(equivalence, "equivalence");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Unique other))
                return false;
            return collection.equals(other.collection) && Objects.equals(key, other.key)
                    && ignoreNull == other.ignoreNull && keyMissing == other.keyMissing
                    && equivalence == other.equivalence;
        }

        @Override
        public int hashCode() {
            return Objects.hash(collection, key, ignoreNull, keyMissing, equivalence);
        }

        @Override
        public String toString() {
            return "Unique[collection=" + collection + ", key=" + key + ", ignoreNull=" + ignoreNull
                    + ", keyMissing=" + keyMissing + ", equivalence=" + equivalence + "]";
        }
    }

    /**
     * Sortedness atom with explicit comparator/direction/nullPolicy.
     */
    record Sorted(String collection, SortComparator comparator, SortDirection direction,
                  SortNullPolicy nullPolicy) implements ConstraintObligation {

        public Sorted {
            Guard.notEmpty(collection, "collection");
            Guard.notNull(comparator, "comparator");
            Guard.notNull(direction, "direction");
            Guard.notNull(nullPolicy, "nullPolicy");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Sorted other))
                return false;
            return collection.equals(other.collection) && comparator == other.comparator
                    && direction == other.direction && nullPolicy == other.nullPolicy;
        }

        @Override
        public int hashCode() {
            return Objects.hash(collection, comparator, direction, nullPolicy);
        }

        @Override
        public String toString() {
            return "Sorted[collection=" + collection + ", comparator=" + comparator + ", direction="
                    + direction + ", nullPolicy=" + nullPolicy + "]";
        }
    }

    /**
     * Identity uniqueness atom.
     */
    record Distinct(String collection) implements ConstraintObligation {

        public Distinct {
            Guard.notEmpty(collection, "collection");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Distinct other && collection.equals(other.collection));
        }

        @Override
        public int hashCode() {
            return collection.hashCode();
        }

        @Override
        public String toString() {
            return "Distinct[collection=" + collection + "]";
        }
    }

    /**
     * Arithmetic equality with explicit precision/rounding/tolerance (null means schema defaults).
     */
    record ArithEq(ValueCarrier left, ValueCarrier right, Integer precision, String rounding,
                   ValueCarrier tolerance) implements ConstraintObligation {

        public ArithEq {
            Guard.notNull(left, "left");
            Guard.notNull(right, "right");
            if (rounding != null && rounding.isEmpty())
                throw new IllegalArgumentException("rounding must not be empty when present");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof ArithEq other))
                return false;
            return left.equals(other.left) && right.equals(other.right)
                    && Objects.equals(precision, other.precision)
                    && Objects.equals(rounding, other.rounding)
                    && Objects.equals(tolerance, other.tolerance);
        }

        @Override
        public int hashCode() {
            return Objects.hash(left, right, precision, rounding, tolerance);
        }

        @Override
        public String toString() {
            return "ArithEq[left=" + left + ", right=" + right + ", precision=" + precision
                    + ", rounding=" + rounding + ", tolerance=" + tolerance + "]";
        }
    }

    /**
     * Pure predicate invariant carrying the canonical boolean expression.
     */
    record Invariant(BoolExpr expr) implements ConstraintObligation {

        public Invariant {
            Guard.notNull(expr, "expr");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Invariant other && expr.equals(other.expr));
        }

        @Override
        public int hashCode() {
            return expr.hashCode();
        }

        @Override
        public String toString() {
            return "Invariant[" + expr + "]";
        }
    }

    /**
     * State transition constraint. Registry-defined proof-IR capability surface: no canonical
     * emitter exists yet; verified by direct construction.
     */
    record Transition(ValueCarrier prev, ValueCarrier next, BoolExpr expr)
            implements ConstraintObligation {

        public Transition {
            Guard.notNull(prev, "prev");
            Guard.notNull(next, "next");
            Guard.notNull(expr, "expr");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Transition other))
                return false;
            return prev.equals(other.prev) && next.equals(other.next) && expr.equals(other.expr);
        }

        @Override
        public int hashCode() {
            return Objects.hash(prev, next, expr);
        }

        @Override
        public String toString() {
            return "Transition[prev=" + prev + ", next=" + next + ", expr=" + expr + "]";
        }
    }

    /**
     * Universal quantification over a dynamic schema. Registry-defined proof-IR capability
     * surface: no canonical emitter exists yet; verified by direct construction. All policy
     * fields are explicit strings so external engines can bind their own policy vocabularies.
     */
    record DynamicForAll(String schemaRef, String dataRef, List<String> keyFields,
                         boolean requiredFlag, List<String> policies, String onMissing,
                         String onMalformed) implements ConstraintObligation {

        public DynamicForAll {
            Guard.notEmpty(schemaRef, "schemaRef");
            Guard.notEmpty(dataRef, "dataRef");
            keyFields = List.copyOf(Guard.notNull(keyFields, "keyFields"));
            policies = List.copyOf(Guard.notNull(policies, "policies"));
            Guard.notEmpty(onMissing, "onMissing");
            Guard.notEmpty(onMalformed, "onMalformed");
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof DynamicForAll other))
                return false;
            return schemaRef.equals(other.schemaRef) && dataRef.equals(other.dataRef)
                    && keyFields.equals(other.keyFields) && requiredFlag == other.requiredFlag
                    && policies.equals(other.policies) && onMissing.equals(other.onMissing)
                    && onMalformed.equals(other.onMalformed);
        }

        @Override
        public int hashCode() {
            return Objects.hash(schemaRef, dataRef, keyFields, requiredFlag, policies, onMissing,
                    onMalformed);
        }

        @Override
        public String toString() {
            return "DynamicForAll[schemaRef=" + schemaRef + ", dataRef=" + dataRef + ", keyFields="
                    + keyFields + ", requiredFlag=" + requiredFlag + ", policies=" + policies
                    + ", onMissing=" + onMissing + ", onMalformed=" + onMalformed + "]";
        }
    }

    /**
     * Sum aggregate over the collection carrier; empty-collection/null semantics are explicit at
     * the proof engine.
     */
    record Sum(ValueCarrier collection) implements ConstraintObligation {

        public Sum {
            Guard.notNull(collection, "collection");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Sum other && collection.equals(other.collection));
        }

        @Override
        public int hashCode() {
            return collection.hashCode();
        }

        @Override
        public String toString() {
            return "Sum[collection=" + collection + "]";
        }
    }

    /**
     * Count aggregate over the collection carrier.
     */
    record Count(ValueCarrier collection) implements ConstraintObligation {

        public Count {
            Guard.notNull(collection, "collection");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Count other && collection.equals(other.collection));
        }

        @Override
        public int hashCode() {
            return collection.hashCode();
        }

        @Override
        public String toString() {
            return "Count[collection=" + collection + "]";
        }
    }

    /**
     * Min aggregate over the collection carrier.
     */
    record Min(ValueCarrier collection) implements ConstraintObligation {

        public Min {
            Guard.notNull(collection, "collection");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Min other && collection.equals(other.collection));
        }

        @Override
        public int hashCode() {
            return collection.hashCode();
        }

        @Override
        public String toString() {
            return "Min[collection=" + collection + "]";
        }
    }

    /**
     * Max aggregate over the collection carrier.
     */
    record Max(ValueCarrier collection) implements ConstraintObligation {

        public Max {
            Guard.notNull(collection, "collection");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Max other && collection.equals(other.collection));
        }

        @Override
        public int hashCode() {
            return collection.hashCode();
        }

        @Override
        public String toString() {
            return "Max[collection=" + collection + "]";
        }
    }

    /**
     * Declared derived property; opaque derived properties are {@code UNPROVABLE}.
     */
    record Derived(String name) implements ConstraintObligation {

        public Derived {
            Guard.notEmpty(name, "name");
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Derived other && name.equals(other.name));
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return "Derived[name=" + name + "]";
        }
    }

    private static <T> List<T> requireNonEmpty(List<T> values, String kind) {
        if (values == null)
            throw new IllegalArgumentException(kind + " parts must not be null");
        if (values.isEmpty())
            throw new IllegalArgumentException(kind + " must have at least one part");
        return values;
    }
}
