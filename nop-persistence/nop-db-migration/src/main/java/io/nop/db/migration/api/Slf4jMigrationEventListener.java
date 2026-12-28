/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The default SLF4J face of the migration observability SPI (design 01 §IMigrationReporter
 * semantics, design 04 §九). It is used whenever no listener is registered, so every event
 * type stays observable; it never throws.
 *
 * <p>The message follows the module's {@code nop.db.migration: key=value} text shape with the
 * D3 field contract; absent fields are rendered as {@code -}. Identifiers, enum tokens,
 * durations and error codes only — no statement text, parameter values, before-image content,
 * connection strings or credentials.</p>
 */
public final class Slf4jMigrationEventListener implements IMigrationEventListener {

    /** The shared default instance used by the publisher's fallback path. */
    public static final Slf4jMigrationEventListener INSTANCE = new Slf4jMigrationEventListener();

    private static final Logger LOG = LoggerFactory.getLogger(Slf4jMigrationEventListener.class);

    private static final String ABSENT = "-";

    private Slf4jMigrationEventListener() {
    }

    @Override
    public void onMigrationEvent(MigrationEvent event) {
        if (event == null) {
            LOG.warn("nop.db.migration.event: received a null event - ignored");
            return;
        }
        LOG.info("nop.db.migration.event: type={}, querySpace={}, version={}, changeId={}, "
                        + "changeType={}, from={}, to={}, durationMs={}, sourceBytes={}, dataRows={}, "
                        + "processedRows={}, insertedRows={}, errorCode={}",
                event.getType(), event.getQuerySpace(), orAbsent(event.getVersion()),
                orAbsent(event.getChangeId()), orAbsent(event.getChangeType()),
                orAbsent(event.getFromState()), orAbsent(event.getToState()),
                event.getDurationMs() == null ? ABSENT : event.getDurationMs(),
                event.getSourceBytes() == null ? ABSENT : event.getSourceBytes(),
                event.getDataRows() == null ? ABSENT : event.getDataRows(),
                event.getProcessedRows() == null ? ABSENT : event.getProcessedRows(),
                event.getInsertedRows() == null ? ABSENT : event.getInsertedRows(),
                orAbsent(event.getErrorCode()));
    }

    private static String orAbsent(String value) {
        return value == null ? ABSENT : value;
    }
}
