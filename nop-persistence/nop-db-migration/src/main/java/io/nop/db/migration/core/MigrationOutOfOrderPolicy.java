/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;

/**
 * What a command does with a migration file whose version is lower than the highest applied
 * version but which was never applied (design 04 §7.4, plan D7).
 *
 * <p>The token is the configuration value of {@code nop.db.migration.out-of-order}. Parsing is
 * strict: an unknown value is a typed configuration error, never a silent fallback to the
 * default.</p>
 */
public enum MigrationOutOfOrderPolicy {
    /** Report the out-of-order migration as an ERROR and stop before executing anything. */
    FAIL("fail"),
    /** Skip the out-of-order migrations (no ledger write) and report them. */
    IGNORE("ignore"),
    /** Execute them in file order and report them. */
    EXECUTE("execute");

    public static final MigrationOutOfOrderPolicy DEFAULT = FAIL;

    private final String token;

    MigrationOutOfOrderPolicy(String token) {
        this.token = token;
    }

    /** The configuration token ({@code fail} / {@code ignore} / {@code execute}). */
    public String getToken() {
        return token;
    }

    public boolean isFail() {
        return this == FAIL;
    }

    /**
     * Strict parse of the configuration token. A blank value keeps the default; any other
     * unknown value is a typed {@code ENTRY_CONFIG_INVALID}.
     */
    public static MigrationOutOfOrderPolicy parse(String value) {
        String text = value == null ? null : value.trim();
        if (text == null || text.isEmpty()) {
            return DEFAULT;
        }
        for (MigrationOutOfOrderPolicy policy : values()) {
            if (policy.token.equalsIgnoreCase(text)) {
                return policy;
            }
        }
        throw new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                .param(ARG_CONFIG_KEY, MigrationEntryConfig.CONFIG_OUT_OF_ORDER)
                .param(ARG_CONFIG_VALUE, value)
                .param(ARG_DETAIL, "expected one of fail, ignore, execute");
    }

    @Override
    public String toString() {
        return token;
    }
}
