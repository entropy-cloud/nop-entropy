/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import java.util.List;
import java.util.Map;

/**
 * Public entry for programmatic construction of a {@link ConstraintModelDraft}; it does not go
 * through XML and never produces a {@link ConstraintDslModel}.
 *
 * <p>The draft is not the canonical plan: it must be validated by the compiler (roadmap WI2) before
 * a {@link ConstraintModel} exists, so this builder deliberately has no method returning
 * {@code ConstraintModel}. Because the canonical node constructors and factories are package-private,
 * this class also exposes the public static node factories used by callers outside
 * {@code io.nop.constraint.model}. See {@code ai-dev/design/nop-constraint/01-architecture-baseline.md}
 * sections 1 and 2.</p>
 */
public class ConstraintModelBuilder {

    private final ConstraintModelDraft draft = new ConstraintModelDraft();

    public ConstraintModelBuilder() {
    }

    // ----- model level assembly -----

    public ConstraintModelBuilder targetType(String targetType) {
        draft.setTargetType(targetType);
        return this;
    }

    public ConstraintModelBuilder schema(String schema) {
        draft.setSchema(schema);
        return this;
    }

    public ConstraintModelBuilder source(SourceRef source) {
        draft.setSource(source);
        return this;
    }

    public ConstraintModelBuilder rootRule(ConstraintRule rootRule) {
        draft.setRootRule(rootRule);
        return this;
    }

    public ConstraintModelBuilder param(String name, Object value) {
        draft.putParam(name, value);
        return this;
    }

    public ConstraintModelBuilder factDecl(ConstraintFactDecl factDecl) {
        draft.addFactDeclaration(factDecl);
        return this;
    }

    public ConstraintModelBuilder derivedProperty(ConstraintDerivedProperty derivedProperty) {
        draft.addDerivedProperty(derivedProperty);
        return this;
    }

    /**
     * Adds a constraint set built from the given pieces and returns it, so a
     * {@link ConstraintRule.Ref} can reference the set id.
     */
    public ConstraintModelBuilder addConstraintSet(String id, TypeRef subjectType,
                                                   Map<String, Object> params, List<ConstraintRule> rules) {
        draft.addConstraintSet(ConstraintSet.of(id, subjectType, params, rules));
        return this;
    }

    /**
     * Builds a fresh {@link ConstraintModelDraft} snapshot of everything configured so far. The
     * snapshot is unfrozen; freezing is an explicit caller/compiler decision via
     * {@link ConstraintModelDraft#freeze(boolean)}.
     */
    public ConstraintModelDraft build() {
        ConstraintModelDraft result = new ConstraintModelDraft();
        if (draft.getTargetType() != null)
            result.setTargetType(draft.getTargetType());
        if (draft.getSchema() != null)
            result.setSchema(draft.getSchema());
        if (draft.getSource() != null)
            result.setSource(draft.getSource());
        if (draft.getRootRule() != null)
            result.setRootRule(draft.getRootRule());
        for (Map.Entry<String, Object> entry : draft.getParams().entrySet())
            result.putParam(entry.getKey(), entry.getValue());
        for (ConstraintFactDecl factDecl : draft.getFactDeclarations())
            result.addFactDeclaration(factDecl);
        for (ConstraintDerivedProperty property : draft.getDerivedProperties())
            result.addDerivedProperty(property);
        for (ConstraintSet set : draft.getConstraintSets())
            result.addConstraintSet(set);
        return result;
    }

    // ----- subjects -----

    public static ConstraintSubject subject(ConstraintSubjectRef ref, TypeRef declaredType,
                                            SubjectCardinality cardinality) {
        return ConstraintSubject.of(ref, declaredType, cardinality);
    }

    public static ConstraintSubjectRef.Path pathSubject(ValueExpr expr) {
        return ConstraintSubjectRef.Path.of(expr);
    }

    // ----- plan-level declarations -----

    public static ConstraintFactDecl factDecl(String name, List<String> argTypes, TypeRef resultType,
                                              boolean async) {
        return ConstraintFactDecl.of(name, argTypes, resultType, async);
    }

    public static ConstraintDerivedProperty derivedProperty(String name, TypeRef sourceType,
                                                            TypeRef resultType, ValueExpr expr,
                                                            List<String> dependencies, boolean opaque) {
        return ConstraintDerivedProperty.of(name, sourceType, resultType, expr, dependencies, opaque);
    }

    // ----- collection check specs -----

    public static CollectionCheckSpec.Size sizeSpec(Integer minSize, Integer maxSize) {
        return CollectionCheckSpec.Size.of(minSize, maxSize);
    }

    public static UniqueSpec uniqueSpec(ValueExpr key, boolean ignoreNull, KeyMissingPolicy keyMissing,
                                        KeyEquivalence equivalence) {
        return UniqueSpec.of(key, ignoreNull, keyMissing, equivalence);
    }

    public static SortedSpec sortedSpec(SortComparator comparator, SortDirection direction,
                                        SortNullPolicy nullPolicy) {
        return SortedSpec.of(comparator, direction, nullPolicy);
    }

    public static CollectionCheckSpec.Unique uniqueCheck(UniqueSpec spec) {
        return CollectionCheckSpec.Unique.of(spec);
    }

    public static CollectionCheckSpec.Sorted sortedCheck(SortedSpec spec) {
        return CollectionCheckSpec.Sorted.of(spec);
    }

    public static CollectionCheckSpec.Distinct distinctCheck() {
        return CollectionCheckSpec.Distinct.INSTANCE;
    }

    public static ConstraintRule.CollectionCheck collectionCheck(CollectionCheckSpec spec) {
        return ConstraintRule.CollectionCheck.of(spec);
    }

    // ----- rule nodes -----

    public static ConstraintRule.Check check(BoolExpr expr) {
        return ConstraintRule.Check.of(expr);
    }

    /**
     * A check node carrying authored metadata (roadmap WI13). Null fields keep the engine
     * fallback diagnostic behavior.
     */
    public static ConstraintRule.Check check(BoolExpr expr, String constraintId, String code,
                                             String messageKey, ConstraintSeverity severity) {
        return ConstraintRule.Check.of(expr, constraintId, code, messageKey, severity);
    }

    public static ConstraintRule.AllOf allOf(List<ConstraintRule> rules) {
        return ConstraintRule.AllOf.of(rules);
    }

    public static ConstraintRule.AllOf allOf(ConstraintRule... rules) {
        return ConstraintRule.AllOf.of(List.of(rules));
    }

    public static ConstraintRule.AnyOf anyOf(List<ConstraintRule> rules) {
        return ConstraintRule.AnyOf.of(rules);
    }

    public static ConstraintRule.AnyOf anyOf(ConstraintRule... rules) {
        return ConstraintRule.AnyOf.of(List.of(rules));
    }

    public static ConstraintRule.ExactlyOne exactlyOne(List<ConstraintRule> rules) {
        return ConstraintRule.ExactlyOne.of(rules);
    }

    public static ConstraintRule.ExactlyOne exactlyOne(ConstraintRule... rules) {
        return ConstraintRule.ExactlyOne.of(List.of(rules));
    }

    public static ConstraintRule.Not notRule(ConstraintRule rule) {
        return ConstraintRule.Not.of(rule);
    }

    public static ConstraintRule.When whenRule(BoolExpr guard, ConstraintRule body) {
        return ConstraintRule.When.of(guard, body);
    }

    public static ConstraintRule.Cases.GuardedRule guarded(BoolExpr guard, ConstraintRule body) {
        return ConstraintRule.Cases.GuardedRule.of(guard, body);
    }

    public static ConstraintRule.Cases cases(List<ConstraintRule.Cases.GuardedRule> branches,
                                             ConstraintRule elseRule) {
        return ConstraintRule.Cases.of(branches, elseRule);
    }

    public static ConstraintRule.Let letRule(String name, ValueExpr value, ConstraintRule body) {
        return ConstraintRule.Let.of(name, value, body);
    }

    public static ConstraintRule.Ref ref(String setId, Map<String, ValueExpr> args) {
        return ConstraintRule.Ref.of(setId, args);
    }

    public static ConstraintRule.Focus focus(ValueExpr target, ConstraintRule body) {
        return ConstraintRule.Focus.of(target, body);
    }

    public static ConstraintRule.ForEach forEach(ValueExpr collection, String elementVar, String indexVar,
                                                 ConstraintRule body) {
        return ConstraintRule.ForEach.of(collection, elementVar, indexVar, body);
    }

    // ----- boolean expression nodes -----

    public static BoolExpr.Literal boolLit(Boolean value) {
        return BoolExpr.Literal.of(value);
    }

    public static BoolExpr.Var boolVar(String name) {
        return BoolExpr.Var.of(name);
    }

    public static BoolExpr.FactBool factBool(String name, List<ValueExpr> args) {
        return BoolExpr.FactBool.of(name, args);
    }

    public static BoolExpr.Nav boolNav(ValueExpr target, PathSegment segment) {
        return BoolExpr.Nav.of(target, segment);
    }

    public static BoolExpr.Compare compare(CompareOp op, ValueExpr left, ValueExpr right) {
        return BoolExpr.Compare.of(op, left, right);
    }

    public static BoolExpr.And and(List<BoolExpr> terms) {
        return BoolExpr.And.of(terms);
    }

    public static BoolExpr.And and(BoolExpr... terms) {
        return BoolExpr.And.of(List.of(terms));
    }

    public static BoolExpr.Or or(List<BoolExpr> terms) {
        return BoolExpr.Or.of(terms);
    }

    public static BoolExpr.Or or(BoolExpr... terms) {
        return BoolExpr.Or.of(List.of(terms));
    }

    public static BoolExpr.Not not(BoolExpr operand) {
        return BoolExpr.Not.of(operand);
    }

    public static BoolExpr.IsPresent isPresent(ValueExpr target, PresencePolicy policy) {
        return BoolExpr.IsPresent.of(target, policy);
    }

    public static BoolExpr.IsNull isNull(ValueExpr target) {
        return BoolExpr.IsNull.of(target);
    }

    public static BoolExpr.IsMissing isMissing(ValueExpr target) {
        return BoolExpr.IsMissing.of(target);
    }

    public static BoolExpr.TypeOf typeOf(ValueExpr target, TypeRef type) {
        return BoolExpr.TypeOf.of(target, type);
    }

    public static BoolExpr.Quantifier quantifier(QuantifierKind kind, ValueExpr domain, String elementVar,
                                                 TypeRef elementType, BoolExpr body) {
        return BoolExpr.Quantifier.of(ConstraintQuantifier.of(kind, domain, elementVar, elementType, body));
    }

    public static BoolExpr.AggregateCompare aggregateCompare(AggregateKind kind, ValueExpr collection,
                                                             CompareOp op, ValueExpr rhs) {
        return BoolExpr.AggregateCompare.of(kind, collection, op, rhs);
    }

    public static BoolExpr.OpaqueExpr opaqueBool(String source, TypeRef resultType) {
        return BoolExpr.OpaqueExpr.of(source, resultType);
    }

    // ----- value expression nodes -----

    public static ValueExpr.Literal lit(Object value) {
        return ValueExpr.Literal.of(value);
    }

    public static ValueExpr.Var valVar(String name) {
        return ValueExpr.Var.of(name);
    }

    public static ValueExpr.Derived derived(String name) {
        return ValueExpr.Derived.of(name);
    }

    public static ValueExpr.Nav valNav(ValueExpr target, PathSegment segment) {
        return ValueExpr.Nav.of(target, segment);
    }

    public static ValueExpr.Arith arith(ArithOp op, ValueExpr left, ValueExpr right) {
        return ValueExpr.Arith.of(op, left, right);
    }

    public static ValueExpr.Select select(ValueExpr domain, String elementVar, ValueExpr value,
                                          BoolExpr where) {
        return ValueExpr.Select.of(domain, elementVar, value, where);
    }

    public static ValueExpr.Aggregate aggregate(AggregateKind kind, ValueExpr collection) {
        return ValueExpr.Aggregate.of(kind, collection);
    }

    public static ValueExpr.ListLiteral listLiteral(List<ValueExpr> items) {
        return ValueExpr.ListLiteral.of(items);
    }

    public static ValueExpr.ListLiteral listLiteral(ValueExpr... items) {
        return ValueExpr.ListLiteral.of(List.of(items));
    }

    public static ValueExpr.FactCall factCall(String name, List<ValueExpr> args, TypeRef resultType) {
        return ValueExpr.FactCall.of(name, args, resultType);
    }

    public static ValueExpr.OpaqueExpr opaqueValue(String source, TypeRef resultType) {
        return ValueExpr.OpaqueExpr.of(source, resultType);
    }

    // ----- path segments -----

    public static PathSegment.Property prop(String name) {
        return PathSegment.Property.of(name);
    }

    public static PathSegment.Index idx(ValueExpr index) {
        return PathSegment.Index.of(index);
    }

    public static PathSegment.Key key(ValueExpr key) {
        return PathSegment.Key.of(key);
    }
}
