/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.lang.json.JsonTool;
import io.nop.db.migration.api.MigrationStatementKind;

import java.util.ArrayList;
import java.util.List;

/**
 * The text form of the ordered SQL preview (plan D3/M12), shared by {@code plan --sql} and
 * the later {@code migrate --dry-run --sql}.
 *
 * <p>The format is fixed: a header with the mode, querySpace and dialect; one version line
 * and one change line per rendered item; the metadata lines {@code guard / inverse / risk}
 * (and {@code escape-hatch} for an escape hatch) in that order; the SQL text verbatim
 * without an added terminator; the parameter line only when the parameter list is not
 * empty; one blank line after each statement block. A non-previewable change prints its
 * header and an explicit {@code NOT PREVIEWABLE} reason instead of SQL, and the trailing
 * summary line counts every view, so nothing is silently omitted.</p>
 */
public final class MigrationSqlPreview {

    public static final String MODE_PLAN = "plan";
    public static final String MODE_DRY_RUN = "dry-run";

    private MigrationSqlPreview() {
    }

    public static String format(MigrationPlanResult result, String mode) {
        StringBuilder out = new StringBuilder();
        out.append("-- db-migration ").append(mode == null ? MODE_PLAN : mode)
                .append(": querySpace=").append(result.getQuerySpace())
                .append(" dialect=").append(result.getDialect() == null ? "unknown" : result.getDialect())
                .append('\n');
        for (MigrationPlanEntry entry : result.getEntries()) {
            formatEntry(entry, result.getDialect(), out);
        }
        out.append("-- ").append(result.getSummary().toText()).append('\n');
        return out.toString();
    }

    /** Only the executable view is rendered; the other views are explicit or summarised. */
    private static void formatEntry(MigrationPlanEntry entry, String dialect, StringBuilder out) {
        if (entry.getAction() == MigrationPlanAction.EXECUTE) {
            if (entry.isExecutable()) {
                formatExecutable(entry, dialect, out);
            } else {
                out.append("-- blocked: version=").append(entry.getVersion())
                        .append(" reason=").append(entry.getReason()).append('\n');
            }
            return;
        }
        if (entry.getAction() == MigrationPlanAction.OUT_OF_ORDER) {
            if (entry.getReason() == MigrationPlanReason.OUT_OF_ORDER_IGNORE) {
                out.append("-- skipped(out-of-order): version=").append(entry.getVersion())
                        .append(" reason=").append(entry.getReason()).append('\n');
            } else {
                out.append("-- blocked: version=").append(entry.getVersion())
                        .append(" reason=").append(entry.getReason()).append('\n');
            }
        }
        // applied / failed / missing / baseline / ignored / none: counted by the summary line
    }

    private static void formatExecutable(MigrationPlanEntry entry, String dialect, StringBuilder out) {
        out.append("-- version ").append(entry.getVersion())
                .append(" (").append(entry.getType()).append(") description=")
                .append(entry.getDescription() == null ? "-" : entry.getDescription())
                .append('\n');
        for (MigrationChangePlan change : entry.getChanges()) {
            formatChange(change, dialect, out);
        }
    }

    private static void formatChange(MigrationChangePlan change, String dialect, StringBuilder out) {
        out.append("-- change ").append(change.getChangeId())
                .append(" (").append(change.getChangeType()).append(") order=")
                .append(change.getChangeOrder())
                .append(" replayClass=").append(change.getReplayClass())
                .append(" atomicity=").append(change.getAtomicity())
                .append(" reversibility=").append(change.getReversibility())
                .append('\n');
        if (!change.isPreviewable()) {
            out.append("-- NOT PREVIEWABLE: ").append(change.getNote()).append('\n');
            out.append('\n');
            return;
        }
        out.append("-- guard: ").append(change.getGuard()).append('\n');
        out.append("-- inverse: ").append(change.getInverseSummary() == null
                ? "NONE" : change.getInverseSummary()).append('\n');
        out.append("-- risk: ").append(riskFlags(change)).append('\n');
        MigrationPreviewStatement escape = firstEscapeHatch(change);
        if (escape != null) {
            out.append("-- escape-hatch: source=").append(escape.getSource())
                    .append(" unsafe=").append(escape.isUnsafe())
                    .append(" multiStatement=").append(escape.isMultiStatement())
                    .append('\n');
        }
        if (change.getStatements().isEmpty()) {
            out.append("-- no statements: the change is filtered out for dialect ")
                    .append(dialect == null ? "unknown" : dialect).append('\n');
            out.append('\n');
            return;
        }
        for (MigrationPreviewStatement statement : change.getStatements()) {
            formatStatement(statement, out);
        }
    }

    private static void formatStatement(MigrationPreviewStatement statement, StringBuilder out) {
        if (!statement.isPreviewable()) {
            out.append("-- NOT PREVIEWABLE: ").append(statement.getNote()).append('\n');
            out.append('\n');
            return;
        }
        if (statement.getKind() == MigrationStatementKind.SQL_FILE) {
            out.append("-- sqlFile source: ").append(statement.getSourceLocation()).append('\n');
        }
        out.append(statement.getSql());
        if (!statement.getSql().endsWith("\n")) {
            out.append('\n');
        }
        if (!statement.getParams().isEmpty()) {
            out.append("-- params: ").append(JsonTool.stringify(statement.getParams())).append('\n');
        }
        if (statement.getNote() != null) {
            out.append("-- note: ").append(statement.getNote()).append('\n');
        }
        out.append('\n');
    }

    private static MigrationPreviewStatement firstEscapeHatch(MigrationChangePlan change) {
        for (MigrationPreviewStatement statement : change.getStatements()) {
            if (statement.getKind() == MigrationStatementKind.ESCAPE_HATCH) {
                return statement;
            }
        }
        return null;
    }

    private static String riskFlags(MigrationChangePlan change) {
        List<String> names = new ArrayList<>();
        for (MigrationRiskFlag flag : change.getRiskFlags()) {
            names.add(flag.name());
        }
        return String.join(",", names);
    }
}
