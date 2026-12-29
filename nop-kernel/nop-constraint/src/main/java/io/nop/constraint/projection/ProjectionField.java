/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.api.core.util.Guard;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.ValueExpr;

import java.util.Objects;
import java.util.Optional;

/**
 * One computed entry of the projected DTO value tree (canonical, immutable — design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 5).
 *
 * <p>{@code exprSource()} is the verbatim authored expression text. {@code exprValue()} carries the
 * canonical {@code ValueExpr} the compiler lowered it to; it is present exactly when
 * {@code #isPure()} is true (the conservative navigation/arithmetic subset). Non-pure fields are
 * legal authoring input: the evaluator fails them explicitly and the proof face marks them
 * {@code UNPROVABLE} (roadmap WI9).</p>
 */
public final class ProjectionField {

    private final String name;
    private final String exprSource;
    private final SourceRef source;
    private final ValueExpr exprValue;
    private final boolean pure;

    ProjectionField(String name, String exprSource, SourceRef source, ValueExpr exprValue,
                    boolean pure) {
        this.name = Guard.notEmpty(name, "name");
        this.exprSource = Guard.notEmpty(exprSource, "exprSource");
        this.source = source == null ? SourceRef.NONE : source;
        this.exprValue = exprValue;
        this.pure = pure;
        if (pure && exprValue == null)
            throw new IllegalArgumentException("pure projection field must carry a canonical expr: "
                    + name);
        if (!pure && exprValue != null)
            throw new IllegalArgumentException("non-pure projection field must not carry a canonical expr: "
                    + name);
    }

    static ProjectionField of(String name, String exprSource, SourceRef source, ValueExpr exprValue,
                              boolean pure) {
        return new ProjectionField(name, exprSource, source, exprValue, pure);
    }

    public String name() {
        return name;
    }

    public String exprSource() {
        return exprSource;
    }

    /**
     * The authored origin of the field; {@code SourceRef.NONE} when the authoring surface carries
     * no explicit source.
     */
    public SourceRef source() {
        return source;
    }

    /**
     * The canonical lowered value expression; empty for non-pure fields.
     */
    public Optional<ValueExpr> exprValue() {
        return Optional.ofNullable(exprValue);
    }

    /**
     * True when the expression lies inside the conservative pure subset (navigation, arithmetic,
     * literals, declared params); only pure fields are evaluated and are proof-eligible.
     */
    public boolean isPure() {
        return pure;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ProjectionField other))
            return false;
        return name.equals(other.name) && exprSource.equals(other.exprSource)
                && source.equals(other.source) && Objects.equals(exprValue, other.exprValue)
                && pure == other.pure;
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, exprSource, source, exprValue, pure);
    }

    @Override
    public String toString() {
        return "ProjectionField[name=" + name + ", pure=" + pure + ", expr=" + exprSource + "]";
    }
}
