/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The complete static declaration of one change handler (D1/D6).
 *
 * <p>Every field is mandatory at the contract level: the handler registry
 * rejects a declaration with a missing classification. There are no
 * optimistic defaults (no implicit {@code GUARDED} / {@code EXACT} /
 * {@code SINGLE_STATEMENT}). {@code inverseChangeType} is the single explicit
 * exception: it must be {@code null} exactly when the reversibility is
 * {@link Reversibility#IMPOSSIBLE}.</p>
 */
public final class ChangeDeclarations {
    private final GuardKind guardKind;
    private final ReplayClass replayClass;
    private final Atomicity atomicity;
    private final Reversibility reversibility;
    private final String inverseChangeType;
    private final BeforeImageRequirement beforeImageRequirement;

    public ChangeDeclarations(GuardKind guardKind, ReplayClass replayClass, Atomicity atomicity,
                              Reversibility reversibility, String inverseChangeType,
                              BeforeImageRequirement beforeImageRequirement) {
        this.guardKind = guardKind;
        this.replayClass = replayClass;
        this.atomicity = atomicity;
        this.reversibility = reversibility;
        this.inverseChangeType = inverseChangeType;
        this.beforeImageRequirement = beforeImageRequirement;
    }

    public GuardKind getGuardKind() {
        return guardKind;
    }

    public ReplayClass getReplayClass() {
        return replayClass;
    }

    public Atomicity getAtomicity() {
        return atomicity;
    }

    public Reversibility getReversibility() {
        return reversibility;
    }

    public String getInverseChangeType() {
        return inverseChangeType;
    }

    public BeforeImageRequirement getBeforeImageRequirement() {
        return beforeImageRequirement;
    }

    public boolean hasInverse() {
        return inverseChangeType != null;
    }

    @Override
    public String toString() {
        return "ChangeDeclarations{guardKind=" + guardKind + ", replayClass=" + replayClass
                + ", atomicity=" + atomicity + ", reversibility=" + reversibility
                + ", inverseChangeType=" + inverseChangeType
                + ", beforeImageRequirement=" + beforeImageRequirement + "}";
    }
}
