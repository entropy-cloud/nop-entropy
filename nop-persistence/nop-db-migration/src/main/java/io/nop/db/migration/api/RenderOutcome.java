/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The ordered statements of one change plus, for the only legal empty case,
 * the explicit reason (dialect filtering).
 */
public final class RenderOutcome {
    private final List<MigrationStatement> statements;
    private final String emptyReason;
    private final boolean dialectFiltered;

    private RenderOutcome(List<MigrationStatement> statements, String emptyReason, boolean dialectFiltered) {
        this.statements = statements;
        this.emptyReason = emptyReason;
        this.dialectFiltered = dialectFiltered;
    }

    public static RenderOutcome of(List<MigrationStatement> statements) {
        if (statements == null || statements.isEmpty()) {
            throw new IllegalArgumentException("use RenderOutcome.empty(reason) for an empty statement list");
        }
        return new RenderOutcome(Collections.unmodifiableList(new ArrayList<>(statements)), null, false);
    }

    public static RenderOutcome empty(String reason) {
        if (reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("an empty statement list requires an explicit reason");
        }
        return new RenderOutcome(Collections.emptyList(), reason, false);
    }

    /**
     * The only legal empty outcome: the dialect filter excluded every nested change.
     */
    public static RenderOutcome dialectFiltered(String reason) {
        if (reason == null || reason.trim().isEmpty()) {
            throw new IllegalArgumentException("dialect filtering requires an explicit reason");
        }
        return new RenderOutcome(Collections.emptyList(), reason, true);
    }

    public List<MigrationStatement> getStatements() {
        return statements;
    }

    public boolean isEmpty() {
        return statements.isEmpty();
    }

    public String getEmptyReason() {
        return emptyReason;
    }

    public boolean isDialectFiltered() {
        return dialectFiltered;
    }
}
