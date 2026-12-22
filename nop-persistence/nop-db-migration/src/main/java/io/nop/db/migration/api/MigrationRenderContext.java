/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.DbChangeModel;

/**
 * Per-render input of a handler: the live migration context, the resolved
 * dialect, the top-level change identity and the nested-dispatch callback.
 *
 * <p>Nested changes of {@code dbTypeFilter} are rendered through the same
 * renderer; the statements keep the top-level change identity and the nested
 * path is diagnostic only (D10).</p>
 */
public final class MigrationRenderContext {
    public interface NestedRenderer {
        RenderOutcome render(DbChangeModel change);
    }

    private final MigrationContext migrationContext;
    private final IDialect dialect;
    private final String version;
    private final String changeId;
    private final int changeOrder;
    private final String nestedPath;
    private final NestedRenderer nestedRenderer;

    public MigrationRenderContext(MigrationContext migrationContext, IDialect dialect, String version,
                                  String changeId, int changeOrder, String nestedPath,
                                  NestedRenderer nestedRenderer) {
        this.migrationContext = migrationContext;
        this.dialect = dialect;
        this.version = version;
        this.changeId = changeId;
        this.changeOrder = changeOrder;
        this.nestedPath = nestedPath;
        this.nestedRenderer = nestedRenderer;
    }

    public MigrationContext getMigrationContext() {
        return migrationContext;
    }

    public IDialect getDialect() {
        return dialect;
    }

    public String getVersion() {
        return version;
    }

    public String getChangeId() {
        return changeId;
    }

    public int getChangeOrder() {
        return changeOrder;
    }

    public String getNestedPath() {
        return nestedPath;
    }

    public RenderOutcome renderNested(DbChangeModel change) {
        if (nestedRenderer == null) {
            throw new IllegalStateException("nested rendering is not available for change " + change.getId());
        }
        return nestedRenderer.render(change);
    }
}
