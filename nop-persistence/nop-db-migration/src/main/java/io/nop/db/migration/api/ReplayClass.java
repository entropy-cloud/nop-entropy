/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Replay classification of a change type (D6). It is derived by the handler,
 * never written into the user migration model.
 */
public enum ReplayClass {
    /** Idempotent by construction: re-executing the rendered statements is equivalent. Needs evidence. */
    REPLAY_SAFE,
    /** A guard proves whether the effect already exists before replaying. */
    GUARDED,
    /** Only safe to resume inside the same transaction. */
    TRANSACTIONAL_ONLY,
    /** Never replay automatically: the effect is not idempotent and has no guard. */
    NON_REPLAYABLE,
    /** A human must decide (opaque escape hatch). */
    MANUAL
}
