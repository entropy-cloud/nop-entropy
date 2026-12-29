/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Closed rule AST of the canonical constraint plan.
 *
 * <p>{@code Check} is the only atomic assertion. {@code Not} only accepts pure predicates; purity is
 * NOT enforced at the type level here (type-level enforcement is compiler work, roadmap WI2).
 * Composition semantics (four-valued tables) are engine work (roadmap WI3); WI1 defines the
 * immutable node types only. See {@code ai-dev/design/nop-constraint/02-model-semantics.md}
 * section 3.</p>
 *
 * <p>Variant constructors and static factories are package-private: outside this package the nodes
 * are only reachable through a {@link ConstraintModelDraft} built by the
 * {@link ConstraintModelBuilder} (and later, the compiler).</p>
 */
public sealed interface ConstraintRule permits ConstraintRule.Check, ConstraintRule.AllOf,
        ConstraintRule.AnyOf, ConstraintRule.ExactlyOne, ConstraintRule.Not, ConstraintRule.When,
        ConstraintRule.Cases, ConstraintRule.Let, ConstraintRule.Ref, ConstraintRule.Focus,
        ConstraintRule.ForEach, ConstraintRule.CollectionCheck {

    /**
     * The only atomic rule: assert a boolean expression on the current focus.
     *
     * <p>Authored metadata (roadmap WI13): {@code constraintId}/{@code code}/{@code messageKey}/
     * {@code severity} carry the authoring surface declarations of the {@code check} node (or the
     * enclosing {@code constraint} node it inherits undeclared attributes from). All fields are
     * nullable: a check without authored metadata keeps the engine fallback diagnostic
     * ({@code nop.constraint.check}, ERROR severity, null constraintId).</p>
     */
    final class Check implements ConstraintRule {

        private final BoolExpr expr;
        private final String constraintId;
        private final String code;
        private final String messageKey;
        private final ConstraintSeverity severity;

        Check(BoolExpr expr) {
            this(expr, null, null, null, null);
        }

        Check(BoolExpr expr, String constraintId, String code, String messageKey,
              ConstraintSeverity severity) {
            this.expr = Guard.notNull(expr, "expr");
            this.constraintId = constraintId;
            this.code = code;
            this.messageKey = messageKey;
            this.severity = severity;
        }

        static Check of(BoolExpr expr) {
            return new Check(expr);
        }

        static Check of(BoolExpr expr, String constraintId, String code, String messageKey,
                        ConstraintSeverity severity) {
            return new Check(expr, constraintId, code, messageKey, severity);
        }

        public BoolExpr expr() {
            return expr;
        }

        /**
         * The authored {@code id} of the owning constraint node, or null when no id is declared.
         */
        public String constraintId() {
            return constraintId;
        }

        /**
         * The authored stable error code, or null when the engine keeps its fallback code.
         */
        public String code() {
            return code;
        }

        /**
         * The authored {@code message} (i18n key or template fallback), or null when the engine
         * uses the resolved code as the message key.
         */
        public String messageKey() {
            return messageKey;
        }

        /**
         * The authored severity, or null for the engine default ERROR.
         */
        public ConstraintSeverity severity() {
            return severity;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Check && expr.equals(((Check) o).expr)
                    && Objects.equals(constraintId, ((Check) o).constraintId)
                    && Objects.equals(code, ((Check) o).code)
                    && Objects.equals(messageKey, ((Check) o).messageKey)
                    && severity == ((Check) o).severity);
        }

        @Override
        public int hashCode() {
            return Objects.hash(expr, constraintId, code, messageKey, severity);
        }

        @Override
        public String toString() {
            if (constraintId == null && code == null && messageKey == null && severity == null)
                return "Check[" + expr + "]";
            return "Check[constraintId=" + constraintId + ", code=" + code
                    + ", messageKey=" + messageKey + ", severity=" + severity + ", expr=" + expr
                    + "]";
        }
    }

    /**
     * Conjunction of rules: any violated child wins, unknown is not silently degraded.
     */
    final class AllOf implements ConstraintRule {

        private final List<ConstraintRule> rules;

        AllOf(List<ConstraintRule> rules) {
            this.rules = List.copyOf(Guard.notNull(rules, "rules"));
        }

        static AllOf of(List<ConstraintRule> rules) {
            return new AllOf(rules);
        }

        public List<ConstraintRule> rules() {
            return rules;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof AllOf && rules.equals(((AllOf) o).rules));
        }

        @Override
        public int hashCode() {
            return rules.hashCode();
        }

        @Override
        public String toString() {
            return "AllOf" + rules;
        }
    }

    /**
     * Disjunction of rules; failure diagnostics must keep each branch cause.
     */
    final class AnyOf implements ConstraintRule {

        private final List<ConstraintRule> rules;

        AnyOf(List<ConstraintRule> rules) {
            this.rules = List.copyOf(Guard.notNull(rules, "rules"));
        }

        static AnyOf of(List<ConstraintRule> rules) {
            return new AnyOf(rules);
        }

        public List<ConstraintRule> rules() {
            return rules;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof AnyOf && rules.equals(((AnyOf) o).rules));
        }

        @Override
        public int hashCode() {
            return rules.hashCode();
        }

        @Override
        public String toString() {
            return "AnyOf" + rules;
        }
    }

    /**
     * Exactly one of the rules must be satisfied; failure diagnostics must distinguish zero-satisfied
     * from multi-satisfied.
     */
    final class ExactlyOne implements ConstraintRule {

        private final List<ConstraintRule> rules;

        ExactlyOne(List<ConstraintRule> rules) {
            this.rules = List.copyOf(Guard.notNull(rules, "rules"));
        }

        static ExactlyOne of(List<ConstraintRule> rules) {
            return new ExactlyOne(rules);
        }

        public List<ConstraintRule> rules() {
            return rules;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof ExactlyOne && rules.equals(((ExactlyOne) o).rules));
        }

        @Override
        public int hashCode() {
            return rules.hashCode();
        }

        @Override
        public String toString() {
            return "ExactlyOne" + rules;
        }
    }

    /**
     * Negation. Only pure predicates are semantically allowed; purity is a compiler check (WI2),
     * not a type-level constraint here.
     */
    final class Not implements ConstraintRule {

        private final ConstraintRule rule;

        Not(ConstraintRule rule) {
            this.rule = Guard.notNull(rule, "rule");
        }

        static Not of(ConstraintRule rule) {
            return new Not(rule);
        }

        public ConstraintRule rule() {
            return rule;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Not && rule.equals(((Not) o).rule));
        }

        @Override
        public int hashCode() {
            return rule.hashCode();
        }

        @Override
        public String toString() {
            return "Not[" + rule + "]";
        }
    }

    /**
     * Guarded rule: {@code guard=false} is {@code NOT_APPLICABLE}, {@code guard=UNKNOWN} is
     * {@code UNKNOWN}, otherwise the body result.
     */
    final class When implements ConstraintRule {

        private final BoolExpr guard;
        private final ConstraintRule body;

        When(BoolExpr guard, ConstraintRule body) {
            this.guard = Guard.notNull(guard, "guard");
            this.body = Guard.notNull(body, "body");
        }

        static When of(BoolExpr guard, ConstraintRule body) {
            return new When(guard, body);
        }

        public BoolExpr guard() {
            return guard;
        }

        public ConstraintRule body() {
            return body;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof When))
                return false;
            When other = (When) o;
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
     * Branch selection: at most one guard may be true; a false-less match falls back to the optional
     * {@code elseRule} (null when absent).
     */
    final class Cases implements ConstraintRule {

        private final List<GuardedRule> branches;
        private final ConstraintRule elseRule;

        Cases(List<GuardedRule> branches, ConstraintRule elseRule) {
            this.branches = List.copyOf(Guard.notNull(branches, "branches"));
            this.elseRule = elseRule;
        }

        static Cases of(List<GuardedRule> branches, ConstraintRule elseRule) {
            return new Cases(branches, elseRule);
        }

        public List<GuardedRule> branches() {
            return branches;
        }

        /**
         * The optional fallback rule; null when the cases have no else branch.
         */
        public ConstraintRule elseRule() {
            return elseRule;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Cases))
                return false;
            Cases other = (Cases) o;
            return branches.equals(other.branches) && Objects.equals(elseRule, other.elseRule);
        }

        @Override
        public int hashCode() {
            return Objects.hash(branches, elseRule);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("Cases[branches=").append(branches.size());
            if (elseRule != null)
                sb.append(", else=").append(elseRule);
            return sb.append(']').toString();
        }

        /**
         * One guarded branch of a {@code Cases} rule.
         */
        public static final class GuardedRule {

            private final BoolExpr guard;
            private final ConstraintRule body;

            GuardedRule(BoolExpr guard, ConstraintRule body) {
                this.guard = Guard.notNull(guard, "guard");
                this.body = Guard.notNull(body, "body");
            }

            static GuardedRule of(BoolExpr guard, ConstraintRule body) {
                return new GuardedRule(guard, body);
            }

            public BoolExpr guard() {
                return guard;
            }

            public ConstraintRule body() {
                return body;
            }

            @Override
            public boolean equals(Object o) {
                if (this == o)
                    return true;
                if (!(o instanceof GuardedRule))
                    return false;
                GuardedRule other = (GuardedRule) o;
                return guard.equals(other.guard) && body.equals(other.body);
            }

            @Override
            public int hashCode() {
                return Objects.hash(guard, body);
            }

            @Override
            public String toString() {
                return "GuardedRule[guard=" + guard + ", body=" + body + "]";
            }
        }
    }

    /**
     * Lexical binding of a value to a name for the body scope.
     */
    final class Let implements ConstraintRule {

        private final String name;
        private final ValueExpr value;
        private final ConstraintRule body;

        Let(String name, ValueExpr value, ConstraintRule body) {
            this.name = Guard.notNull(name, "name");
            this.value = Guard.notNull(value, "value");
            this.body = Guard.notNull(body, "body");
        }

        static Let of(String name, ValueExpr value, ConstraintRule body) {
            return new Let(name, value, body);
        }

        public String name() {
            return name;
        }

        public ValueExpr value() {
            return value;
        }

        public ConstraintRule body() {
            return body;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Let))
                return false;
            Let other = (Let) o;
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
     * Application of a named {@link ConstraintSet} on the current focus; args are evaluated in the
     * caller scope. The v1 ref graph must be acyclic.
     */
    final class Ref implements ConstraintRule {

        private final String setId;
        private final Map<String, ValueExpr> args;

        Ref(String setId, Map<String, ValueExpr> args) {
            this.setId = Guard.notNull(setId, "setId");
        this.args = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(Guard.notNull(args, "args")));
        }

        static Ref of(String setId, Map<String, ValueExpr> args) {
            return new Ref(setId, args);
        }

        public String setId() {
            return setId;
        }

        public Map<String, ValueExpr> args() {
            return args;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Ref))
                return false;
            Ref other = (Ref) o;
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
     * Single-object focus move: moves {@code $this} to {@code target}, prefixes diagnostic paths and
     * keeps the target type. Missing/null target is {@code NOT_APPLICABLE}, non-object is
     * {@code UNKNOWN}; it is a selection, not a quantifier.
     */
    final class Focus implements ConstraintRule {

        private final ValueExpr target;
        private final ConstraintRule body;

        Focus(ValueExpr target, ConstraintRule body) {
            this.target = Guard.notNull(target, "target");
            this.body = Guard.notNull(body, "body");
        }

        static Focus of(ValueExpr target, ConstraintRule body) {
            return new Focus(target, body);
        }

        public ValueExpr target() {
            return target;
        }

        public ConstraintRule body() {
            return body;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof Focus))
                return false;
            Focus other = (Focus) o;
            return target.equals(other.target) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(target, body);
        }

        @Override
        public String toString() {
            return "Focus[target=" + target + ", body=" + body + "]";
        }
    }

    /**
     * Rule-level diagnostic lifting over a collection: binds {@code elementVar} (and optional
     * {@code indexVar}), produces element-level diagnostics and data paths. Missing/null collection
     * is {@code NOT_APPLICABLE}; empty collection is satisfied.
     */
    final class ForEach implements ConstraintRule {

        private final ValueExpr collection;
        private final String elementVar;
        private final String indexVar;
        private final ConstraintRule body;

        ForEach(ValueExpr collection, String elementVar, String indexVar, ConstraintRule body) {
            this.collection = Guard.notNull(collection, "collection");
            this.elementVar = Guard.notNull(elementVar, "elementVar");
            this.indexVar = indexVar;
            this.body = Guard.notNull(body, "body");
        }

        static ForEach of(ValueExpr collection, String elementVar, String indexVar, ConstraintRule body) {
            return new ForEach(collection, elementVar, indexVar, body);
        }

        public ValueExpr collection() {
            return collection;
        }

        public String elementVar() {
            return elementVar;
        }

        /**
         * Optional index variable; null when the iteration does not bind an index.
         */
        public String indexVar() {
            return indexVar;
        }

        public ConstraintRule body() {
            return body;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o)
                return true;
            if (!(o instanceof ForEach))
                return false;
            ForEach other = (ForEach) o;
            return collection.equals(other.collection) && elementVar.equals(other.elementVar)
                    && Objects.equals(indexVar, other.indexVar) && body.equals(other.body);
        }

        @Override
        public int hashCode() {
            return Objects.hash(collection, elementVar, indexVar, body);
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("ForEach[collection=").append(collection)
                    .append(", elementVar=").append(elementVar);
            if (indexVar != null)
                sb.append(", indexVar=").append(indexVar);
            return sb.append(", body=").append(body).append(']').toString();
        }
    }

    /**
     * Collection-level check ({@code Size}/{@code Unique}/{@code Sorted}/{@code Distinct}); the
     * violation path is the collection path, not an element path.
     */
    final class CollectionCheck implements ConstraintRule {

        private final CollectionCheckSpec spec;

        CollectionCheck(CollectionCheckSpec spec) {
            this.spec = Guard.notNull(spec, "spec");
        }

        static CollectionCheck of(CollectionCheckSpec spec) {
            return new CollectionCheck(spec);
        }

        public CollectionCheckSpec spec() {
            return spec;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof CollectionCheck && spec.equals(((CollectionCheck) o).spec));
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
}
