/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageDocument;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageContentAccess;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.MigrationLedgerStore;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE;

/**
 * Before-image provider backed by the migration ledger (plan D5/D6).
 *
 * <p>It is created per command from that command's ledger store, so it can only read the
 * ledger it runs against. {@link #lookup} reads the small header columns and answers the
 * existing three-valued contract; it never loads the content CLOB and never reads the
 * current database to reconstruct an image. The content is reachable only through the
 * internal {@link IBeforeImageContentAccess} seam, which an inverse generator calls inside
 * the same resolution.</p>
 */
public final class LedgerBeforeImageProvider implements IBeforeImageProvider, IBeforeImageContentAccess {

    public static final String LEGACY_REASON = "legacy row has no before-image";

    private final MigrationLedgerStore store;

    public LedgerBeforeImageProvider(MigrationLedgerStore store) {
        if (store == null) {
            throw new IllegalArgumentException("the ledger store must not be null");
        }
        this.store = store;
    }

    public MigrationLedgerStore getStore() {
        return store;
    }

    @Override
    public BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement) {
        NopDbMigrationChange header = loadHeader(key);
        if (header == null || StringHelper.isBlank(header.getBeforeImageStatus())) {
            // an old row has no before-image: it was written before the columns existed
            return BeforeImage.notCaptured(LEGACY_REASON);
        }
        String status = header.getBeforeImageStatus();
        if (BeforeImage.Status.CAPTURED.name().equals(status)) {
            BeforeImageRequirement captured = requirementOf(header.getBeforeImageKind());
            if (captured == null || captured == BeforeImageRequirement.NONE) {
                return BeforeImage.unreadable("the captured aspects ["
                        + header.getBeforeImageKind() + "] are not a valid before-image requirement");
            }
            return BeforeImage.captured(captured);
        }
        if (BeforeImage.Status.NOT_CAPTURED.name().equals(status)) {
            return BeforeImage.notCaptured(StringHelper.isBlank(header.getBeforeImageReason())
                    ? "the capture recorded no reason" : header.getBeforeImageReason());
        }
        if (BeforeImage.Status.UNREADABLE.name().equals(status)) {
            return BeforeImage.unreadable(StringHelper.isBlank(header.getBeforeImageReason())
                    ? "the stored before-image is unreadable" : header.getBeforeImageReason());
        }
        return BeforeImage.unreadable("unknown before-image status [" + status + "]");
    }

    @Override
    public BeforeImageDocument readDocument(BeforeImageKey key) {
        String content = store.loadBeforeImageContent(key.getVersion(), key.getApplyAttempt(),
                key.getChangeId());
        BeforeImageDocument document = BeforeImageDocumentCodec.decode(content, key);
        NopDbMigrationChange header = loadHeader(key);
        if (header != null && !document.matchesHeader(header.getBeforeImageStatus(),
                header.getBeforeImageKind(), header.getBeforeImageReason())) {
            throw new NopException(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE)
                    .param(ARG_VERSION, key.getVersion())
                    .param(ARG_CHANGE_ID, key.getChangeId())
                    .param(ARG_REASON, "the header repeated by the document disagrees with the "
                            + "ledger columns");
        }
        return document;
    }

    private NopDbMigrationChange loadHeader(BeforeImageKey key) {
        return store.loadBeforeImageHeader(key.getVersion(), key.getApplyAttempt(), key.getChangeId());
    }

    private static BeforeImageRequirement requirementOf(String kind) {
        if (kind == null) {
            return null;
        }
        try {
            return BeforeImageRequirement.valueOf(kind);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public String toString() {
        // no store identity, no content: only the class contract
        return "LedgerBeforeImageProvider";
    }
}
