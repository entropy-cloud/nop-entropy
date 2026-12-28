/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintDerivedProperty;
import io.nop.constraint.model.ConstraintFactDecl;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.ValueExpr;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Assigns stable {@code obligationId}s and {@link Origin} chains over a compiled canonical model.
 *
 * <p>Assignment is a deterministic depth-first walk in canonical order (list indices, never hash
 * iteration), so compiling the same resource twice yields equal id sets, and structurally equal
 * nodes at different positions keep distinct ids. The id IS the structural path of the node
 * (e.g. {@code root.allOf[1].check}, {@code set:<id>.rule[0]}), which makes stability testable
 * without any registry state.</p>
 *
 * <p>Roles: canonical rules are {@link OriginRole#RULE}; {@code CollectionCheck} rules are
 * {@link OriginRole#COLLECTION_CHECK}; {@code When}/{@code Cases} guard expressions are
 * {@link OriginRole#GUARD}; boolean quantifiers are {@link OriginRole#QUANTIFIER}; constraint sets
 * are {@link OriginRole#REF_DEFINITION} and their {@code Ref} use sites are
 * {@link OriginRole#REF_USE} with {@code parent} pointing at the definition origin; facts,
 * derived properties and set params are {@code FACT}/{@code DERIVED}/{@code PARAM}. The
 * {@link OriginRole#GENERATED} role is produced by {@link ProofTracer} for obligations the
 * lowerer synthesizes without an authored counterpart; the canonical AST itself contains no
 * compiler-synthesized rule nodes in v1 (the DSL lowerer maps authored nodes one-to-one), which is
 * the documented policy for this role's v1 producer.</p>
 */
public final class TraceIndexBuilder {

    private TraceIndexBuilder() {
    }

    /**
     * Builds the trace index of a compiled model.
     */
    public static TraceIndex build(ConstraintModel model) {
        if (model == null)
            throw new IllegalArgumentException("model must not be null");
        TraceIndex.Builder builder = TraceIndex.builder();
        SourceRef source = model.source();

        // definitions first, so Ref use sites can link their parent chain
        Map<String, Origin> definitions = new HashMap<>();
        List<ConstraintSet> sets = model.constraintSets();
        for (int i = 0; i < sets.size(); i++) {
            ConstraintSet set = sets.get(i);
            Origin definition = new Origin(OriginRole.REF_DEFINITION, source,
                    "set:" + set.id(), null);
            definitions.put(set.id(), definition);
            builder.add(set, definition.nodeId(), definition);

            List<String> paramNames = List.copyOf(set.params().keySet());
            for (int p = 0; p < paramNames.size(); p++) {
                String param = paramNames.get(p);
                String path = definition.nodeId() + "#" + param;
                builder.add(new ParamRef(set.id(), param), path,
                        new Origin(OriginRole.PARAM, source, path, definition));
            }
            for (int r = 0; r < set.rules().size(); r++)
                walkRule(set.rules().get(r), definition.nodeId() + ".rule[" + r + "]", definition,
                        source, definitions, builder);
        }

        List<ConstraintFactDecl> facts = model.factDeclarations();
        for (int i = 0; i < facts.size(); i++) {
            ConstraintFactDecl fact = facts.get(i);
            String path = "fact:" + fact.name();
            builder.add(fact, path, new Origin(OriginRole.FACT, source, path, null));
        }
        List<ConstraintDerivedProperty> derived = model.derivedProperties();
        for (int i = 0; i < derived.size(); i++) {
            ConstraintDerivedProperty property = derived.get(i);
            String path = "derived:" + property.name();
            builder.add(property, path, new Origin(OriginRole.DERIVED, source, path, null));
        }

        walkRule(model.rootRule(), "root", null, source, definitions, builder);
        return builder.build();
    }

    /**
     * Identity key of a set parameter (parameters carry no AST node of their own).
     */
    public record ParamRef(String setId, String param) {
    }

    private static void walkRule(ConstraintRule rule, String path, Origin parent, SourceRef source,
                                 Map<String, Origin> definitions, TraceIndex.Builder builder) {
        if (rule instanceof ConstraintRule.Check node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkBool(node.expr(), path + ".expr", origin, source, builder);
        } else if (rule instanceof ConstraintRule.AllOf node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkRules(node.rules(), path, "allOf", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.AnyOf node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkRules(node.rules(), path, "anyOf", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.ExactlyOne node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkRules(node.rules(), path, "exactlyOne", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.Not node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkRule(node.rule(), path + ".not[0]", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.When node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            Origin guard = new Origin(OriginRole.GUARD, source, path + ".guard", origin);
            builder.add(node.guard(), guard.nodeId(), guard);
            walkBool(node.guard(), guard.nodeId(), guard, source, builder);
            walkRule(node.body(), path + ".body", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.Cases node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            List<ConstraintRule.Cases.GuardedRule> branches = node.branches();
            for (int i = 0; i < branches.size(); i++) {
                ConstraintRule.Cases.GuardedRule branch = branches.get(i);
                Origin guard = new Origin(OriginRole.GUARD, source,
                        path + ".branch[" + i + "].guard", origin);
                builder.add(branch.guard(), guard.nodeId(), guard);
                walkBool(branch.guard(), guard.nodeId(), guard, source, builder);
                walkRule(branch.body(), path + ".branch[" + i + "].body", origin, source,
                        definitions, builder);
            }
            if (node.elseRule() != null)
                walkRule(node.elseRule(), path + ".else", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.Let node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkValue(node.value(), path + ".let.value", origin, source, builder);
            walkRule(node.body(), path + ".body", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.Ref node) {
            // use site; the parent chain links the referenced set definition (null only when the
            // referenced set does not exist in this model, which the compiler validation rejects
            // for compiled models)
            Origin definition = definitions.get(node.setId());
            Origin origin = new Origin(OriginRole.REF_USE, source, path, definition);
            builder.add(rule, path, origin);
        } else if (rule instanceof ConstraintRule.Focus node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkRule(node.body(), path + ".body", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.ForEach node) {
            Origin origin = new Origin(OriginRole.RULE, source, path, parent);
            builder.add(rule, path, origin);
            walkRule(node.body(), path + ".body", origin, source, definitions, builder);
        } else if (rule instanceof ConstraintRule.CollectionCheck node) {
            Origin origin = new Origin(OriginRole.COLLECTION_CHECK, source, path, parent);
            builder.add(rule, path, origin);
            walkSpec(node.spec(), path + ".spec", origin, source, builder);
        } else {
            throw new IllegalStateException(
                    "Unknown ConstraintRule AST node kind: " + rule.getClass().getName());
        }
    }

    private static void walkRules(List<ConstraintRule> rules, String basePath, String kind,
                                  Origin parent, SourceRef source, Map<String, Origin> definitions,
                                  TraceIndex.Builder builder) {
        for (int i = 0; i < rules.size(); i++)
            walkRule(rules.get(i), basePath + "." + kind + "[" + i + "]", parent, source,
                    definitions, builder);
    }

    /**
     * Walks a boolean expression; only nodes that are diagnosable in their own right (quantifiers)
     * receive a trace entry, nested quantifiers inside values/comparisons are still found.
     */
    private static void walkBool(BoolExpr expr, String path, Origin parent, SourceRef source,
                                 TraceIndex.Builder builder) {
        if (expr instanceof BoolExpr.And node) {
            List<BoolExpr> terms = node.terms();
            for (int i = 0; i < terms.size(); i++)
                walkBool(terms.get(i), path + ".and[" + i + "]", parent, source, builder);
        } else if (expr instanceof BoolExpr.Or node) {
            List<BoolExpr> terms = node.terms();
            for (int i = 0; i < terms.size(); i++)
                walkBool(terms.get(i), path + ".or[" + i + "]", parent, source, builder);
        } else if (expr instanceof BoolExpr.Not node) {
            walkBool(node.operand(), path + ".not", parent, source, builder);
        } else if (expr instanceof BoolExpr.Quantifier node) {
            Origin origin = new Origin(OriginRole.QUANTIFIER, source, path, parent);
            builder.add(expr, path, origin);
            walkBool(node.quantifier().body(), path + ".body", origin, source, builder);
        } else if (expr instanceof BoolExpr.Compare node) {
            walkValue(node.left(), path + ".left", parent, source, builder);
            walkValue(node.right(), path + ".right", parent, source, builder);
        } else if (expr instanceof BoolExpr.AggregateCompare node) {
            walkValue(node.collection(), path + ".collection", parent, source, builder);
        }
        // remaining boolean kinds carry no traceable child expression
    }

    /**
     * Walks a value expression to find nested quantifier-bearing sub-expressions (select filters).
     */
    private static void walkValue(ValueExpr value, String path, Origin parent, SourceRef source,
                                  TraceIndex.Builder builder) {
        if (value instanceof ValueExpr.Select node) {
            walkValue(node.domain(), path + ".domain", parent, source, builder);
            if (node.where() != null)
                walkBool(node.where(), path + ".where", parent, source, builder);
        } else if (value instanceof ValueExpr.Aggregate node) {
            walkValue(node.collection(), path + ".collection", parent, source, builder);
        } else if (value instanceof ValueExpr.Arith node) {
            walkValue(node.left(), path + ".left", parent, source, builder);
            walkValue(node.right(), path + ".right", parent, source, builder);
        } else if (value instanceof ValueExpr.Nav node) {
            walkValue(node.target(), path + ".target", parent, source, builder);
        }
        // remaining value kinds carry no traceable child expression
    }

    private static void walkSpec(CollectionCheckSpec spec, String path, Origin parent,
                                 SourceRef source, TraceIndex.Builder builder) {
        if (spec instanceof CollectionCheckSpec.Unique node)
            walkValue(node.spec().key(), path + ".key", parent, source, builder);
        // remaining collection check kinds carry no traceable child expression
    }
}
