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
    String ARG_PRECONDITION_ID = "preconditionId";
    String ARG_LOCK_NAME = "lockName";
    String ARG_DIALECT_NAME = "dialectName";
    String ARG_NEW_COLUMN_NAME = "newColumnName";
    String ARG_CHANGE_ID = "changeId";
    String ARG_ENTITY_NAME = "entityName";
    String ARG_ELEMENT_NAME = "elementName";
    String ARG_DEFAULT_KIND = "defaultKind";
    String ARG_EXPRESSION = "expression";
    String ARG_EQL = "eql";
    String ARG_EXPECTED = "expected";
    String ARG_ACTUAL = "actual";
    String ARG_DETAIL = "detail";
    String ARG_FILE_PATH = "filePath";
    String ARG_LINE = "line";
    String ARG_KEY_NAME = "keyName";

    /**
     * The script dialect declared by a {@code <script>} change (WI23).
     */
    String ARG_LANG = "lang";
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
    String ARG_ATTEMPT_KIND = "attemptKind";
    String ARG_STAGE = "stage";
    String ARG_CAPABILITY = "capability";
    String ARG_REPLAY_CLASS = "replayClass";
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
    String ARG_CHANGE_ORDER = "changeOrder";
    String ARG_HANDLER_TYPE = "handlerType";
    String ARG_STATEMENT_KIND = "statementKind";
    String ARG_REPAIR_OPTIONS = "repairOptions";
    String ARG_ACTION = "action";
    String ARG_ACTIONS = "actions";
    String ARG_SUPPORTED_ACTIONS = "supportedActions";
    String ARG_REASON = "reason";
    String ARG_CONFIG_KEY = "configKey";
    String ARG_CONFIG_VALUE = "configValue";
    String ARG_LOCATION = "location";
    String ARG_REQUESTED_PROVIDER = "requested";
    String ARG_RESOLVED_PROVIDER = "resolved";
    String ARG_LATEST_VERSION = "latestVersion";
    String ARG_REQUIRED_EVIDENCE = "requiredEvidence";
    String ARG_PROBLEM_CODES = "problemCodes";
    String ARG_BASELINE_VERSION = "baselineVersion";
    String ARG_TABLES = "tables";
    String ARG_STATEMENT_INDEX = "statementIndex";
    String ARG_KEYWORD = "keyword";

    ErrorCode ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE = ErrorCode.define(
        "nop.err.db-migration.unknown-change-type",
        "Unknown change type: {changeType}",
        ARG_CHANGE_TYPE);

    ErrorCode ERR_DB_MIGRATION_PRECONDITION_FAILED = ErrorCode.define(
        "nop.err.db-migration.precondition-failed",
        "Precondition of type {preconditionType} with id [{preconditionId}] failed for migration {version}",
        ARG_PRECONDITION_TYPE, ARG_PRECONDITION_ID, ARG_VERSION);

    /**
     * A second checker was registered for the same type token. Registration is a
     * configuration-time contract with no last-wins behavior.
     */
    ErrorCode ERR_DB_MIGRATION_DUPLICATE_PRECONDITION_CHECKER = ErrorCode.define(
        "nop.err.db-migration.duplicate-precondition-checker",
        "Duplicate precondition checker for type [{preconditionType}]: already registered by {handlerType}",
        ARG_PRECONDITION_TYPE, ARG_HANDLER_TYPE);

    /**
     * A {@code customCondition} XPL expression tried to use a method outside the
     * read-only query facade (write, DDL, transaction control or raw connection).
     */
    ErrorCode ERR_DB_MIGRATION_PRECONDITION_OPERATION_NOT_ALLOWED = ErrorCode.define(
        "nop.err.db-migration.precondition-operation-not-allowed",
        "Operation [{action}] is not allowed in a precondition expression",
        ARG_ACTION);

    /**
     * A precondition node violates the model contract: missing or duplicate id,
     * illegal container arity, a leaf missing a mandatory field, a declared type
     * that contradicts the model class, or a reserved id used by the user.
     */
    ErrorCode ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID = ErrorCode.define(
        "nop.err.db-migration.precondition-model-invalid",
        "Invalid precondition model in migration {version} at precondition [{preconditionId}]: {detail}",
        ARG_VERSION, ARG_PRECONDITION_ID, ARG_DETAIL);

    /**
     * A precondition model class has no entry in the single type table, or a parsed
     * type token has no registered checker. It is never skipped silently.
     */
    ErrorCode ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE = ErrorCode.define(
        "nop.err.db-migration.unknown-precondition-type",
        "Unknown precondition type [{preconditionType}] in migration {version} at precondition [{preconditionId}]",
        ARG_PRECONDITION_TYPE, ARG_VERSION, ARG_PRECONDITION_ID);

    /**
     * A {@code MARK_RAN} precondition action is not applicable to this migration: it is
     * repeatable (it must run again on every change), or the history row is not the
     * {@code PENDING} attempt-0 shape (an attempt was already allocated, or a successful
     * prefix exists). The ledger is never rewritten by the rejection.
     */
    ErrorCode ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE = ErrorCode.define(
        "nop.err.db-migration.precondition-mark-ran-not-applicable",
        "MARK_RAN precondition is not applicable to migration {version} in state [{state}] "
            + "at attempt {attempt}: {detail}",
        ARG_VERSION, ARG_STATE, ARG_ATTEMPT, ARG_DETAIL);

    /**
     * A precondition that needs the command's read-only history view was evaluated without
     * one (checker-level assembly). It must never answer "not applied" instead.
     */
    ErrorCode ERR_DB_MIGRATION_PRECONDITION_HISTORY_UNAVAILABLE = ErrorCode.define(
        "nop.err.db-migration.precondition-history-unavailable",
        "Precondition [{preconditionId}] of type {preconditionType} in migration {version} "
            + "requires the command history view, but none was provided",
        ARG_PRECONDITION_ID, ARG_PRECONDITION_TYPE, ARG_VERSION);

    /**
     * A count-based precondition could not read its table. The underlying database error
     * is the cause; it is never turned into a boolean answer.
     */
    ErrorCode ERR_DB_MIGRATION_PRECONDITION_QUERY_FAILED = ErrorCode.define(
        "nop.err.db-migration.precondition-query-failed",
        "Precondition [{preconditionId}] of type {preconditionType} in migration {version} "
            + "failed to query table {tableName}: {detail}",
        ARG_PRECONDITION_ID, ARG_PRECONDITION_TYPE, ARG_VERSION, ARG_TABLE_NAME, ARG_DETAIL);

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

    ErrorCode ERR_DB_MIGRATION_INVALID_EQL = ErrorCode.define(
        "nop.err.db-migration.invalid-eql",
        "Invalid EQL in change {changeId}: {detail}. EQL: [{eql}]",
        ARG_CHANGE_ID, "detail", ARG_EQL);

    ErrorCode ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED = ErrorCode.define(
        "nop.err.db-migration.projection-entity-not-created",
        "The change {changeId} in migration {version} references the entity {entityName} through "
            + "the logical schema projection (EQL), but the entity does not exist at this change "
            + "point: {detail}",
        ARG_CHANGE_ID, ARG_VERSION, ARG_ENTITY_NAME, ARG_DETAIL);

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
     * The edge exists in the state machine but the calling command does not implement it
     * (a repair / recovery-only edge is rejected by the ordinary command). It is a loud
     * failure, not a silent no-op.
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
     * A handler has no inverse generator that can produce its declared inverse type with
     * the available evidence. It is a typed rejection: the reason names what is missing and
     * the required evidence names the source that would unblock the position.
     */
    ErrorCode ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE = ErrorCode.define(
        "nop.err.db-migration.inverse-not-generatable",
        "Change {changeId} of type [{changeType}] in migration {version} has no generatable "
            + "inverse: {reason} (required evidence: {requiredEvidence})",
        ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_VERSION, ARG_REASON, ARG_REQUIRED_EVIDENCE);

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

    /**
     * WI23 D1: {@code customChange} (and its {@code custom} alias) is a legacy
     * escape-hatch form. The STRICT parse mode rejects it with this typed error;
     * the LEGACY compatibility mode keeps resolving it. The first-class
     * programmable change of the current model is {@code <script>}.
     */
    ErrorCode ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT = ErrorCode.define(
        "nop.err.db-migration.custom-change-forbidden-in-strict",
        "The change [{changeId}] uses customChange, which the STRICT parse mode rejects: "
            + "author a <script> change instead (the LEGACY compatibility mode still resolves "
            + "customChange)",
        ARG_CHANGE_ID);

    /**
     * WI23 D6: a script change must define its reverse operation in exactly one place.
     * An inline {@code <compensate>} together with a reverse {@code <script>} at the
     * paired position of the top-level {@code <rollback>} changeset is a typed planner
     * rejection before any execution, never a last-wins ambiguity.
     */
    ErrorCode ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE = ErrorCode.define(
        "nop.err.db-migration.script-dual-compensate",
        "The script change [{changeId}] of version {version} defines its reverse twice: "
            + "{detail}. Keep either the inline <compensate> or the reverse script in the "
            + "rollback changeset, never both",
        ARG_CHANGE_ID, ARG_VERSION, ARG_DETAIL);

    /**
     * The migration context has no JDBC template, so no SQL and no transaction seam exists.
     * The coordinator never falls back to a global instance.
     */
    ErrorCode ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING = ErrorCode.define(
        "nop.err.db-migration.jdbc-template-missing",
        "The migration context of querySpace {querySpace} has no IJdbcTemplate",
        ARG_QUERY_SPACE);

    /**
     * The JDBC template has no transaction template ({@code txn()} is null). The transaction
     * template must come from the JDBC seam; a null is a typed failure, never an NPE and never
     * a silent non-transactional fallback.
     */
    ErrorCode ERR_DB_MIGRATION_TXN_TEMPLATE_MISSING = ErrorCode.define(
        "nop.err.db-migration.txn-template-missing",
        "The IJdbcTemplate of querySpace {querySpace} has no ITransactionTemplate",
        ARG_QUERY_SPACE);

    /**
     * No dialect could be resolved for the effective querySpace.
     */
    ErrorCode ERR_DB_MIGRATION_DIALECT_UNAVAILABLE = ErrorCode.define(
        "nop.err.db-migration.dialect-unavailable",
        "No dialect is defined for querySpace {querySpace}",
        ARG_QUERY_SPACE);

    /**
     * The dialect of the context and the dialect of the JDBC seam disagree. The migration would
     * render SQL with one dialect and execute it on another.
     */
    ErrorCode ERR_DB_MIGRATION_DIALECT_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.dialect-mismatch",
        "Dialect mismatch for querySpace {querySpace}: the context declares [{expected}], "
            + "the JDBC seam resolves [{actual}]",
        ARG_QUERY_SPACE, ARG_EXPECTED, ARG_ACTUAL);

    /**
     * The dynamic querySpace remap is not the identity for the effective querySpace: the lock
     * and the transaction would address different databases.
     */
    ErrorCode ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.query-space-mismatch",
        "The effective querySpace {querySpace} is not the querySpace the JDBC template would use "
            + "[{actual}]: the dynamic remap must be the identity for the command ({detail})",
        ARG_QUERY_SPACE, ARG_ACTUAL, ARG_DETAIL);

    /**
     * A suspended scope was entered while the querySpace still had a registered or opened
     * transaction: the caller transaction could not be suspended, so the migration must refuse
     * instead of joining it.
     */
    ErrorCode ERR_DB_MIGRATION_CALLER_TXN_NOT_SUSPENDED = ErrorCode.define(
        "nop.err.db-migration.caller-txn-not-suspended",
        "The caller transaction of querySpace {querySpace} is still active in a suspended scope "
            + "(state {state}): {detail}",
        ARG_QUERY_SPACE, ARG_STATE, ARG_DETAIL);

    /**
     * The transaction returned by {@code REQUIRES_NEW} is not opened. The unit would execute
     * without the promised transaction boundary.
     */
    ErrorCode ERR_DB_MIGRATION_UNIT_TXN_NOT_OPENED = ErrorCode.define(
        "nop.err.db-migration.unit-txn-not-opened",
        "The migration unit of version {version} did not obtain an opened transaction in "
            + "querySpace {querySpace} (opened={state})",
        ARG_VERSION, ARG_QUERY_SPACE, ARG_STATE);

    /**
     * A migration unit failed with a {@code Throwable} that the transaction template would not
     * roll back on its own (an {@code Error}, or a checked throwable). The unit is rolled back;
     * the original throwable is the cause.
     */
    ErrorCode ERR_DB_MIGRATION_UNIT_FAILED = ErrorCode.define(
        "nop.err.db-migration.unit-failed",
        "Migration unit of version {version} failed in querySpace {querySpace}: {detail}",
        ARG_VERSION, ARG_QUERY_SPACE, ARG_DETAIL);

    /**
     * The outcome of a unit commit is unknown (the commit reported a failure). The ledger row was
     * re-read on a fresh connection: it is either already committed, cleanly failed, or left
     * RUNNING for recovery. The state carried here is the re-read state; the command never
     * rewrites it and never reports "not committed" when the row is {@code SUCCEEDED}.
     */
    ErrorCode ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN = ErrorCode.define(
        "nop.err.db-migration.txn-outcome-unknown",
        "The outcome of the migration unit of version {version} is unknown after a commit failure: "
            + "the re-read ledger state is [{state}] ({detail})",
        ARG_VERSION, ARG_STATE, ARG_DETAIL);

    /**
     * A change has no type: it can not be dispatched. This replaces the old
     * silent {@code return}: an untyped change is always a loud failure.
     */
    ErrorCode ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.change-type-required",
        "Change {changeId} at position {changeOrder} of migration {version} has no change type; "
            + "it can not be dispatched and is never skipped silently",
        ARG_CHANGE_ID, ARG_CHANGE_ORDER, ARG_VERSION);

    /**
     * Two handlers claim the same change type. Registration is never last-wins;
     * tests use the explicit override entry instead.
     */
    ErrorCode ERR_DB_MIGRATION_DUPLICATE_CHANGE_HANDLER = ErrorCode.define(
        "nop.err.db-migration.duplicate-change-handler",
        "A handler for change type [{changeType}] is already registered ({handlerType}); "
            + "duplicate registration is not last-wins",
        ARG_CHANGE_TYPE, ARG_HANDLER_TYPE);

    /**
     * The handler declares one model class but received another change object.
     */
    ErrorCode ERR_DB_MIGRATION_HANDLER_CLASS_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.handler-class-mismatch",
        "Handler for change type [{changeType}] declares model class {expected} but the change is {actual}",
        ARG_CHANGE_TYPE, ARG_EXPECTED, ARG_ACTUAL);

    /**
     * A handler declaration is incomplete: no optimistic default is applied.
     */
    ErrorCode ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION = ErrorCode.define(
        "nop.err.db-migration.invalid-handler-declaration",
        "Handler for change type [{changeType}] has an incomplete declaration: {detail}",
        ARG_CHANGE_TYPE, ARG_DETAIL);

    /**
     * A required field of a change model is missing (empty table/column name,
     * empty dbTypes, ...). It is a typed error, never a silent no-op.
     */
    ErrorCode ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.change-field-required",
        "Change {changeId} of type [{changeType}] is missing the required field [{elementName}]",
        ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_ELEMENT_NAME);

    /**
     * A handler produced no statement without the single legal reason
     * (dialect filtering). An empty migration statement list is never a no-op.
     */
    ErrorCode ERR_DB_MIGRATION_EMPTY_STATEMENT = ErrorCode.define(
        "nop.err.db-migration.empty-statement",
        "Change {changeId} of type [{changeType}] rendered no statement without an explicit reason "
            + "(only dialect filtering may produce an empty list)",
        ARG_CHANGE_ID, ARG_CHANGE_TYPE);

    /**
     * A rendered statement violates the statement IR contract (missing SQL,
     * missing identity, wrong payload for its kind, ...).
     */
    ErrorCode ERR_DB_MIGRATION_INVALID_STATEMENT = ErrorCode.define(
        "nop.err.db-migration.invalid-statement",
        "Change {changeId} of type [{changeType}] rendered an invalid {statementKind} statement: {detail}",
        ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_STATEMENT_KIND, ARG_DETAIL);

    /**
     * The {@code sql} escape hatch (and a legacy SQL {@code <where>}) is
     * forbidden by the {@code sql-escape-hatch} policy. The default policy is
     * forbid; an explicit allow is required to render it.
     */
    ErrorCode ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN = ErrorCode.define(
        "nop.err.db-migration.sql-escape-hatch-forbidden",
        "The SQL escape hatch of change {changeId} (migration {version}) is forbidden by the "
            + "sql-escape-hatch policy: set nop.db.migration.sql-escape-hatch=allow explicitly to use it",
        ARG_CHANGE_ID, ARG_VERSION);

    /**
     * A {@code sql} escape hatch payload contains a transaction or connection state control
     * statement ({@code COMMIT}, {@code ROLLBACK}, {@code SAVEPOINT}, {@code RELEASE},
     * {@code BEGIN}, {@code START TRANSACTION}, {@code END}, {@code ABORT},
     * {@code SET AUTOCOMMIT / TRANSACTION / SESSION CHARACTERISTICS}, {@code LOCK TABLE},
     * {@code UNLOCK TABLES}). Such a statement would escape the single transaction boundary of
     * the engine, so the shared statement validation seam rejects it for preview and execution
     * alike. Only the offending keyword is carried, never the SQL text.
     */
    ErrorCode ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT = ErrorCode.define(
        "nop.err.db-migration.transaction-control-statement",
        "Statement {statementIndex} of change {changeId} (migration {version}) is a transaction "
            + "or connection state control statement: [{keyword}] is not allowed in a migration",
        ARG_VERSION, ARG_CHANGE_ID, ARG_STATEMENT_INDEX, ARG_KEYWORD);

    /**
     * The effect guard of a change answered CONFLICT: the object exists but its
     * structure is not provably equivalent to the change (or the observed state is
     * contradictory). The change is not executed; a human adjudicates it.
     */
    ErrorCode ERR_DB_MIGRATION_GUARD_CONFLICT = ErrorCode.define(
        "nop.err.db-migration.guard-conflict",
        "Guard of change {changeId} (type [{changeType}], migration {version}) reported CONFLICT: "
            + "expected {expected}, actual {actual}",
        ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_VERSION, ARG_EXPECTED, ARG_ACTUAL);

    /**
     * A migration declared {@code runOn=ALWAYS} contains a change whose replay
     * class forbids automatic re-execution (or which is only replayable inside
     * a DDL transaction the dialect does not support). The rejection happens at
     * plan time, before any attempt is allocated or any change row is written.
     */
    ErrorCode ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE = ErrorCode.define(
        "nop.err.db-migration.run-on-always-not-replayable",
        "Migration {version} runs on ALWAYS but change {changeId} of type [{changeType}] is not "
            + "replayable (replayClass={replayClass}, ddlTransactionSupported={detail}); "
            + "it must not be re-executed automatically",
        ARG_VERSION, ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_REPLAY_CLASS, ARG_DETAIL);

    /**
     * The recovery gate found a residual ledger state (RUNNING / ROLLING_BACK / DIRTY) or the
     * ledger is otherwise blocked: no migration executes until an explicit repair. The
     * parameters carry the residual row identity and the generated repair options; the error
     * is not a generic concurrent modification and is never overridden by {@code failOnError}
     * / {@code failFast}.
     */
    ErrorCode ERR_DB_MIGRATION_MIGRATION_DIRTY = ErrorCode.define(
        "nop.err.db-migration.migration-dirty",
        "Migration {version} is in blocking ledger state [{state}] (attempt {attempt}, change "
            + "{changeId} of type [{changeType}]): {detail}. Repair options: {repairOptions}",
        ARG_VERSION, ARG_STATE, ARG_ATTEMPT, ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_DETAIL,
        ARG_REPAIR_OPTIONS);

    /**
     * The in-lock precheck of a writing command found blocking problems: the aggregated
     * problem codes travel as one parameter, so the failure reports the same set the
     * read-only {@code validate} command shows. An {@code OUT_OF_ORDER} problem is only one
     * entry of that list, never a separate error path.
     */
    ErrorCode ERR_DB_MIGRATION_VALIDATION_FAILED = ErrorCode.define(
        "nop.err.db-migration.validation-failed",
        "The migration validation of querySpace [{querySpace}] failed with problem codes {problemCodes}",
        ARG_QUERY_SPACE, ARG_PROBLEM_CODES);

    /**
     * A ledger row read during the residual scan is inconsistent: an unknown state token, a
     * run kind that contradicts the row state, more than one RUNNING change row in one
     * attempt, or a RUNNING change row mixed into another attempt. It is reported as its own
     * error and never interpreted as "no residue".
     */
    ErrorCode ERR_DB_MIGRATION_LEDGER_INCONSISTENT = ErrorCode.define(
        "nop.err.db-migration.ledger-inconsistent",
        "The migration ledger is inconsistent: {detail} (table {tableName}, migration {version}, "
            + "attempt {attempt}, change {changeId}, state [{state}])",
        ARG_DETAIL, ARG_TABLE_NAME, ARG_VERSION, ARG_ATTEMPT, ARG_CHANGE_ID, ARG_STATE);

    /**
     * The repair entry was called without an action. Repair never selects a default action.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_ACTION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.repair-action-required",
        "repair executes exactly one action, but none was given; supported actions: {supportedActions}",
        ARG_SUPPORTED_ACTIONS);

    /**
     * The repair entry was called with more than one action. A repair call has one intent.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_MULTIPLE_ACTIONS = ErrorCode.define(
        "nop.err.db-migration.repair-multiple-actions",
        "repair executes exactly one action, but several were given: {actions}",
        ARG_ACTIONS);

    /**
     * The action token is not part of the repair vocabulary registered by this command.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN = ErrorCode.define(
        "nop.err.db-migration.repair-action-unknown",
        "Unknown repair action [{action}]: the actions registered in this command are "
            + "{supportedActions}",
        ARG_ACTION, ARG_SUPPORTED_ACTIONS);

    /**
     * A repair action always needs an explicit target version; there is no "latest" or
     * "first residue" default.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_VERSION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.repair-version-required",
        "The repair action [{action}] requires an explicit migration version",
        ARG_ACTION);

    /**
     * The repair action can not be applied to the target row in its current state.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE = ErrorCode.define(
        "nop.err.db-migration.repair-not-applicable",
        "The repair action [{action}] can not be applied to migration {version}: state [{state}], "
            + "attempt {attempt}, attempt kind [{attemptKind}]: {detail}. Repair options: {repairOptions}",
        ARG_ACTION, ARG_VERSION, ARG_STATE, ARG_ATTEMPT, ARG_ATTEMPT_KIND, ARG_DETAIL, ARG_REPAIR_OPTIONS);

    /**
     * A {@code --resume} found the attempt complete on a {@code DIRTY} history row: it never
     * finalizes the row itself, the operator has to confirm the database state explicitly.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_MARK_APPLIED_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.repair-mark-applied-required",
        "The attempt of migration {version} is complete but the history row is DIRTY: --resume "
            + "writes nothing. Use --mark-applied to confirm that the database already has the "
            + "target effect, or --remove-failed/--compensate after adjudicating the attempt. "
            + "Repair options: {repairOptions}",
        ARG_VERSION, ARG_REPAIR_OPTIONS);

    /**
     * A {@code --resume} found the attempt complete on a {@code FAILED} history row: it does
     * not allocate an empty attempt, the operator decides explicitly.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_DECISION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.repair-decision-required",
        "The attempt of migration {version} is complete but the history row is FAILED: --resume "
            + "creates no empty attempt. Use --remove-failed when the database was not affected, "
            + "or adjudicate the attempt explicitly. Repair options: {repairOptions}",
        ARG_VERSION, ARG_REPAIR_OPTIONS);

    /**
     * A repair action that changes the meaning of the ledger (mark applied, align checksum,
     * remove failed rows) requires an explicit human confirmation; there is no default.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.repair-confirmation-required",
        "The repair action [{action}] on migration {version} requires an explicit confirmation",
        ARG_ACTION, ARG_VERSION);

    /**
     * The rows a repair was about to delete changed between the validation read and the
     * conditional delete: the ledger was modified by another writer, so the repair stops
     * instead of deleting rows it did not validate.
     */
    ErrorCode ERR_DB_MIGRATION_REPAIR_LEDGER_CHANGED = ErrorCode.define(
        "nop.err.db-migration.repair-ledger-changed",
        "The ledger of migration {version} changed during the repair of attempt {attempt}: "
            + "expected {expected}, actual {actual} ({detail})",
        ARG_VERSION, ARG_ATTEMPT, ARG_EXPECTED, ARG_ACTUAL, ARG_DETAIL);

    /**
     * A compensation was rejected before executing any inverse operation: the successful
     * prefix (or one of its changes) is not compensable. The reason is a typed token, never
     * an empty string, and the detail names the missing evidence.
     */
    ErrorCode ERR_DB_MIGRATION_COMPENSATION_NOT_POSSIBLE = ErrorCode.define(
        "nop.err.db-migration.compensation-not-possible",
        "The successful prefix of migration {version} can not be compensated: change {changeId} "
            + "of type [{changeType}] is blocked by {reason}: {detail}. Repair options: {repairOptions}",
        ARG_VERSION, ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_REASON, ARG_DETAIL, ARG_REPAIR_OPTIONS);

    /**
     * An inverse operation failed while executing a compensation. The failed inverse row and
     * its forward row are recorded ({@code FAILED} / {@code COMPENSATION_FAILED}) before this
     * error is raised; the remaining inverse operations are not executed.
     */
    ErrorCode ERR_DB_MIGRATION_COMPENSATION_FAILED = ErrorCode.define(
        "nop.err.db-migration.compensation-failed",
        "The compensation of migration {version} failed at change {changeId} of type "
            + "[{changeType}] in compensation attempt {attempt}: {detail}",
        ARG_VERSION, ARG_CHANGE_ID, ARG_CHANGE_TYPE, ARG_ATTEMPT, ARG_DETAIL);

    /**
     * The before-image provider violated its three-valued contract (returned null or an
     * inconsistent value). It is a provider defect, never treated as "no image needed".
     */
    ErrorCode ERR_DB_MIGRATION_BEFORE_IMAGE_INVALID = ErrorCode.define(
        "nop.err.db-migration.before-image-invalid",
        "The before-image provider returned an invalid result for change {changeId} of migration "
            + "{version}: {detail}",
        ARG_VERSION, ARG_CHANGE_ID, ARG_DETAIL);

    /**
     * The stored before-image content can not be read: absent, corrupt, of an unknown
     * {@code formatVersion} or belonging to another change. It is a typed failure, never a
     * best-effort parse and never "no image". The reason never carries content.
     */
    ErrorCode ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE = ErrorCode.define(
        "nop.err.db-migration.before-image-unreadable",
        "The before-image of change {changeId} of migration {version} can not be read: {reason}",
        ARG_VERSION, ARG_CHANGE_ID, ARG_REASON);

    /**
     * A migration entry configuration value is not legal: an unknown enum token, a
     * malformed boolean, a malformed {@code path=mode} item, a duplicate location mode
     * with different modes, ... The key and the actual value are always carried, so the
     * error is actionable without guessing which configuration was wrong.
     */
    ErrorCode ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID = ErrorCode.define(
        "nop.err.db-migration.entry-config-invalid",
        "Invalid value [{configValue}] for migration entry configuration [{configKey}]: {detail}",
        ARG_CONFIG_KEY, ARG_CONFIG_VALUE, ARG_DETAIL);

    /**
     * A configured migration location is not usable: empty when the entry is enabled,
     * not an absolute VFS path, not found in the VFS, or not a directory. The scanner
     * only lists directories ({@code getChildren}); a missing or file location would
     * otherwise be silently treated as "no migrations".
     */
    ErrorCode ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID = ErrorCode.define(
        "nop.err.db-migration.entry-location-invalid",
        "Invalid migration location [{location}] of configuration [{configKey}]: {detail}",
        ARG_LOCATION, ARG_CONFIG_KEY, ARG_DETAIL);

    /**
     * The version-addressed rollback entry requires an explicit target version. There is no
     * implicit "roll back the latest" default on the version-addressed command (the
     * multi-version rollback selects explicitly with {@code --last} / {@code --count} /
     * {@code --to}).
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.rollback-version-required",
        "The rollback command requires an explicit target version");

    /**
     * The target version resolves to more than one migration model (for example the same
     * version exists in several migration locations). Rolling back one of them would be an
     * arbitrary choice, so the command is rejected.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS = ErrorCode.define(
        "nop.err.db-migration.rollback-version-ambiguous",
        "Cannot roll back migration {version}: {detail}",
        ARG_VERSION, ARG_DETAIL);

    /**
     * The target version has no applied history row (missing row or a row in a non-applied
     * state). A version is never assumed to be applied.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED = ErrorCode.define(
        "nop.err.db-migration.rollback-version-not-applied",
        "Cannot roll back migration {version}: {detail} (history state: {state})",
        ARG_VERSION, ARG_STATE, ARG_DETAIL);

    /**
     * Only the latest applied version may be rolled back through the single-version
     * {@code --version} alias. Rolling back an older version while a newer one is applied
     * would invert the migration order; the multi-version rollback selects explicitly with
     * {@code --last} / {@code --count} / {@code --to}.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_LATEST = ErrorCode.define(
        "nop.err.db-migration.rollback-version-not-latest",
        "Cannot roll back migration {version}: only the latest applied version can be rolled "
            + "back, but the latest applied version is {latestVersion}",
        ARG_VERSION, ARG_LATEST_VERSION);

    /**
     * The rollback selector can not select anything: no selector, an impossible count, an
     * unknown {@code --to} version or an empty selection. The CLI rejects the parameter shape
     * with exit code 2; the engine rejects the semantic cases with this code.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID = ErrorCode.define(
        "nop.err.db-migration.rollback-selection-invalid",
        "Invalid rollback selection: {detail}",
        ARG_DETAIL);

    /**
     * A history row (or a change of the selected version) is in a state the rollback command
     * may not cross. The row is never skipped silently: the message names the executable path.
     */
    ErrorCode ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID = ErrorCode.define(
        "nop.err.db-migration.rollback-state-invalid",
        "Cannot roll back migration {version}: {detail}. Next step: {action}",
        ARG_VERSION, ARG_DETAIL, ARG_ACTION);

    /**
     * The baseline command requires an explicit versioned migration version. There is no
     * implicit "baseline at the configured lower bound": the configured
     * {@code nop.db.migration.baseline-version} is an in-memory bound, not a command default.
     */
    ErrorCode ERR_DB_MIGRATION_BASELINE_VERSION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.baseline-version-required",
        "The baseline command requires an explicit versioned migration version");

    /**
     * Raising the effective baseline (above the explicit baseline rows / the configured lower
     * bound) requires an explicit confirmation: it takes even more migrations over.
     */
    ErrorCode ERR_DB_MIGRATION_BASELINE_CONFIRMATION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.baseline-confirmation-required",
        "Raising the baseline to {version} (current baseline {baselineVersion}) requires an "
            + "explicit confirmation (--confirm)",
        ARG_VERSION, ARG_BASELINE_VERSION);

    /**
     * The baseline command can not take over the version: the row is not a pristine seed row,
     * the version is repeatable, the baseline would move backwards or an applied migration is
     * below it. It is always a typed rejection with zero writes.
     */
    ErrorCode ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE = ErrorCode.define(
        "nop.err.db-migration.baseline-not-applicable",
        "Cannot write the baseline {version}: {detail} (state [{state}], attempt {attempt})",
        ARG_VERSION, ARG_DETAIL, ARG_STATE, ARG_ATTEMPT);

    /**
     * {@code migrate} found a non-empty schema while the migration ledger does not exist.
     * Running the migrations would collide with the unmanaged schema, so the takeover has to
     * be explicit: a {@code baseline} row or {@code --allow-existing}.
     */
    ErrorCode ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER = ErrorCode.define(
        "nop.err.db-migration.existing-schema-without-ledger",
        "The schema of querySpace [{querySpace}] already contains the migration tables {tables} "
            + "but the migration ledger does not exist: take the database over with "
            + "baseline --version V, or pass --allow-existing explicitly",
        ARG_QUERY_SPACE, ARG_TABLES);

    /**
     * {@code migrate --fake} requires an explicit migration version: the fake mode does not
     * use a target selector and there is no implicit target (plan D9/F10).
     */
    ErrorCode ERR_DB_MIGRATION_FAKE_VERSION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.fake-version-required",
        "The fake mode requires an explicit migration version (--version V)");

    /**
     * The fake entry can not write or cancel the marker of this version: it is not resolved,
     * filtered, repeatable, at or below the baseline, already applied, or the row is not a
     * cancellable fake marker. It is always a typed rejection with zero writes (plan D9).
     */
    ErrorCode ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE = ErrorCode.define(
        "nop.err.db-migration.fake-not-applicable",
        "Cannot {action} the fake marker of migration {version}: {detail} "
            + "(state [{state}], attempt {attempt})",
        ARG_ACTION, ARG_VERSION, ARG_DETAIL, ARG_STATE, ARG_ATTEMPT);

    /**
     * Cancelling a {@code SUCCEEDED+fake} row changes the meaning of the ledger (the row stops
     * being execution evidence), so it requires an explicit confirmation (plan D9/F11).
     */
    ErrorCode ERR_DB_MIGRATION_FAKE_CONFIRMATION_REQUIRED = ErrorCode.define(
        "nop.err.db-migration.fake-confirmation-required",
        "Cancelling the fake marker of migration {version} requires an explicit confirmation (--confirm)",
        ARG_VERSION);

    /**
     * {@code --fake} and {@code --dry-run} are mutually exclusive (plan D4/m6): a fake run
     * writes one ledger row, a dry-run writes nothing. The conflict is rejected typed at the
     * engine entry, so the programming API is bound by the same rule as the CLI.
     */
    ErrorCode ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT = ErrorCode.define(
        "nop.err.db-migration.fake-dry-run-conflict",
        "migrate --fake and migrate --dry-run are mutually exclusive: a fake run writes one "
            + "ledger row while a dry-run writes nothing");

    String ARG_OLD_TABLE_NAME = "oldTableName";
    String ARG_NEW_TABLE_NAME = "newTableName";
    String ARG_CHANGE_KIND = "changeKind";
    String ARG_ASPECT = "aspect";

    /**
     * The schema diff detected that a table changed its name while keeping its structure.
     * Automatic rename judgement is not supported (an author-written {@code renameTable}
     * change is required); producing drop+create instead is forbidden because it loses data.
     * The old and the new table name are always carried.
     */
    ErrorCode ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME = ErrorCode.define(
        "nop.err.db-migration.schema-diff-table-rename",
        "UNSUPPORTED_TABLE_RENAME: table [{oldTableName}] appears to have been renamed to "
            + "[{newTableName}]; semantic diff does not judge table renames automatically. "
            + "Author a renameTable change manually instead (drop+create is not produced)",
        ARG_OLD_TABLE_NAME, ARG_NEW_TABLE_NAME);

    /**
     * The schema diff detected a model difference whose change kind cannot be expressed by
     * the migration model (for example foreign key or sequence differences). It is a typed
     * rejection or an explicit report entry, never a silent drop and never an escape-hatch
     * SQL change in disguise.
     */
    ErrorCode ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE = ErrorCode.define(
        "nop.err.db-migration.schema-diff-unsupported-change",
        "The schema diff detected a [{changeKind}] difference that the migration model cannot "
            + "express: {detail}",
        ARG_CHANGE_KIND, ARG_DETAIL);

    /**
     * The schema diff input is not usable: a model cannot be loaded, the two models declare
     * different querySpaces, or the requested aspect filter names an unknown aspect. It is a
     * typed failure; the provider never returns a partial result without diagnostics.
     */
    ErrorCode ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID = ErrorCode.define(
        "nop.err.db-migration.schema-diff-input-invalid",
        "The schema diff input is invalid: {detail}",
        ARG_DETAIL);

    /**
     * A schema meta lookup failed in a way that is neither "aspect not available in this
     * dialect" nor "value unknown": the provider implementation itself is broken or the
     * querySpace/table coordinates are invalid. Distinguishable from
     * {@code not-available}/{@code unknown} three-value results so callers never mistake a
     * broken provider for absent metadata.
     */
    ErrorCode ERR_DB_MIGRATION_SCHEMA_META_LOOKUP_FAILED = ErrorCode.define(
        "nop.err.db-migration.schema-meta-lookup-failed",
        "The schema meta lookup of aspect [{aspect}] on table [{tableName}] in querySpace "
            + "[{querySpace}] failed: {detail}",
        ARG_ASPECT, ARG_TABLE_NAME, ARG_QUERY_SPACE, ARG_DETAIL);
    /**
     * An external source file reference ({@code <loadData file>}, {@code <sqlFile path>},
     * {@code <batchJob>} config) is not a safe migration resource-space path (v3).
     */
    ErrorCode ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID = ErrorCode.define(
        "nop.err.db-migration.source-file-path-invalid",
        "The source file path [{filePath}] of change [{changeId}] is invalid: {detail}",
        ARG_FILE_PATH, ARG_CHANGE_ID, ARG_DETAIL);

    /** An external source file does not exist in the migration resource space (v3). */
    ErrorCode ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND = ErrorCode.define(
        "nop.err.db-migration.source-file-not-found",
        "The source file [{filePath}] of change [{changeId}] does not exist in the migration resource space",
        ARG_FILE_PATH, ARG_CHANGE_ID);

    /** Reading an external source file failed (v3). */
    ErrorCode ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED = ErrorCode.define(
        "nop.err.db-migration.source-file-read-failed",
        "Reading the source file [{filePath}] of change [{changeId}] failed: {detail}",
        ARG_FILE_PATH, ARG_CHANGE_ID, ARG_DETAIL);

    /** The loadData structural configuration is invalid (v3 WI1). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_INVALID_CONFIG = ErrorCode.define(
        "nop.err.db-migration.load-data-invalid-config",
        "The loadData change [{changeId}] is misconfigured: {detail}",
        ARG_CHANGE_ID, ARG_DETAIL);

    /** The CSV source does not match the declared column mapping (v3 WI1). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID = ErrorCode.define(
        "nop.err.db-migration.load-data-column-mapping-invalid",
        "The loadData change [{changeId}] column [{columnName}] mapping is invalid: {detail}",
        ARG_CHANGE_ID, ARG_COLUMN_NAME, ARG_DETAIL);

    /** A CSV value can not be converted to the declared column type (v3 WI1). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_TYPE_CONVERSION_FAILED = ErrorCode.define(
        "nop.err.db-migration.load-data-type-conversion-failed",
        "The loadData change [{changeId}] can not convert the value at row [{rowIndex}], column [{columnName}] "
            + "to type [{expected}]: {detail}",
        ARG_CHANGE_ID, ARG_ROW_INDEX, ARG_COLUMN_NAME, ARG_EXPECTED, ARG_DETAIL);

    /** The CSV input is malformed (v3 WI1). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED = ErrorCode.define(
        "nop.err.db-migration.load-data-csv-malformed",
        "The CSV source [{filePath}] of loadData change [{changeId}] is malformed: {detail}",
        ARG_FILE_PATH, ARG_CHANGE_ID, ARG_DETAIL);

    /** Some chunks of a loadData change were committed before a later chunk failed (v3 WI1). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE = ErrorCode.define(
        "nop.err.db-migration.load-data-partial-failure",
        "The loadData change [{changeId}] failed after committing [{rowIndex}] rows: "
            + "a partial effect exists and requires repair: {detail}",
        ARG_CHANGE_ID, ARG_ROW_INDEX, ARG_DETAIL);

    /** The recorded source fingerprint disagrees with the current source file (v3). */
    ErrorCode ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH = ErrorCode.define(
        "nop.err.db-migration.source-fingerprint-mismatch",
        "The source file [{filePath}] of change [{changeId}] changed after the migration was applied: {detail}",
        ARG_FILE_PATH, ARG_CHANGE_ID, ARG_DETAIL);

    /** The recorded source fingerprint evidence is unreadable (v3). */
    ErrorCode ERR_DB_MIGRATION_SOURCE_FINGERPRINT_EVIDENCE_UNREADABLE = ErrorCode.define(
        "nop.err.db-migration.source-fingerprint-evidence-unreadable",
        "The source fingerprint evidence of version [{version}] change [{changeId}] is unreadable: {detail}",
        ARG_VERSION, ARG_CHANGE_ID, ARG_DETAIL);

    /** The loadData CSV source exceeds maxBytes or maxRows (v3 WI1 F1/F13). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED = ErrorCode.define(
        "nop.err.db-migration.load-data-limit-exceeded",
        "The loadData change [{changeId}] exceeds a source limit: {detail}",
        ARG_CHANGE_ID, ARG_DETAIL);

    /** The loadData deleteKey declaration is invalid (v3 WI1). */
    ErrorCode ERR_DB_MIGRATION_LOAD_DATA_DELETE_KEY_INVALID = ErrorCode.define(
        "nop.err.db-migration.load-data-delete-key-invalid",
        "The deleteKey [{keyName}] of loadData change [{changeId}] is invalid: {detail}",
        ARG_KEY_NAME, ARG_CHANGE_ID, ARG_DETAIL);

    /** A SQL script has unclosed quoting/comment structure (v3 WI2). */
    ErrorCode ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED = ErrorCode.define(
        "nop.err.db-migration.sql-script-malformed",
        "The SQL script of change [{changeId}] at [{filePath}] line [{line}] is malformed: {detail}",
        ARG_CHANGE_ID, ARG_FILE_PATH, ARG_LINE, ARG_DETAIL);

    /** A SQL script contains no executable statement under the selected split mode (v3 WI2). */
    ErrorCode ERR_DB_MIGRATION_SQL_FILE_EMPTY = ErrorCode.define(
        "nop.err.db-migration.sql-file-empty",
        "The SQL file [{filePath}] of change [{changeId}] contains no executable SQL statement",
        ARG_FILE_PATH, ARG_CHANGE_ID);

    /** A sqlFile filter/configuration value is malformed (v3 WI2). */
    ErrorCode ERR_DB_MIGRATION_SQL_FILE_INVALID_CONFIG = ErrorCode.define(
        "nop.err.db-migration.sql-file-invalid-config",
        "The sqlFile change [{changeId}] is misconfigured: {detail}",
        ARG_CHANGE_ID, ARG_DETAIL);

    /**
     * A SQL script failed after an unknown or already committed prefix; outcome is DIRTY (v3 WI2).
     */
    ErrorCode ERR_DB_MIGRATION_SQL_PARTIAL_FAILURE = ErrorCode.define(
        "nop.err.db-migration.sql-partial-failure",
        "The SQL script of change [{changeId}] has a committed or unknown prefix: {detail}",
        ARG_CHANGE_ID, ARG_DETAIL);

}
