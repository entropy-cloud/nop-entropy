/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.lang.json.JsonTool;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Date;

/**
 * The shared JSON serialization style of the WI14 documents (plan D6): the fixed
 * {@code schemaVersion}, the ISO-8601 UTC time encoding of M11 and the stringify entry
 * point. {@code validate} / {@code info} share the style but not the field sets: their
 * delivered shapes are fixed and unchanged.
 *
 * <p>Time encoding follows the value type (plan D6/M11): a {@link Date} is an instant and
 * is formatted directly in UTC; a {@link LocalDateTime} (a ledger column without an
 * offset) is interpreted in the platform time zone captured at command start and then
 * converted to UTC. The document records that zone under its {@code timeZone} key, so the
 * conversion stays auditable and deterministic for one run.</p>
 */
public final class MigrationJson {

    /** The schema version of the new WI14 documents (plan / migrate / rollback / failure). */
    public static final int SCHEMA_VERSION = 1;

    /** The mode tokens of m7: {@code mode} replaces a {@code dryRun} boolean everywhere. */
    public static final String MODE_PLAN = "plan";
    public static final String MODE_DRY_RUN = "dry-run";
    public static final String MODE_APPLY = "apply";
    public static final String MODE_ROLLBACK = "rollback";
    public static final String MODE_ROLLBACK_DRY_RUN = "rollback-dry-run";

    private static final DateTimeFormatter UTC_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private MigrationJson() {
    }

    /** The ISO-8601 UTC form of an instant ({@link Date} values are instants, plan D6). */
    public static String formatInstant(Date date) {
        return date == null ? null : UTC_FORMAT.format(date.toInstant());
    }

    /**
     * The ISO-8601 UTC form of a wall-clock ledger column, interpreted in the given
     * platform time zone (M11). {@code null} stays {@code null}: a missing time is never
     * fabricated.
     */
    public static String formatLedgerTime(LocalDateTime time, ZoneId zone) {
        if (time == null) {
            return null;
        }
        ZoneId effective = zone == null ? ZoneOffset.UTC : zone;
        return UTC_FORMAT.format(time.atZone(effective).toInstant());
    }

    /** The one-line JSON document of a fixed-shape map (LinkedHashMap field order). */
    public static String stringify(java.util.Map<String, Object> doc) {
        return JsonTool.stringify(doc);
    }
}
