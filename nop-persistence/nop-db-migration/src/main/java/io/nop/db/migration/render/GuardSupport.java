/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.db.migration.api.GuardOutcome;

/**
 * Shared existence-guard shapes (D5, design 04 §3.2).
 *
 * <p>Every shape is conservative: an existing object of a create-like change is
 * a {@code CONFLICT} (the default metadata can not prove the definition is
 * equivalent), never a {@code SATISFIED}. A drop-like change is satisfied only
 * when the object is already absent.</p>
 */
final class GuardSupport {
    private GuardSupport() {
    }

    /**
     * Drop semantics: absent means the effect (the object is gone) is reached.
     */
    static GuardOutcome absentGuard(boolean exists, String object) {
        if (exists) {
            return GuardOutcome.unsatisfied();
        }
        return GuardOutcome.satisfied(object + " is already absent");
    }

    /**
     * Create semantics without comparable definition metadata: an existing object
     * is a conflict, never an assumed success.
     */
    static GuardOutcome presenceGuard(boolean exists, String object) {
        if (!exists) {
            return GuardOutcome.unsatisfied();
        }
        return GuardOutcome.conflict(object + " must not exist",
                object + " exists and its definition can not be proven equivalent");
    }

    /**
     * Rename semantics (old/new existence quadrants): only "old gone, new present" is
     * satisfied; "old present, new gone" still needs the rename; anything else is
     * contradictory.
     */
    static GuardOutcome renameGuard(boolean oldExists, boolean newExists,
                                    String oldObject, String newObject) {
        if (!oldExists && newExists) {
            return GuardOutcome.satisfied(newObject + " exists and " + oldObject + " does not");
        }
        if (oldExists && !newExists) {
            return GuardOutcome.unsatisfied();
        }
        return GuardOutcome.conflict(oldObject + " must exist exactly when " + newObject + " does not",
                "oldExists=" + oldExists + ", newExists=" + newExists);
    }
}
