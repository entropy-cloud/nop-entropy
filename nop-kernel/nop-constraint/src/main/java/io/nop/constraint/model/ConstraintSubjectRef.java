/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

/**
 * Reference to the current rule focus: {@code ROOT | CURRENT | PATH(ValueExpr)}.
 *
 * <p>The root subject is provided by {@code ConstraintEngine.validate(value, model, context)};
 * {@code CURRENT} is the current focus; {@code PATH} is explicit navigation and does not change the
 * type ownership of the schema. See {@code ai-dev/design/nop-constraint/01-architecture-baseline.md}
 * section 5.</p>
 */
public sealed interface ConstraintSubjectRef permits ConstraintSubjectRef.Root,
        ConstraintSubjectRef.Current, ConstraintSubjectRef.Path {

    ConstraintSubjectRef ROOT = Root.INSTANCE;
    ConstraintSubjectRef CURRENT = Current.INSTANCE;

    enum Root implements ConstraintSubjectRef {
        INSTANCE
    }

    enum Current implements ConstraintSubjectRef {
        INSTANCE
    }

    /**
     * Explicit navigation path subject.
     */
    final class Path implements ConstraintSubjectRef {

        private final ValueExpr expr;

        Path(ValueExpr expr) {
            this.expr = Guard.notNull(expr, "expr");
        }

        static Path of(ValueExpr expr) {
            return new Path(expr);
        }

        public ValueExpr expr() {
            return expr;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Path && expr.equals(((Path) o).expr));
        }

        @Override
        public int hashCode() {
            return expr.hashCode();
        }

        @Override
        public String toString() {
            return "ConstraintSubjectRef.Path[" + expr + "]";
        }
    }
}
