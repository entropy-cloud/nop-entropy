/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Lexical variable scope for one engine evaluation (design
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 7). Bindings are immutable per
 * scope; child scopes shadow parent bindings of the same name (element variables shadow outer
 * bindings). {@code Ref} fragment scopes are created detached from the caller's chain so fragment
 * bodies cannot capture caller-local variables (capture avoidance); arguments are evaluated in the
 * caller scope before the fragment scope is built.
 */
final class EvalScope {

    private final EvalScope parent;
    private final Object focus;
    private final Map<String, Object> vars;

    private EvalScope(EvalScope parent, Object focus, Map<String, Object> vars) {
        this.parent = parent;
        this.focus = focus;
        this.vars = vars;
    }

    /**
     * The root scope: {@code $this} and {@code $root} are the validated value.
     */
    static EvalScope root(Object focus) {
        return new EvalScope(null, focus, Collections.emptyMap());
    }

    /**
     * A normal child scope: inherits the parent lookup chain.
     */
    EvalScope child(Object newFocus, Map<String, Object> newVars) {
        return new EvalScope(this, newFocus,
                newVars == null || newVars.isEmpty() ? Collections.emptyMap()
                        : Collections.unmodifiableMap(new HashMap<>(newVars)));
    }

    /**
     * A detached scope for {@code Ref} fragments: does not inherit caller-local bindings
     * (capture avoidance), only the focus.
     */
    EvalScope fragment(Object focus, Map<String, Object> newVars) {
        return new EvalScope(null, focus,
                newVars == null || newVars.isEmpty() ? Collections.emptyMap()
                        : Collections.unmodifiableMap(new HashMap<>(newVars)));
    }

    Object focus() {
        return focus;
    }

    Map<String, Object> vars() {
        return vars;
    }

    /**
     * Looks up a local binding along the scope chain. Returns the {@link EvalSentinels#MISSING}
     * sentinel when no scope binds the name.
     */
    Object lookup(String name) {
        EvalScope scope = this;
        while (scope != null) {
            if (scope.vars.containsKey(name))
                return scope.vars.get(name);
            scope = scope.parent;
        }
        return EvalSentinels.MISSING;
    }

    /**
     * Collects all bindings visible from this scope (nearest binding wins) for XLang scope
     * construction.
     */
    Map<String, Object> flatten() {
        Map<String, Object> result = new HashMap<>();
        collect(result);
        return result;
    }

    private void collect(Map<String, Object> into) {
        if (parent != null)
            parent.collect(into);
        into.putAll(vars);
    }
}
