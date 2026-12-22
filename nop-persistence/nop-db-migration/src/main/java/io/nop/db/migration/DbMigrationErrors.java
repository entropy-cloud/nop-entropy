/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical-entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration;

import io.nop.api.core.exceptions.ErrorCode;

public interface DbMigrationErrors {
    String ARG_CHANGE_TYPE = "changeType";
    String ARG_VERSION = "version";
    String ARG_TABLE_NAME = "tableName";
    String ARG_COLUMN_NAME = "columnName";
    String ARG_MIGRATION_PATH = "migrationPath";
    String ARG_CHECKSUM = "checksum";
    String ARG_EXPECTED_CHECKSUM = "expectedChecksum";
    String ARG_QUERY_SPACE = "querySpace";
    String ARG_DEFAULT_VALUE = "defaultValue";
    String ARG_PRECONDITION_TYPE = "preconditionType";
    String ARG_LOCK_NAME = "lockName";
    String ARG_DIALECT_NAME = "dialectName";
    String ARG_NEW_COLUMN_NAME = "newColumnName";
    String ARG_CHANGE_ID = "changeId";
    String ARG_ELEMENT_NAME = "elementName";
    String ARG_DEFAULT_KIND = "defaultKind";
    String ARG_EXPRESSION = "expression";
    String ARG_EQL = "eql";
    String ARG_EXPECTED = "expected";
    String ARG_ACTUAL = "actual";
    String ARG_DETAIL = "detail";
    String ARG_STATE = "state";
    String ARG_EXPECTED_STATE = "expectedState";
    String ARG_ACTUAL_STATE = "actualState";
    String ARG_EXPECTED_ATTEMPT = "expectedAttempt";
    String ARG_ACTUAL_ATTEMPT = "actualAttempt";
    String ARG_CHECKSUM_VERSION = "checksumVersion";
    String ARG_IDENTITY_FIELD = "identityField";
    String ARG_DECLARED_VALUE = "declaredValue";
    String ARG_DERIVED_VALUE = "derivedValue";
    String ARG_ATTEMPT = "attempt";
    String ARG_STAGE = "stage";
    String ARG_CAPABILITY = "capability";
    String ARG_ROW_INDEX = "rowIndex";
    String ARG_SOURCE_ROW_COUNT = "sourceRowCount";
    String ARG_MAPPED_ROW_COUNT = "mappedRowCount";
    String ARG_INDEX_NAME = "indexName";
    String ARG_BACKUP_TABLE_NAME = "backupTableName";
    String ARG_HOLDER_ID = "holderId";
    String ARG_REQUESTER_HOLDER_ID = "requesterHolderId";
    String ARG_LOCK_REASON = "lockReason";
    String ARG_LOCK_TIME = "lockTime";
    String ARG_EXPIRE_AT = "expireAt";
    String ARG_EXPIRE_AT_UNIT = "expireAtUnit";
    String ARG_EXPIRE_AT_CLOCK = "expireAtClock";
    String ARG_LOCK_VERSION = "lockVersion";
    String ARG_WAIT_TIME = "waitTime";
    String ARG_LEASE_TIME = "leaseTime";
    String ARG_LOCK_PROVIDER = "lockProvider";
    String ARG_LOCK_CONFIG_KEY = "lockConfigKey";
    String ARG_LOCK_CONFIG_VALUE = "lockConfigValue";
    String ARG_LOCK_MANAGER = "lockManager";

    ErrorCode ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE = ErrorCode.define(
        "nop.err.db-migration.unknown-change-type",
        "Unknown change type: {changeType}",
        ARG_CHANGE_TYPE);

    ErrorCode ERR_DB_MIGRATION_PRECONDITION_FAILED = ErrorCode.define(
        "nop.err.db-migration.precondition-failed",
        "Precondition of type {preconditionType} failed for migration {version}",
        ARG_PRECONDITION_TYPE, ARG_VERSION);

    ErrorCode ERR_DB_MIGRATION_EXECUTION_FAILED = ErrorCode.define(
        "nop.err.db-migration.execution-failed",
        "Migration execution failed for version: {version}",
        ARG_VERSION);

    ErrorCode ERR_DB_MIGRATION_CHECKSUM_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.checksum-mismatch",
        "Checksum mismatch for migration {version} (checksum version {checksumVersion}): "
            + "stored={expectedChecksum}, recomputed={checksum}",
        ARG_VERSION, ARG_CHECKSUM_VERSION, ARG_EXPECTED_CHECKSUM, ARG_CHECKSUM);

    ErrorCode ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT = ErrorCode.define(
        "nop.err.db-migration.no-sql-for-dialect",
        "No SQL defined for dialect in change type: {changeType}",
        ARG_CHANGE_TYPE);

    ErrorCode ERR_DB_MIGRATION_FILE_NOT_FOUND = ErrorCode.define(
        "nop.err.db-migration.file-not-found",
        "Migration file not found: {migrationPath}",
        ARG_MIGRATION_PATH);

    ErrorCode ERR_DB_MIGRATION_TABLE_EXISTS = ErrorCode.define(
        "nop.err.db-migration.table-exists",
        "Table already exists: {tableName}",
        ARG_TABLE_NAME);

    ErrorCode ERR_DB_MIGRATION_TABLE_NOT_EXISTS = ErrorCode.define(
        "nop.err.db-migration.table-not-exists",
        "Table does not exist: {tableName}",
        ARG_TABLE_NAME);

    ErrorCode ERR_DB_MIGRATION_COLUMN_EXISTS = ErrorCode.define(
        "nop.err.db-migration.column-exists",
        "Column already exists: {tableName}.{columnName}",
        ARG_TABLE_NAME, ARG_COLUMN_NAME);

    ErrorCode ERR_DB_MIGRATION_COLUMN_NOT_EXISTS = ErrorCode.define(
        "nop.err.db-migration.column-not-exists",
        "Column does not exist: {tableName}.{columnName}",
        ARG_TABLE_NAME, ARG_COLUMN_NAME);

    /**
     * An indexExists precondition named an index but no table. Index metadata is
     * table-scoped, so a missing table name is an unknown answer, not "does not
     * exist": the precondition fails typed instead of silently reporting absence.
     */
    ErrorCode ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.index-table-required",
        "The indexExists precondition requires a tableName to check index {indexName}",
        ARG_INDEX_NAME);

    ErrorCode ERR_DB_MIGRATION_HISTORY_QUERY_FAILED = ErrorCode.define(
        "nop.err.db-migration.history-query-failed",
        "Failed to query migration history table {tableName} in querySpace {querySpace}",
        ARG_TABLE_NAME, ARG_QUERY_SPACE);

    ErrorCode ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE = ErrorCode.define(
        "nop.err.db-migration.invalid-default-value",
        "Invalid default value [{defaultValue}] for column {columnName} of table {tableName}: "
            + "line breaks, semicolons and SQL comment markers are not allowed",
        ARG_DEFAULT_VALUE, ARG_TABLE_NAME, ARG_COLUMN_NAME);

    ErrorCode ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT = ErrorCode.define(
        "nop.err.db-migration.rename-column-unsupported-dialect",
        "Dialect [{dialectName}] does not support the renameColumn change for table {tableName}: "
            + "{columnName} -> {newColumnName}. Use manual SQL instead, e.g. for MySQL 5.7: "
            + "ALTER TABLE t CHANGE old_col new_col <complete-column-type>",
        ARG_DIALECT_NAME, ARG_TABLE_NAME, ARG_COLUMN_NAME, ARG_NEW_COLUMN_NAME);

    ErrorCode ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES = ErrorCode.define(
        "nop.err.db-migration.multiple-default-values",
        "Change {changeId} declares more than one default value kind; already set: {defaultValue}, "
            + "cannot also set: {defaultKind}",
        ARG_CHANGE_ID, ARG_DEFAULT_VALUE, ARG_DEFAULT_KIND);

    ErrorCode ERR_DB_MIGRATION_VIEW_BODY_CONFLICT = ErrorCode.define(
        "nop.err.db-migration.view-body-conflict",
        "Change {changeId} declares both <body> (v2 EQL) and <selectSql> (legacy SQL); "
            + "declare exactly one",
        ARG_CHANGE_ID);

    ErrorCode ERR_DB_MIGRATION_INVALID_CONTEXT_EXPRESSION = ErrorCode.define(
        "nop.err.db-migration.invalid-context-expression",
        "Invalid contexts/labels expression: [{expression}]",
        ARG_EXPRESSION);

    ErrorCode ERR_DB_MIGRATION_EXECUTE_MARK_REMOVED = ErrorCode.define(
        "nop.err.db-migration.execute-mark-removed",
        "<executeMark> was removed from the migration model (migration {version}, path {migrationPath}); "
            + "use <dbTypeFilter> to run a change only on some databases, or an explicit <sql> change",
        ARG_VERSION, ARG_MIGRATION_PATH);

    ErrorCode ERR_DB_MIGRATION_LEGACY_ELEMENT = ErrorCode.define(
        "nop.err.db-migration.legacy-element",
        "Legacy migration element <{elementName}> in migration {version} ({migrationPath}) is only "
            + "accepted when the location is configured with the legacy compatibility mode",
        ARG_VERSION, ARG_ELEMENT_NAME, ARG_MIGRATION_PATH);

    ErrorCode ERR_DB_MIGRATION_SQL_REASON_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.sql-reason-required",
        "The <sql> change {changeId} in migration {version} must declare a reason attribute",
        ARG_CHANGE_ID, ARG_VERSION);

    ErrorCode ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE = ErrorCode.define(
        "nop.err.db-migration.db-type-filter-nested-change",
        "<dbTypeFilter> may only wrap <sql> or <customChange>, but contains <{changeType}> "
            + "(change {changeId}); semantic changes must use dialect capabilities instead",
        ARG_CHANGE_TYPE, ARG_CHANGE_ID);

    ErrorCode ERR_DB_MIGRATION_TYPE_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.type-mismatch",
        "Migration {version} declares type [{declaredType}] but its file name implies [{derivedType}]",
        ARG_VERSION, "declaredType", "derivedType");

    ErrorCode ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE = ErrorCode.define(
        "nop.err.db-migration.eql-content-not-available",
        "Change {changeId} uses EQL content, which requires the ORM/EQL runtime; this entry point "
            + "does not provide it",
        ARG_CHANGE_ID);

    ErrorCode ERR_DB_MIGRATION_INVALID_EQL = ErrorCode.define(
        "nop.err.db-migration.invalid-eql",
        "Invalid EQL in change {changeId}: {detail}. EQL: [{eql}]",
        ARG_CHANGE_ID, "detail", ARG_EQL);

    ErrorCode ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.ledger-schema-mismatch",
        "Ledger table {tableName} is not compatible with the v2 ledger ORM model: expected {expected}, "
            + "actual {actual}. Run the upgrade-ledger command to upgrade an old ledger; implicit ledger "
            + "DDL only adds missing columns and indexes",
        ARG_TABLE_NAME, ARG_EXPECTED, ARG_ACTUAL);

    ErrorCode ERR_DB_MIGRATION_LEDGER_MODEL_INVALID = ErrorCode.define(
        "nop.err.db-migration.ledger-model-invalid",
        "The ledger ORM model is invalid: {detail}",
        ARG_DETAIL);

    ErrorCode ERR_DB_MIGRATION_CONCURRENT_MODIFICATION = ErrorCode.define(
        "nop.err.db-migration.concurrent-modification",
        "Concurrent modification of migration {version}: expected state {expectedState} "
            + "(attempt {expectedAttempt}), but found state {actualState} (attempt {actualAttempt})",
        ARG_VERSION, ARG_EXPECTED_STATE, ARG_EXPECTED_ATTEMPT, ARG_ACTUAL_STATE, ARG_ACTUAL_ATTEMPT);

    ErrorCode ERR_DB_MIGRATION_INVALID_STATE_TRANSITION = ErrorCode.define(
        "nop.err.db-migration.invalid-state-transition",
        "Invalid ledger state transition for migration {version}: {state} -> {expectedState}",
        ARG_VERSION, ARG_STATE, ARG_EXPECTED_STATE);

    ErrorCode ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION = ErrorCode.define(
        "nop.err.db-migration.unsupported-checksum-version",
        "Unsupported checksum version [{checksumVersion}]: there is no fallback to another "
            + "checksum algorithm; register the stored version or repair the ledger explicitly",
        ARG_CHECKSUM_VERSION);

    ErrorCode ERR_DB_MIGRATION_CHANGE_ID_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.change-id-required",
        "Change [{changeId}] has no id: a change-level checksum needs the change identity",
        ARG_CHANGE_ID);

    ErrorCode ERR_DB_MIGRATION_IDENTITY_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.identity-mismatch",
        "Migration file {migrationPath} declares {identityField}=[{declaredValue}] but its file "
            + "name implies [{derivedValue}]",
        ARG_MIGRATION_PATH, ARG_IDENTITY_FIELD, ARG_DECLARED_VALUE, ARG_DERIVED_VALUE);

    /**
     * The edge exists in the state machine but this work item does not implement it
     * (repair / recovery edges belong to later work items). It is a loud failure, not
     * a silent no-op.
     */
    ErrorCode ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION = ErrorCode.define(
        "nop.err.db-migration.unsupported-state-transition",
        "Ledger state transition for migration {version} is not supported by this command: "
            + "{state} -> {expectedState} ({detail})",
        ARG_VERSION, ARG_STATE, ARG_EXPECTED_STATE, ARG_DETAIL);

    /**
     * A state token read from the ledger is not part of the state machine. It must never
     * be treated as "not applied" or as any other known state.
     */
    ErrorCode ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE = ErrorCode.define(
        "nop.err.db-migration.unknown-ledger-state",
        "Unknown ledger state [{state}] in table {tableName}: the state machine has no "
            + "definition for it",
        ARG_STATE, ARG_TABLE_NAME);

    /**
     * A conditional update of a change row matched no row: another attempt changed the
     * row between the read and the update (fencing failure, never retried).
     */
    ErrorCode ERR_DB_MIGRATION_CHANGE_CONCURRENT_MODIFICATION = ErrorCode.define(
        "nop.err.db-migration.change-concurrent-modification",
        "Concurrent modification of change {changeId} in migration {version} attempt {attempt}: "
            + "expected state {expectedState}, but found {actualState}",
        ARG_CHANGE_ID, ARG_VERSION, ARG_ATTEMPT, ARG_EXPECTED_STATE, ARG_ACTUAL_STATE);

    /**
     * A rollback was requested for a version that has no applied history row. The v2
     * contract only rolls back applied attempts; an unrecorded version is never
     * assumed to be applied.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT = ErrorCode.define(
        "nop.err.db-migration.rollback-without-applied-attempt",
        "Cannot roll back migration {version}: no applied history row exists",
        ARG_VERSION);

    /**
     * Change ids identify change ledger rows; a changeset that reuses one id can not be
     * recorded or compensated unambiguously.
     */
    ErrorCode ERR_DB_MIGRATION_DUPLICATE_CHANGE_ID = ErrorCode.define(
        "nop.err.db-migration.duplicate-change-id",
        "Migration {version} declares the change id [{changeId}] more than once",
        ARG_VERSION, ARG_CHANGE_ID);

    /**
     * The dialect can not render a DDL capability the command needs. The message
     * carries the capability name so the operator can see what is missing; the
     * original template-level error is kept as the cause.
     */
    ErrorCode ERR_DB_MIGRATION_DIALECT_UNSUPPORTED = ErrorCode.define(
        "nop.err.db-migration.dialect-unsupported",
        "Dialect [{dialectName}] does not support the DDL capability [{capability}]",
        ARG_DIALECT_NAME, ARG_CAPABILITY);

    /**
     * An upgrade-ledger marker exists in a stage other than DONE. migrate /
     * rollback must not touch a half-upgraded ledger; only upgrade-ledger may
     * continue.
     */
    ErrorCode ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE = ErrorCode.define(
        "nop.err.db-migration.ledger-upgrade-incomplete",
        "The ledger upgrade is not complete (stage: {stage}): run the upgrade-ledger "
            + "command to finish it; migrate and rollback are rejected until then",
        ARG_STAGE);

    /**
     * A rollback was requested for a migration that declares neither a rollback
     * changeset nor a usable inverse operation, or is marked impossible.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE = ErrorCode.define(
        "nop.err.db-migration.rollback-impossible",
        "Cannot roll back migration {version}: {detail}",
        ARG_VERSION, ARG_DETAIL);

    /**
     * The upgrade marker holds a stage token the protocol does not know. It is a
     * corrupt/foreign marker, not an "incomplete" upgrade that could be resumed.
     */
    ErrorCode ERR_DB_MIGRATION_LEDGER_UPGRADE_STATE_INVALID = ErrorCode.define(
        "nop.err.db-migration.ledger-upgrade-state-invalid",
        "Invalid ledger upgrade stage [{stage}] in the upgrade marker: known stages are "
            + "DETECTED, RENAMED, CREATED, IMPORTED, VERIFIED, DONE",
        ARG_STAGE);

    /**
     * One or more v1 ledger rows could not be mapped into the v2 ledger. The
     * marker stays at IMPORTED and never reaches DONE.
     */
    ErrorCode ERR_DB_MIGRATION_LEDGER_UPGRADE_IMPORT_FAILED = ErrorCode.define(
        "nop.err.db-migration.ledger-upgrade-import-failed",
        "Failed to import the v1 ledger: source rows {sourceRowCount}, mapped {mappedRowCount} "
            + "(row {rowIndex}): {detail}",
        ARG_SOURCE_ROW_COUNT, ARG_MAPPED_ROW_COUNT, ARG_ROW_INDEX, ARG_DETAIL);

    /**
     * A v2 ledger index name is already used by an index of the {@code *_v1}
     * backup table. Index names are schema-global on some databases; the backup
     * is never modified by the upgrade, so this is a typed conflict that needs an
     * explicit decision (rename the v2 index or clean up the backup).
     */
    ErrorCode ERR_DB_MIGRATION_LEDGER_BACKUP_INDEX_CONFLICT = ErrorCode.define(
        "nop.err.db-migration.ledger-backup-index-conflict",
        "Cannot create the ledger index {indexName} for table {tableName}: the backup table "
            + "{backupTableName} already owns an index with that name. The upgrade never modifies "
            + "the backup; rename the v2 index or remove the backup explicitly",
        ARG_INDEX_NAME, ARG_TABLE_NAME, ARG_BACKUP_TABLE_NAME);

    /**
     * The command-level migration lock was not acquired within the configured wait time. The
     * parameters describe the holder observed through {@code IResourceLockState} when it could be
     * read; a state read failure is attached as a suppressed exception and this error is still
     * thrown. {@code expireAtUnit} / {@code expireAtClock} state the time semantics of
     * {@code expireAt}, which are defined by the concrete lock manager.
     */
    ErrorCode ERR_DB_MIGRATION_LOCK_TIMEOUT = ErrorCode.define(
        "nop.err.db-migration.lock-timeout",
        "Timed out after {waitTime} ms waiting for the migration lock {lockName} in querySpace "
            + "{querySpace}: requester {requesterHolderId}, holder {holderId}, reason {lockReason}, "
            + "expireAt {expireAt} ({expireAtUnit}, {expireAtClock}), lock version {lockVersion}",
        ARG_WAIT_TIME, ARG_LOCK_NAME, ARG_QUERY_SPACE, ARG_REQUESTER_HOLDER_ID, ARG_HOLDER_ID,
        ARG_LOCK_REASON, ARG_EXPIRE_AT, ARG_EXPIRE_AT_UNIT, ARG_EXPIRE_AT_CLOCK, ARG_LOCK_VERSION);

    /**
     * The lease this command relied on is no longer held (a renewal or the release/ownership
     * check failed). The command must stop: continuing would run without mutual exclusion.
     */
    ErrorCode ERR_DB_MIGRATION_LOCK_LOST = ErrorCode.define(
        "nop.err.db-migration.lock-lost",
        "Lost the migration lock {lockName} in querySpace {querySpace} (holder {holderId}): "
            + "the lease was not renewed, so the command is aborted",
        ARG_LOCK_NAME, ARG_QUERY_SPACE, ARG_HOLDER_ID);

    /**
     * A migration lock operation (selection, configuration, acquire, renew or release) failed for
     * a reason other than a wait timeout. The cause is preserved.
     */
    ErrorCode ERR_DB_MIGRATION_LOCK_FAILED = ErrorCode.define(
        "nop.err.db-migration.lock-failed",
        "Migration lock operation failed (provider {lockProvider}): {detail}",
        ARG_LOCK_PROVIDER, ARG_DETAIL);

    /**
     * The migration SDK was asked for the ORM template of a runtime that has none. The SDK
     * never returns null for it: callers must see an explicit typed failure.
     */
    ErrorCode ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE = ErrorCode.define(
        "nop.err.db-migration.sdk-orm-template-unavailable",
        "The migration SDK has no IOrmTemplate for querySpace {querySpace}: "
            + "this migration entry point is not ORM-backed",
        ARG_QUERY_SPACE);

    /**
     * A customChange without an implementation has nothing to execute. It is a typed
     * failure, never a silent skip.
     */
    ErrorCode ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.custom-change-implementation-required",
        "The <customChange> change {changeId} must declare an <implementation> XPL script",
        ARG_CHANGE_ID);
}
