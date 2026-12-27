/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * Where an {@link EscapeHatchStatement} came from (D2).
 */
public enum EscapeHatchSource {
    SQL,
    CUSTOM_CHANGE,

    /**
     * WI23: a first-class {@code <script>} change (xpl body + optional
     * compensate). A distinct channel so the two change kinds never blend their
     * execution semantics. WI23 D5: unlike {@code CUSTOM_CHANGE}, the
     * not-previewable property does not apply here — the statement carries the
     * body text as payload and the plan reports the script change.
     */
    SCRIPT
}
