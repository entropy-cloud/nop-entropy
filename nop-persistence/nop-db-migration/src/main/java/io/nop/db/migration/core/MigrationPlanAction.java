/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The plan view of one version key (plan D1, design 01 §5.2): the seven output classes
 * ({@code EXECUTE} / {@code APPLIED} / {@code FAILED} / {@code MISSING} / {@code OUT_OF_ORDER} /
 * {@code BASELINE} / {@code IGNORED}) plus the explicit {@link #NONE} for a version key that has
 * no migration model at all.
 *
 * <p>The action is a <b>derived view</b>, never a second state: the twelve {@code info} states
 * stay the only state vocabulary ({@link MigrationInfoState}) and every entry keeps its raw
 * ledger token next to the action. {@link #NONE} is not a failure class: it only says that
 * there is no resolved model to plan (a ledger-only {@code PENDING} / {@code ROLLED_BACK}
 * orphan), so it must never be confused with {@link #MISSING} (a ledger row whose file is
 * gone and whose display state is {@code MISSING} / {@code FUTURE}).</p>
 */
public enum MigrationPlanAction {

    /** Pending work that the command would execute (or would execute if not blocked). */
    EXECUTE("execute"),
    /** Already applied (including {@code MARKED_RAN}); no SQL is produced. */
    APPLIED("applied"),
    /** A residual state ({@code FAILED} / {@code DIRTY} / {@code RUNNING}) that needs repair. */
    FAILED("failed"),
    /** A ledger row without a migration file. */
    MISSING("missing"),
    /** A migration below the highest applied version; the policy decides whether it runs. */
    OUT_OF_ORDER("outOfOrder"),
    /** Taken over by the effective baseline (explicit row or configured lower bound). */
    BASELINE("baseline"),
    /** Excluded by ignore / context / label / {@code runOn=NEVER}. */
    IGNORED("ignored"),
    /** No migration model for this version key: nothing can be planned. */
    NONE("none");

    private final String token;

    MigrationPlanAction(String token) {
        this.token = token;
    }

    /** The stable lower-camel token used by the text and JSON summaries. */
    public String getToken() {
        return token;
    }

    /** The seven design views, without the explicit {@link #NONE}. */
    public static List<MigrationPlanAction> views() {
        List<MigrationPlanAction> views = new ArrayList<>();
        for (MigrationPlanAction action : values()) {
            if (action != NONE) {
                views.add(action);
            }
        }
        return views;
    }
}
