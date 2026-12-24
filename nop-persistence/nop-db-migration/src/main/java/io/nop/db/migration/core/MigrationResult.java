/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.ledger.LedgerStates;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public class MigrationResult {
    
    private List<MigrationRecord> records = new ArrayList<>();
    private List<MigrationDiagnostic> diagnostics = new ArrayList<>();
    private List<String> baselineSkippedVersions = new ArrayList<>();
    private MigrationOutOfOrderPolicy outOfOrderPolicy;
    private List<String> outOfOrderVersions = new ArrayList<>();
    private List<String> outOfOrderSkippedVersions = new ArrayList<>();
    private List<String> outOfOrderExecutedVersions = new ArrayList<>();
    private MigrationValidationResult precheck;
    private boolean success = true;
    private String errorMessage;
    
    public MigrationResult() {
    }
    
    public MigrationResult(List<MigrationRecord> records) {
        this.records = records != null ? records : new ArrayList<>();
    }
    
    public List<MigrationRecord> getRecords() {
        return records;
    }
    
    public void setRecords(List<MigrationRecord> records) {
        this.records = records != null ? records : new ArrayList<>();
    }

    /**
     * Structured diagnostics of the command (D3): {@code INFO} for a {@code CONTINUE}
     * precondition action, {@code WARN} for a {@code WARN} one. Callers assert this
     * list instead of log text.
     */
    public List<MigrationDiagnostic> getDiagnostics() {
        return diagnostics;
    }

    public void setDiagnostics(List<MigrationDiagnostic> diagnostics) {
        this.diagnostics = diagnostics != null ? diagnostics : new ArrayList<>();
    }

    public void addDiagnostic(MigrationDiagnostic diagnostic) {
        if (diagnostic != null) {
            diagnostics.add(diagnostic);
        }
    }

    public void addDiagnostics(Collection<MigrationDiagnostic> diagnostics) {
        if (diagnostics != null) {
            for (MigrationDiagnostic diagnostic : diagnostics) {
                addDiagnostic(diagnostic);
            }
        }
    }

    /**
     * The resolved versions that were not executed because the effective baseline takes them
     * over (plan D5). The list is the structured summary of the skip: a taken-over migration
     * is never a silent {@code continue}, it is reported here and by {@code info} as
     * {@code BASELINE}.
     */
    public List<String> getBaselineSkippedVersions() {
        return baselineSkippedVersions;
    }

    public void setBaselineSkippedVersions(List<String> baselineSkippedVersions) {
        this.baselineSkippedVersions = baselineSkippedVersions != null
                ? baselineSkippedVersions : new ArrayList<>();
    }

    public void addBaselineSkippedVersion(String version) {
        if (version != null && !baselineSkippedVersions.contains(version)) {
            baselineSkippedVersions.add(version);
        }
    }

    /**
     * The effective out-of-order policy of the command (plan D7), or {@code null} when the
     * command does not classify out-of-order migrations.
     */
    public MigrationOutOfOrderPolicy getOutOfOrderPolicy() {
        return outOfOrderPolicy;
    }

    public void setOutOfOrderPolicy(MigrationOutOfOrderPolicy outOfOrderPolicy) {
        this.outOfOrderPolicy = outOfOrderPolicy;
    }

    /**
     * Every out-of-order candidate of the command, whether it was skipped or executed. The
     * list is the structured summary of the three policies: an out-of-order migration is
     * never an invisible branch.
     */
    public List<String> getOutOfOrderVersions() {
        return outOfOrderVersions;
    }

    public void setOutOfOrderVersions(List<String> outOfOrderVersions) {
        this.outOfOrderVersions = outOfOrderVersions != null
                ? new ArrayList<>(outOfOrderVersions) : new ArrayList<>();
    }

    /**
     * The candidates skipped by the {@code ignore} policy. They were skipped before any
     * ledger write: the list is the evidence that nothing was seeded or executed for them.
     */
    public List<String> getOutOfOrderSkippedVersions() {
        return outOfOrderSkippedVersions;
    }

    public void setOutOfOrderSkippedVersions(List<String> outOfOrderSkippedVersions) {
        this.outOfOrderSkippedVersions = outOfOrderSkippedVersions != null
                ? outOfOrderSkippedVersions : new ArrayList<>();
    }

    public void addOutOfOrderSkippedVersion(String version) {
        if (version != null && !outOfOrderSkippedVersions.contains(version)) {
            outOfOrderSkippedVersions.add(version);
        }
    }

    /**
     * The candidates executed by the {@code execute} policy, in file order. The ledger's
     * {@code installedOn} is the execution-order evidence; this list makes the decision
     * visible without reading timestamps.
     */
    public List<String> getOutOfOrderExecutedVersions() {
        return outOfOrderExecutedVersions;
    }

    public void setOutOfOrderExecutedVersions(List<String> outOfOrderExecutedVersions) {
        this.outOfOrderExecutedVersions = outOfOrderExecutedVersions != null
                ? outOfOrderExecutedVersions : new ArrayList<>();
    }

    public void addOutOfOrderExecutedVersion(String version) {
        if (version != null && !outOfOrderExecutedVersions.contains(version)) {
            outOfOrderExecutedVersions.add(version);
        }
    }

    /**
     * The in-lock validate precheck of the command (plan D3/Phase 1b): the full problem
     * list, its severity counts and the effective out-of-order policy. It is set when the
     * command passed its precheck; a blocking precheck throws instead of returning a
     * result. Non-blocking problems are also copied into {@link #getDiagnostics()} with
     * their problem code.
     */
    public MigrationValidationResult getPrecheck() {
        return precheck;
    }

    public void setPrecheck(MigrationValidationResult precheck) {
        this.precheck = precheck;
    }

    /**
     * The diagnostics of one severity, in insertion order.
     */
    public List<MigrationDiagnostic> getDiagnostics(MigrationDiagnostic.Severity severity) {
        List<MigrationDiagnostic> selected = new ArrayList<>();
        for (MigrationDiagnostic diagnostic : diagnostics) {
            if (diagnostic.getSeverity() == severity) {
                selected.add(diagnostic);
            }
        }
        return selected;
    }
    
    public boolean isSuccess() {
        return success;
    }
    
    public void setSuccess(boolean success) {
        this.success = success;
    }
    
    public String getErrorMessage() {
        return errorMessage;
    }
    
    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
        this.success = false;
    }
    
    public int getExecutedCount() {
        // only successful records count as executed; failed records stay
        // visible through getRecords(). A MARKED_RAN record is applied but was
        // never executed (D4), and a fake SUCCEEDED record (migrate --fake /
        // repair --mark-applied) is applied without executing either, so both
        // stay visible through the record's state / fake flag instead.
        return (int) records.stream()
                .filter(record -> LedgerStates.SUCCEEDED.equals(record.getState())
                        && !record.isFake())
                .count();
    }

    public long getTotalExecutionTime() {
        return records.stream()
                .mapToLong(MigrationRecord::getExecutionTime)
                .sum();
    }

    public void addRecord(MigrationRecord record) {
        if (records == null) {
            records = new ArrayList<>();
        }
        // a single failed record must flip the overall success flag, otherwise
        // callers checking isSuccess() get a false positive
        if (record != null && !record.isSuccess()) {
            this.success = false;
        }
        records.add(record);
    }

    /**
     * The fixed JSON document of D6 (M11/m7): {@code command} distinguishes
     * {@code migrate} from {@code rollback}, {@code mode} is {@code apply} or
     * {@code rollback}, {@code precheck} reuses the unchanged validate JSON shape and
     * {@code timeZone} records the platform zone the times were encoded in. Every key is
     * always present; no before-image content, no connection string and no credential.
     */
    public java.util.Map<String, Object> toJsonMap(String querySpace, String command, String mode,
                                                   int exitCode, java.time.ZoneId zone) {
        java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
        doc.put("schemaVersion", MigrationJson.SCHEMA_VERSION);
        doc.put("querySpace", querySpace);
        doc.put("command", command);
        doc.put("mode", mode);
        doc.put("timeZone", zone == null ? null : zone.getId());
        doc.put("success", success);
        doc.put("errorCode", getErrorCode());
        doc.put("errorMessage", errorMessage);
        doc.put("exitCode", exitCode);
        doc.put("executedCount", getExecutedCount());
        doc.put("totalExecutionTime", getTotalExecutionTime());
        doc.put("outOfOrderPolicy", outOfOrderPolicy == null ? null : outOfOrderPolicy.getToken());
        doc.put("outOfOrderVersions", new ArrayList<>(outOfOrderVersions));
        doc.put("outOfOrderSkippedVersions", new ArrayList<>(outOfOrderSkippedVersions));
        doc.put("outOfOrderExecutedVersions", new ArrayList<>(outOfOrderExecutedVersions));
        doc.put("baselineSkippedVersions", new ArrayList<>(baselineSkippedVersions));
        doc.put("precheck", precheck == null ? null : precheck.toJsonMap());
        List<java.util.Map<String, Object>> jsonDiagnostics = new ArrayList<>(diagnostics.size());
        for (MigrationDiagnostic diagnostic : diagnostics) {
            jsonDiagnostics.add(diagnostic.toJsonMap());
        }
        doc.put("diagnostics", jsonDiagnostics);
        List<java.util.Map<String, Object>> jsonRecords = new ArrayList<>(records.size());
        for (MigrationRecord record : records) {
            jsonRecords.add(record.toJsonMap());
        }
        doc.put("records", jsonRecords);
        return doc;
    }

    /** The JSON string of {@link #toJsonMap(String, String, String, int, java.time.ZoneId)}. */
    public String toJson(String querySpace, String command, String mode, int exitCode,
                         java.time.ZoneId zone) {
        return MigrationJson.stringify(toJsonMap(querySpace, command, mode, exitCode, zone));
    }

    /**
     * The first non-null record error code of the result, or {@code null}. It is the
     * {@code errorCode} of the failure document of a result-type failure (M6).
     */
    public String getErrorCode() {
        for (MigrationRecord record : records) {
            if (record != null && record.getErrorCode() != null) {
                return record.getErrorCode();
            }
        }
        return null;
    }
}
