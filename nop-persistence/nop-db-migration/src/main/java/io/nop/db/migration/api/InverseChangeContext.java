/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;
import io.nop.orm.model.IOrmModel;

import java.util.Objects;

/**
 * Everything one inverse generation may consume (plan D1): the forward change, its
 * migration identity, the captured before-image header (possibly absent) and the ORM
 * model view (possibly absent).
 *
 * <p>The context carries no database connection and no rendered SQL: an inverse can only
 * be derived from what was declared or captured at apply time, never from the current
 * database. The before-image value is the content-free three-valued header; image content
 * access is an internal seam owned by the inverse generator, not a public value.</p>
 */
public final class InverseChangeContext {

    /** Prefix of every generated inverse change id; explicit rollback entries keep their id. */
    public static final String GENERATED_ID_PREFIX = "inv:";

    private final DbChangeModel forwardChange;
    private final String version;
    private final int changeOrder;
    private final int applyAttempt;
    private final BeforeImage beforeImage;
    private final IOrmModel ormModel;
    private final IBeforeImageContentAccess beforeImageContentAccess;

    public InverseChangeContext(DbChangeModel forwardChange, String version, int changeOrder,
                                int applyAttempt, BeforeImage beforeImage, IOrmModel ormModel) {
        this(forwardChange, version, changeOrder, applyAttempt, beforeImage, ormModel, null);
    }

    public InverseChangeContext(DbChangeModel forwardChange, String version, int changeOrder,
                                int applyAttempt, BeforeImage beforeImage, IOrmModel ormModel,
                                IBeforeImageContentAccess beforeImageContentAccess) {
        this.forwardChange = Objects.requireNonNull(forwardChange, "forwardChange");
        this.version = Objects.requireNonNull(version, "version");
        this.changeOrder = changeOrder;
        this.applyAttempt = applyAttempt;
        this.beforeImage = beforeImage;
        this.ormModel = ormModel;
        this.beforeImageContentAccess = beforeImageContentAccess;
    }

    public DbChangeModel getForwardChange() {
        return forwardChange;
    }

    public String getVersion() {
        return version;
    }

    /** The forward changeset position ({@code j}). */
    public int getChangeOrder() {
        return changeOrder;
    }

    /** The forward APPLY attempt the before-image key belongs to. */
    public int getApplyAttempt() {
        return applyAttempt;
    }

    /** The captured before-image header, or {@code null} when no lookup was made. */
    public BeforeImage getBeforeImage() {
        return beforeImage;
    }

    /** The ORM model view, or {@code null} when the runtime has none. */
    public IOrmModel getOrmModel() {
        return ormModel;
    }

    /**
     * Internal content seam, or {@code null} when the command has no readable content.
     * Only an inverse generator uses it, inside the same resolution; the returned document
     * must never be logged or attached to an exception.
     */
    public IBeforeImageContentAccess getBeforeImageContentAccess() {
        return beforeImageContentAccess;
    }

    /**
     * Reads the before-image document of this forward change, or returns {@code null} when
     * no content access is available. A corrupt or unknown document is a typed failure.
     */
    public BeforeImageDocument readBeforeImageDocument() {
        if (beforeImageContentAccess == null) {
            return null;
        }
        return beforeImageContentAccess.readDocument(new BeforeImageKey(version, applyAttempt,
                forwardChange.getId()));
    }

    /**
     * The deterministic id of a generated inverse: {@code inv:<forwardId>}. The same forward
     * model always generates the same id, which keeps the ledger, re-entry and recovery
     * comparisons stable. Explicit rollback entries are not generated and keep their id.
     */
    public String getInverseChangeId() {
        return generatedChangeId(forwardChange.getId());
    }

    public static String generatedChangeId(String forwardChangeId) {
        return forwardChangeId == null ? null : GENERATED_ID_PREFIX + forwardChangeId;
    }

    @Override
    public String toString() {
        return "InverseChangeContext{version=" + version + ", changeOrder=" + changeOrder
                + ", forwardChange=" + forwardChange.getId()
                + ", beforeImage=" + beforeImage
                + ", contentAccess=" + (beforeImageContentAccess != null) + '}';
    }
}
