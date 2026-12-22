/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;

import java.util.List;

/**
 * The only rendering entry (D2/D11): returns the ordered statements of one
 * change. Implementations are per-command instances; no dialect state is
 * static.
 */
public interface IMigrationRenderer {
    List<MigrationStatement> render(DbChangeModel change, String version, int changeOrder);
}
