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
        // never executed (D4), so it is excluded by the SUCCEEDED state and
        // stays visible through the record's state instead.
        return (int) records.stream()
                .filter(record -> LedgerStates.SUCCEEDED.equals(record.getState()))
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
}
