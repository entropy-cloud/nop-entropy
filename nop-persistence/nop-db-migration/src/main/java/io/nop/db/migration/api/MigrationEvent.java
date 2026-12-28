/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.api.core.time.CoreMetrics;

/**
 * The immutable event payload of the migration observability SPI (plan 2682 WI20 D1/D3).
 *
 * <p>The field set is the frozen contract: {@code querySpace}, {@code version},
 * {@code changeId}, {@code changeType}, {@code fromState}, {@code toState} (the D3
 * {@code state} field), {@code durationMs}, {@code errorCode} and {@code timestamp}.
 * Fields that do not apply to an event type stay {@code null}; the builder enforces the
 * per-type minimum so the payload completeness contract is machine-checked.</p>
 *
 * <p>Sensitive-value ban (D3): the payload may carry identifiers, enum tokens, counts,
 * durations and error codes only. It has no field for statement text, parameter values,
 * before-image content, connection strings or credentials, and this must never change
 * (guarded by the module's payload scan test).</p>
 */
public final class MigrationEvent {
    private final MigrationEventType type;
    private final String querySpace;
    private final String version;
    private final String changeId;
    private final String changeType;
    private final String fromState;
    private final String toState;
    private final Long durationMs;
    private final Long sourceBytes;
    private final Long dataRows;
    private final Long processedRows;
    private final Long insertedRows;
    private final String errorCode;
    private final long timestamp;

    private MigrationEvent(Builder builder) {
        this.type = builder.type;
        this.querySpace = builder.querySpace;
        this.version = builder.version;
        this.changeId = builder.changeId;
        this.changeType = builder.changeType;
        this.fromState = builder.fromState;
        this.toState = builder.toState;
        this.durationMs = builder.durationMs;
        this.sourceBytes = builder.sourceBytes;
        this.dataRows = builder.dataRows;
        this.processedRows = builder.processedRows;
        this.insertedRows = builder.insertedRows;
        this.errorCode = builder.errorCode;
        this.timestamp = builder.timestamp;
    }

    /** Starts a validated payload builder for the given event type. */
    public static Builder builder(MigrationEventType type) {
        return new Builder(type);
    }

    public MigrationEventType getType() {
        return type;
    }

    public String getQuerySpace() {
        return querySpace;
    }

    public String getVersion() {
        return version;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getChangeType() {
        return changeType;
    }

    /** The ledger state before the edge; {@code null} where no prior state exists. */
    public String getFromState() {
        return fromState;
    }

    /** The ledger state after the edge (the D3 {@code state} field). */
    public String getToState() {
        return toState;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    /** Raw source bytes of an external-file backed change; {@code null} when not applicable. */
    public Long getSourceBytes() {
        return sourceBytes;
    }

    /** Data rows known from the source; {@code null} when not applicable. */
    public Long getDataRows() {
        return dataRows;
    }

    /** Rows read/attempted in the terminal interval; {@code null} when not applicable. */
    public Long getProcessedRows() {
        return processedRows;
    }

    /** Rows committed as inserted; {@code null} when not applicable. */
    public Long getInsertedRows() {
        return insertedRows;
    }

    public String getErrorCode() {
        return errorCode;
    }

    /** Epoch milliseconds, taken from the platform clock face. */
    public long getTimestamp() {
        return timestamp;
    }

    /** Validates and builds the payload; violations are typed, never silent. */
    public static final class Builder {
        private final MigrationEventType type;
        private String querySpace;
        private String version;
        private String changeId;
        private String changeType;
        private String fromState;
        private String toState;
        private Long durationMs;
        private Long sourceBytes;
        private Long dataRows;
        private Long processedRows;
        private Long insertedRows;
        private String errorCode;
        private long timestamp = CoreMetrics.currentTimeMillis();

        private Builder(MigrationEventType type) {
            if (type == null) {
                throw new IllegalArgumentException("migration event type must not be null");
            }
            this.type = type;
        }

        public Builder querySpace(String querySpace) {
            this.querySpace = querySpace;
            return this;
        }

        public Builder version(String version) {
            this.version = version;
            return this;
        }

        public Builder changeId(String changeId) {
            this.changeId = changeId;
            return this;
        }

        public Builder changeType(String changeType) {
            this.changeType = changeType;
            return this;
        }

        public Builder fromState(String fromState) {
            this.fromState = fromState;
            return this;
        }

        public Builder toState(String toState) {
            this.toState = toState;
            return this;
        }

        public Builder durationMs(Long durationMs) {
            this.durationMs = durationMs;
            return this;
        }

        public Builder sourceBytes(Long sourceBytes) {
            this.sourceBytes = requireNonNegative("sourceBytes", sourceBytes);
            return this;
        }

        public Builder dataRows(Long dataRows) {
            this.dataRows = requireNonNegative("dataRows", dataRows);
            return this;
        }

        public Builder processedRows(Long processedRows) {
            this.processedRows = requireNonNegative("processedRows", processedRows);
            return this;
        }

        public Builder insertedRows(Long insertedRows) {
            this.insertedRows = requireNonNegative("insertedRows", insertedRows);
            return this;
        }

        private static Long requireNonNegative(String field, Long value) {
            if (value != null && value < 0L) {
                throw new IllegalArgumentException(field + " must not be negative: " + value);
            }
            return value;
        }

        public Builder errorCode(String errorCode) {
            this.errorCode = errorCode;
            return this;
        }

        public Builder timestamp(long timestamp) {
            this.timestamp = timestamp;
            return this;
        }

        public MigrationEvent build() {
            require("querySpace", querySpace);
            if (type.isMigrationLevel() || type.isChangeLevel() || type.isAudit()) {
                require("version", version);
            }
            if (type.isChangeLevel()) {
                require("changeId", changeId);
                require("changeType", changeType);
            }
            if (type.isMigrationLevel() || type.isChangeLevel()) {
                require("fromState", fromState);
                require("toState", toState);
            }
            if (type.isAudit()) {
                require("toState", toState);
            }
            if (type.requiresErrorCode()) {
                require("errorCode", errorCode);
            }
            if (durationMs != null && durationMs < 0L) {
                throw new IllegalArgumentException("durationMs must not be negative: " + durationMs);
            }
            if (timestamp <= 0L) {
                throw new IllegalArgumentException("timestamp must be positive: " + timestamp);
            }
            return new MigrationEvent(this);
        }

        private static void require(String field, String value) {
            if (value == null || value.isEmpty()) {
                throw new IllegalArgumentException("migration event field must not be empty: " + field);
            }
        }
    }

    @Override
    public String toString() {
        return "MigrationEvent{" + type + ", querySpace=" + querySpace + ", version=" + version
                + ", changeId=" + changeId + ", changeType=" + changeType + ", from=" + fromState
                + ", to=" + toState + ", durationMs=" + durationMs
                + ", sourceBytes=" + sourceBytes + ", dataRows=" + dataRows
                + ", processedRows=" + processedRows + ", insertedRows=" + insertedRows
                + ", errorCode=" + errorCode + "}";
    }
}
