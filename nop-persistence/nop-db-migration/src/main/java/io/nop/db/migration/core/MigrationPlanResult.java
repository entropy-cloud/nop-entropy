/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The read-only result of {@code plan} for one querySpace (plan D1, design 01 §5.2): one
 * {@link MigrationPlanEntry} per version key of "resolved set ∪ ledger", the summary
 * vocabulary and the full problem list of the same single judge {@code validate} uses.
 *
 * <p>The problems are the only complete problem list: an entry only references its problem
 * codes, so no detail is copied into two places. The result carries no before-image content
 * and no data value.</p>
 *
 * <p>When the SQL preview is requested ({@code --sql}), the entries of the executable
 * migrations also carry their ordered preview statements and the result carries the typed
 * render failures. The text form is {@link #toSqlText(String)}; the structured model is the
 * single source of both the text and the later JSON document.</p>
 */
public final class MigrationPlanResult {

    private final String querySpace;
    private final String dialect;
    private final List<MigrationPlanEntry> entries;
    private final MigrationPlanSummary summary;
    private final MigrationValidationResult validation;
    private final List<MigrationPreviewProblem> previewProblems;
    private String baselineVersion;
    private MigrationTakeoverView takeover;

    public MigrationPlanResult(String querySpace, List<MigrationPlanEntry> entries,
                               MigrationPlanSummary summary, MigrationValidationResult validation) {
        this(querySpace, null, entries, summary, validation, List.of());
    }

    public MigrationPlanResult(String querySpace, String dialect, List<MigrationPlanEntry> entries,
                               MigrationPlanSummary summary, MigrationValidationResult validation,
                               List<MigrationPreviewProblem> previewProblems) {
        this.querySpace = querySpace;
        this.dialect = dialect;
        List<MigrationPlanEntry> entryList = new ArrayList<>(entries == null ? List.of() : entries);
        checkUniqueVersions(entryList);
        this.entries = Collections.unmodifiableList(entryList);
        this.summary = summary == null
                ? MigrationPlanSummary.of(this.entries, validation == null
                ? MigrationOutOfOrderPolicy.DEFAULT : validation.getOutOfOrderPolicy())
                : summary;
        this.validation = validation;
        this.previewProblems = Collections.unmodifiableList(new ArrayList<>(
                previewProblems == null ? List.of() : previewProblems));
        this.baselineVersion = null;
        this.takeover = MigrationTakeoverView.none();
    }

    private MigrationPlanResult(String querySpace, String dialect, List<MigrationPlanEntry> entries,
                                MigrationPlanSummary summary, MigrationValidationResult validation,
                                List<MigrationPreviewProblem> previewProblems,
                                String baselineVersion, MigrationTakeoverView takeover) {
        this(querySpace, dialect, entries, summary, validation, previewProblems);
        this.baselineVersion = baselineVersion;
        this.takeover = takeover == null ? MigrationTakeoverView.none() : takeover;
    }

    private static void checkUniqueVersions(List<MigrationPlanEntry> entries) {
        Set<String> seen = new LinkedHashSet<>();
        for (MigrationPlanEntry entry : entries) {
            if (!seen.add(entry.getVersion())) {
                throw new IllegalStateException("the plan produced two rows for one version: "
                        + entry.getVersion());
            }
        }
    }

    public String getQuerySpace() {
        return querySpace;
    }

    /** The command dialect name, or {@code null} for a directly built result. */
    public String getDialect() {
        return dialect;
    }

    public List<MigrationPlanEntry> getEntries() {
        return entries;
    }

    public MigrationPlanEntry getEntry(String version) {
        for (MigrationPlanEntry entry : entries) {
            if (entry.getVersion().equals(version)) {
                return entry;
            }
        }
        return null;
    }

    public MigrationPlanSummary getSummary() {
        return summary;
    }

    /** The problem list of the single judge; {@code null} only for a directly built result. */
    public MigrationValidationResult getValidation() {
        return validation;
    }

    /** The typed on-demand render failures of the SQL preview, in migration order. */
    public List<MigrationPreviewProblem> getPreviewProblems() {
        return previewProblems;
    }

    /** Whether the SQL preview hit a typed render failure (the command must exit non-zero). */
    public boolean hasPreviewProblems() {
        return !previewProblems.isEmpty();
    }

    /** The effective baseline of the snapshot, or {@code null} (D6). */
    public String getBaselineVersion() {
        return baselineVersion;
    }

    /** The takeover probe view of the command (D6); neutral when nothing was probed. */
    public MigrationTakeoverView getTakeover() {
        return takeover;
    }

    /** The same result with the effective baseline of the snapshot (D6); the rest is unchanged. */
    public MigrationPlanResult withBaselineVersion(String newBaselineVersion) {
        return new MigrationPlanResult(querySpace, dialect, entries, summary, validation,
                previewProblems, newBaselineVersion, takeover);
    }

    /** The same result with the takeover probe view of the command (D6). */
    public MigrationPlanResult withTakeover(MigrationTakeoverView newTakeover) {
        return new MigrationPlanResult(querySpace, dialect, entries, summary, validation,
                previewProblems, baselineVersion,
                newTakeover == null ? MigrationTakeoverView.none() : newTakeover);
    }

    public MigrationPlanAction getAction(String version) {
        MigrationPlanEntry entry = getEntry(version);
        return entry == null ? null : entry.getAction();
    }

    /** The plan actions in entry order (one per version key). */
    public List<MigrationPlanAction> getActions() {
        List<MigrationPlanAction> actions = new ArrayList<>(entries.size());
        for (MigrationPlanEntry entry : entries) {
            actions.add(entry.getAction());
        }
        return actions;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * The text form: one line per entry, then the summary line. The problems are printed by
     * the caller from {@link #getValidation()} (the same text as {@code validate}).
     */
    public String toText() {
        StringBuilder text = new StringBuilder();
        for (MigrationPlanEntry entry : entries) {
            text.append(entry.toText()).append('\n');
        }
        text.append(summary.toText());
        return text.toString();
    }

    /**
     * The ordered SQL preview text (plan D3/M12). {@code mode} is {@code plan} for this
     * command ({@code dry-run} is the migrate preview).
     */
    public String toSqlText(String mode) {
        return MigrationSqlPreview.format(this, mode);
    }

    /**
     * The fixed JSON document of D6 for one querySpace: the same model the text form is
     * derived from, with the {@code mode} token of m7 ({@code plan} or {@code dry-run})
     * and the exit code of this querySpace. Every key is always present: a missing value
     * is {@code null} or an empty list, and there is no {@code dryRun} boolean.
     */
    public java.util.Map<String, Object> toJsonMap(String command, String mode, int exitCode,
                                                   java.time.ZoneId zone) {
        java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
        doc.put("schemaVersion", MigrationJson.SCHEMA_VERSION);
        doc.put("querySpace", querySpace);
        doc.put("command", command);
        doc.put("mode", mode);
        doc.put("dialect", dialect);
        doc.put("timeZone", zone == null ? null : zone.getId());
        doc.put("success", exitCode == 0);
        doc.put("errorCode", null);
        doc.put("errorMessage", null);
        doc.put("exitCode", exitCode);
        doc.put("baselineVersion", baselineVersion);
        doc.put("outOfOrderPolicy", validation == null
                ? MigrationOutOfOrderPolicy.DEFAULT.getToken() : validation.getOutOfOrderPolicy().getToken());
        doc.put("takeover", takeover.toJsonMap());
        List<java.util.Map<String, Object>> jsonEntries = new ArrayList<>(entries.size());
        for (MigrationPlanEntry entry : entries) {
            jsonEntries.add(entry.toJsonMap(zone));
        }
        doc.put("entries", jsonEntries);
        doc.put("summary", summary.toJsonMap());
        doc.put("problems", validation == null
                ? List.of() : validation.getProblems().stream().map(MigrationProblem::toJsonMap)
                .collect(java.util.stream.Collectors.toList()));
        doc.put("errorCount", validation == null ? 0 : validation.getErrorCount());
        doc.put("warningCount", validation == null ? 0 : validation.getWarningCount());
        return doc;
    }

    /** The JSON string of {@link #toJsonMap(String, String, int, java.time.ZoneId)}. */
    public String toJson(String command, String mode, int exitCode, java.time.ZoneId zone) {
        return MigrationJson.stringify(toJsonMap(command, mode, exitCode, zone));
    }

    @Override
    public String toString() {
        return "MigrationPlanResult{querySpace=" + querySpace + ", entries=" + entries.size()
                + ", " + summary + '}';
    }
}
