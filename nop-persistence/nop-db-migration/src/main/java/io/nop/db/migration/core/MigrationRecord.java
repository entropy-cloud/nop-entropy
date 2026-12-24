/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.time.CoreMetrics;
import io.nop.db.migration.ledger.LedgerStates;

import java.util.Date;

/**
 * Migration history row carrier. The persisted ledger stores the {@code state}
 * token (design 01 §6.2); {@code success} is kept as a derived view so callers
 * that only care about "applied or not" keep working without introducing a
 * second stored fact.
 */
public class MigrationRecord {

    private String version;
    private String description;
    private String type;
    private String scriptLocation;
    private String checksum;
    private String checksumVersion;
    private String state;
    private Integer attempt;
    private String attemptKind;
    private Integer applyAttempt;
    /**
     * Whether the recorded ledger row is a fake marker ({@code migrate --fake} or
     * {@code repair --mark-applied}): applied by an explicit decision, never executed.
     */
    private boolean fake;
    private long executionTime;
    /**
     * Public carrier keeps {@link Date}; the ledger column is a
     * {@code java.time.LocalDateTime} (ORM datetime domain) and the boundary
     * conversion is done explicitly in {@link MigrationHistoryManager}.
     */
    private Date installedOn;
    private String installedBy;
    private String errorCode;
    private String errorMessage;

    public MigrationRecord() {
    }

    public MigrationRecord(String version, String description, String checksum,
                          long executionTime, String installedBy) {
        this.version = version;
        this.description = description;
        this.checksum = checksum;
        this.executionTime = executionTime;
        this.installedBy = installedBy;
        this.installedOn = new Date(CoreMetrics.currentTimeMillis());
        this.state = LedgerStates.SUCCEEDED;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getScriptLocation() {
        return scriptLocation;
    }

    public void setScriptLocation(String scriptLocation) {
        this.scriptLocation = scriptLocation;
    }

    public String getChecksum() {
        return checksum;
    }

    public void setChecksum(String checksum) {
        this.checksum = checksum;
    }

    public String getChecksumVersion() {
        return checksumVersion;
    }

    public void setChecksumVersion(String checksumVersion) {
        this.checksumVersion = checksumVersion;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public Integer getAttempt() {
        return attempt;
    }

    public void setAttempt(Integer attempt) {
        this.attempt = attempt;
    }

    public String getAttemptKind() {
        return attemptKind;
    }

    public void setAttemptKind(String attemptKind) {
        this.attemptKind = attemptKind;
    }

    public Integer getApplyAttempt() {
        return applyAttempt;
    }

    public void setApplyAttempt(Integer applyAttempt) {
        this.applyAttempt = applyAttempt;
    }

    public boolean isFake() {
        return fake;
    }

    public void setFake(boolean fake) {
        this.fake = fake;
    }

    public long getExecutionTime() {
        return executionTime;
    }

    public void setExecutionTime(long executionTime) {
        this.executionTime = executionTime;
    }

    public Date getInstalledOn() {
        return installedOn;
    }

    public void setInstalledOn(Date installedOn) {
        this.installedOn = installedOn;
    }

    public String getInstalledBy() {
        return installedBy;
    }

    public void setInstalledBy(String installedBy) {
        this.installedBy = installedBy;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(String errorCode) {
        this.errorCode = errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    /**
     * Derived view over {@link #getState()}: a row counts as successful when its
     * state is applied ({@code SUCCEEDED} or {@code MARKED_RAN}).
     */
    public boolean isSuccess() {
        return LedgerStates.isApplied(state);
    }

    public void setSuccess(boolean success) {
        this.state = success ? LedgerStates.SUCCEEDED : LedgerStates.FAILED;
    }

    /**
     * The fixed JSON shape of D6 (M11/m7): {@code installedOn} is a {@link Date} instant
     * and is formatted directly in ISO-8601 UTC; it is filled from the history row and
     * stays {@code null} when the run has not written (or read) one - a missing time is
     * never fabricated. No before-image content and no data value.
     */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("version", version);
        map.put("description", description);
        map.put("type", type);
        map.put("state", state);
        map.put("attempt", attempt);
        map.put("attemptKind", attemptKind);
        map.put("applyAttempt", applyAttempt);
        map.put("fake", fake);
        map.put("executionTime", executionTime);
        map.put("installedOn", MigrationJson.formatInstant(installedOn));
        map.put("installedBy", installedBy);
        map.put("checksum", checksum);
        map.put("checksumVersion", checksumVersion);
        map.put("errorCode", errorCode);
        map.put("errorMessage", errorMessage);
        return map;
    }
}
