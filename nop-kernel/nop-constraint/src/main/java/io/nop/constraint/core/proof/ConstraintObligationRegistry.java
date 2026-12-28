/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ValueExpr;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The module-static default lowering-rule registry: one {@link LoweringRule} for every node kind
 * of the closed canonical AST (Rule 12 + BoolExpr 15 + ValueExpr 10 + CollectionCheckSpec 4 = 41
 * keys, design {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 3).
 *
 * <p>The key set is exactly the permitted subclasses of the four sealed interfaces;
 * {@link #requireCoverage()} fails fast when a key is missing, and the compiler turns a coverage
 * gap into a {@code CONSTRAINT_OBLIGATION_COVERAGE} compile error. A custom/extended registry can
 * be supplied via the public constructor (for example to override the rule of a single kind).</p>
 */
public final class ConstraintObligationRegistry {

    private static final List<Class<?>> COVERED_INTERFACES = List.of(
            ConstraintRule.class, BoolExpr.class, ValueExpr.class, CollectionCheckSpec.class);

    /**
     * Module-static default registry, built with all 41 lowering rules pre-registered.
     */
    public static final ConstraintObligationRegistry DEFAULT =
            new ConstraintObligationRegistry(defaultRules());

    private final Map<Class<?>, LoweringRule> rules;

    /**
     * Builds a registry from the given rules; the map is defensively copied. Coverage is NOT
     * validated here &mdash; call {@link #requireCoverage()} to validate (this allows tests to
     * build intentionally incomplete registries for the fail-fast negative).
     */
    public ConstraintObligationRegistry(Map<Class<?>, LoweringRule> rules) {
        if (rules == null)
            throw new IllegalArgumentException("rules must not be null");
        this.rules = new LinkedHashMap<>(rules);
    }

    /**
     * The registered rule of a node kind; null when the kind is not registered (a coverage gap).
     */
    public LoweringRule ruleFor(Class<?> nodeClass) {
        if (nodeClass == null)
            throw new IllegalArgumentException("nodeClass must not be null");
        return rules.get(nodeClass);
    }

    /**
     * The closed key set of this registry.
     */
    public Map<Class<?>, LoweringRule> rules() {
        return new LinkedHashMap<>(rules);
    }

    /**
     * All node kinds of the closed canonical AST that this registry does not cover.
     */
    public List<Class<?>> findMissingKeys() {
        List<Class<?>> missing = new java.util.ArrayList<>();
        for (Class<?> kind : canonicalKinds())
            if (!rules.containsKey(kind))
                missing.add(kind);
        return missing;
    }

    /**
     * Validates closure over the full canonical AST key set; throws when any node kind is
     * missing its unique lowering rule.
     */
    public void requireCoverage() {
        List<Class<?>> missing = findMissingKeys();
        if (!missing.isEmpty()) {
            StringBuilder sb = new StringBuilder(
                    "constraint obligation registry is missing lowering rules for: ");
            for (int i = 0; i < missing.size(); i++) {
                if (i > 0)
                    sb.append(", ");
                sb.append(missing.get(i).getName());
            }
            throw new IllegalStateException(sb.toString());
        }
    }

    /**
     * Every node kind of the four sealed canonical AST interfaces (the required key set).
     */
    public static List<Class<?>> canonicalKinds() {
        List<Class<?>> kinds = new java.util.ArrayList<>();
        for (Class<?> iface : COVERED_INTERFACES) {
            for (Class<?> sub : iface.getPermittedSubclasses())
                kinds.add(sub);
        }
        return kinds;
    }

    private static Map<Class<?>, LoweringRule> defaultRules() {
        // every key maps to the same total dispatcher; the dispatcher routes by node type to the
        // kind-specific lowering logic of ConstraintObligationLowerer
        LoweringRule rule = (node, ctx) -> ctx.lowerNode(node);
        Map<Class<?>, LoweringRule> map = new LinkedHashMap<>();
        for (Class<?> kind : canonicalKinds())
            map.put(kind, rule);
        return map;
    }
}
