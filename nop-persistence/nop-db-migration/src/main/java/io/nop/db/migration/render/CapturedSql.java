/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import java.util.Collections;
import java.util.List;

/**
 * One SQL text captured from a legacy executor without executing it.
 */
final class CapturedSql {
    private final String text;
    private final List<Object> params;
    private final boolean multiStatement;

    CapturedSql(String text, List<Object> params, boolean multiStatement) {
        this.text = text;
        this.params = params == null ? Collections.emptyList() : List.copyOf(params);
        this.multiStatement = multiStatement;
    }

    String getText() {
        return text;
    }

    List<Object> getParams() {
        return params;
    }

    boolean isMultiStatement() {
        return multiStatement;
    }
}
