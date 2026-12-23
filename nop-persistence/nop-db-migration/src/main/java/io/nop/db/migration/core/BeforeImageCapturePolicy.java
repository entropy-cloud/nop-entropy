/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.Reversibility;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;

/**
 * When a change's before-image is captured at apply time (plan D7, G-8(a)).
 *
 * <ul>
 *   <li>{@link #NEVER}: never capture.</li>
 *   <li>{@link #DESTRUCTIVE}: capture when the handler declares a before-image requirement
 *       and the change is not provably lossless ({@code CONDITIONAL} / {@code LOSSY} /
 *       {@code IMPOSSIBLE}). This is the default: a rollback that can lose data must find
 *       its evidence in the ledger.</li>
 *   <li>{@link #ALWAYS}: capture whenever the handler declares a requirement, including an
 *       {@code EXACT} change with a structure requirement.</li>
 * </ul>
 *
 * <p>The policy is consumed only when capturing. A stored image is never reinterpreted
 * through the current policy: the provider answers from the ledger content alone.</p>
 */
public enum BeforeImageCapturePolicy {
    NEVER,
    DESTRUCTIVE,
    ALWAYS;

    public static final String CONFIG_KEY_VALUES = "never|destructive|always";

    /** The default: capture destructive changes (G-8(a)). */
    public static final BeforeImageCapturePolicy DEFAULT = DESTRUCTIVE;

    /**
     * Parses a configured value. An unknown value is a typed configuration error: it never
     * falls back to the default.
     */
    public static BeforeImageCapturePolicy parse(String value, String configKey) {
        if (value != null) {
            String normalized = value.trim().toLowerCase();
            for (BeforeImageCapturePolicy policy : values()) {
                if (policy.name().toLowerCase().equals(normalized)) {
                    return policy;
                }
            }
        }
        throw new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                .param(ARG_CONFIG_KEY, configKey)
                .param(ARG_CONFIG_VALUE, value)
                .param(ARG_DETAIL, "the capture-before-image policy must be one of " + CONFIG_KEY_VALUES);
    }

    /**
     * Whether a change is captured under this policy. The declaration is the only input:
     * {@code reversibility} plus {@code beforeImageRequirement}, never a type-name list.
     */
    public boolean selects(BeforeImageRequirement requirement, Reversibility reversibility) {
        if (requirement == null || requirement == BeforeImageRequirement.NONE) {
            return false;
        }
        switch (this) {
            case NEVER:
                return false;
            case ALWAYS:
                return true;
            case DESTRUCTIVE:
            default:
                return reversibility == Reversibility.CONDITIONAL
                        || reversibility == Reversibility.LOSSY
                        || reversibility == Reversibility.IMPOSSIBLE;
        }
    }
}
