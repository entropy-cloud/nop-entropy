/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

/**
 * Internal evaluation sentinels. They are never exposed through {@code ConstraintResult} or
 * diagnostics: {@code UNKNOWN} propagates as the four-valued {@code RuleResult.UNKNOWN} and the
 * {@code MISSING} sentinel propagates as absence. Raw values (including plain {@code null}) never
 * equal either sentinel.
 */
final class EvalSentinels {

    /**
     * Marks an expression whose value cannot be determined at runtime.
     */
    static final Object UNKNOWN = new Object() {
        @Override
        public String toString() {
            return "UNKNOWN";
        }
    };

    /**
     * Marks a path that does not exist (design value-model {@code Missing}, distinct from null).
     */
    static final Object MISSING = new Object() {
        @Override
        public String toString() {
            return "MISSING";
        }
    };

    private EvalSentinels() {
    }

    static boolean isUnknown(Object value) {
        return value == UNKNOWN;
    }

    static boolean isMissing(Object value) {
        return value == MISSING;
    }
}
