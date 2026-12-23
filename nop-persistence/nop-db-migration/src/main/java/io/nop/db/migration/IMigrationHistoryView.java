/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration;

/**
 * Read-only view of the migration ledger history exposed to precondition checkers
 * (design 02 §八, D8).
 *
 * <p>It is the only ledger surface a checker may depend on: it returns state tokens
 * (or a typed result) and never a ledger entity type, and it has no write method. The
 * command's ledger read surface implements it; the checker only reads.</p>
 */
public interface IMigrationHistoryView {

    /**
     * Whether a history row exists for the version (a repeatable migration uses the
     * stable key {@code R__<description>}).
     */
    boolean hasHistory(String version);

    /**
     * The stored history state token, or {@code null} when no row exists. An unknown
     * token is a typed failure of the implementation, never "not applied".
     */
    String getHistoryState(String version);

    /**
     * The planning-level applied predicate: the row exists and its state is applied
     * ({@code SUCCEEDED} or {@code MARKED_RAN}).
     */
    boolean isApplied(String version);
}
