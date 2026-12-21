package io.nop.code.service;

import io.nop.api.core.exceptions.ErrorCode;
import static io.nop.api.core.exceptions.ErrorCode.define;
public interface NopCodeErrors {

    String ARG_PATH = "path";
    String ARG_FILE_PATH = "filePath";
    String ARG_INDEX_ID = "indexId";
    String ARG_SYMBOL_ID = "symbolId";
    String ARG_FILE_COUNT = "fileCount";
    String ARG_TOTAL_BYTES = "totalBytes";
    String ARG_LIMIT = "limit";
    String ARG_EDGE_COUNT = "edgeCount";
    String ARG_MODULE_ID = "moduleId";
    String ARG_FIELD = "field";
    String ARG_REASON = "reason";
    String ARG_FORMAT_VERSION = "formatVersion";
    String ARG_OLD_KEY = "oldKey";
    String ARG_TARGETS = "targets";
    String ARG_LENGTH = "length";
    String ARG_MAX_LENGTH = "maxLength";

    ErrorCode ERR_NO_ANALYZER_FOR_FILE =
            define("nop.err.code.no-analyzer-for-file", "No analyzer registered for file: {filePath}", ARG_FILE_PATH);

    ErrorCode ERR_CODE_QUERY_LIMIT_EXCEEDED =
            define("nop.err.code.query-limit-exceeded",
                    "Query limit exceeds configured maximum (fail-fast, no truncation): limit={limit}, maxLimit={maxLimit}",
                    ARG_LIMIT, "maxLimit");

    ErrorCode ERR_CODE_INVALID_LIMIT =
            define("nop.err.code.invalid-limit",
                    "Query limit must be a positive integer (limit<=0 would bypass the bounded exit and return unbounded rows): limit={limit}",
                    ARG_LIMIT);

    ErrorCode ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED =
            define("nop.err.code.resource-edge-count-exceeded",
                    "Resource dependency index exceeds edge limit (fail-fast, no silent truncation): indexId={indexId}, edgeCount={edgeCount}, limit={limit}",
                    ARG_INDEX_ID, ARG_EDGE_COUNT, ARG_LIMIT);

    ErrorCode ERR_CODE_SYMBOL_KEY_TOO_LONG =
            define("nop.err.code.symbol-key-too-long",
                    "Symbol key exceeds the persisted column width (no silent truncation): length={length}, maxLength={maxLength}",
                    ARG_LENGTH, ARG_MAX_LENGTH);

    ErrorCode ERR_CODE_SYMBOL_ALIAS_CONFLICT =
            define("nop.err.code.symbol-alias-conflict",
                    "Symbol alias conflict: indexId={indexId}, oldKey={oldKey} resolves to multiple targets: {targets}",
                    ARG_INDEX_ID, ARG_OLD_KEY, ARG_TARGETS);

    ErrorCode ERR_INCREMENTAL_FAILED =
            define("nop.err.code.incremental-failed", "Incremental indexing failed");

    ErrorCode ERR_CODE_INVALID_PATH =
            define("nop.err.code.invalid-path", "Invalid path: {path}", ARG_PATH);

    ErrorCode ERR_CODE_FLOW_DETECTOR_NOT_AVAILABLE =
            define("nop.err.code.flow-detector-not-available", "FlowDetector not available");

    ErrorCode ERR_CODE_CHANGE_ANALYZER_NOT_AVAILABLE =
            define("nop.err.code.change-analyzer-not-available", "ChangeAnalyzer not available");

    ErrorCode ERR_CODE_DEAD_CODE_DETECTOR_NOT_AVAILABLE =
            define("nop.err.code.dead-code-detector-not-available", "DeadCodeDetector not available");

    ErrorCode ERR_CODE_SOURCE_CODE_TOO_LARGE =
            define("nop.err.code.source-code-too-large", "Source code exceeds maximum allowed size: {filePath}", ARG_FILE_PATH);

    ErrorCode ERR_CODE_INDEX_FILE_COUNT_EXCEEDED =
            define("nop.err.code.index-file-count-exceeded",
                    "Index directory has too many files: indexId={indexId}, path={path}, fileCount={fileCount}, limit={limit}",
                    ARG_INDEX_ID, ARG_PATH, ARG_FILE_COUNT, ARG_LIMIT);

    ErrorCode ERR_CODE_INDEX_TOTAL_BYTES_EXCEEDED =
            define("nop.err.code.index-total-bytes-exceeded",
                    "Index directory exceeds cumulative size limit: indexId={indexId}, path={path}, totalBytes={totalBytes}, limit={limit}",
                    ARG_INDEX_ID, ARG_PATH, ARG_TOTAL_BYTES, ARG_LIMIT);

    ErrorCode ERR_CODE_REBUILD_NOT_GIT_REPO =
            define("nop.err.code.rebuild-not-git-repo", "projectPath is not a git repository root: {path}", ARG_PATH);

    ErrorCode ERR_CODE_REBUILD_HEAD_MISMATCH =
            define("nop.err.code.rebuild-head-mismatch",
                    "Worktree HEAD does not match targetCommitish: head={head}, target={target}");

    ErrorCode ERR_CODE_REBUILD_INVALID_GIT_REF =
            define("nop.err.code.rebuild-invalid-git-ref", "Invalid git ref: {gitRef}", "gitRef");
    ErrorCode ERR_CODE_INDEX_NOT_FOUND =
            define("nop.err.code.index-not-found", "Code index not found: {indexId}", ARG_INDEX_ID);

    ErrorCode ERR_CODE_EXPORT_UNKNOWN_COLLECTION =
            define("nop.err.code.export-unknown-collection",
                    "Unknown export collection: {collection}", "collection");

    ErrorCode ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE =
            define("nop.err.code.export-payload-too-large",
                    "Single-file export exceeds size limit, use split mode: indexId={indexId}, bytes={bytes}",
                    ARG_INDEX_ID, "bytes");
    ErrorCode ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING =
            define("nop.err.code.export-artifact-root-missing",
                    "Export artifact root is not configured: set cfg nop.code.export.artifact-root to use split mode");

    ErrorCode ERR_CODE_IMPORT_FORMAT =
            define("nop.err.code.import-format",
                    "External analysis store import failed: filePath={filePath}, field={field}, reason={reason}",
                    ARG_FILE_PATH, ARG_FIELD, ARG_REASON);

    ErrorCode ERR_CODE_MODULE_REQUIRED =
            define("nop.err.code.module-required",
                    "Partitioned graph query requires moduleId (fail-fast, no unpartitioned full fetch): indexId={indexId}. "
                            + "Call getResourceGraphModules to list partitions; root-level rows use the synthetic partition '(root)'",
                    ARG_INDEX_ID);
    ErrorCode ERR_CODE_INDEX_AMBIGUOUS = define(
            "nop.err.code.index-ambiguous",
            "indexId is required when zero or multiple dependency indexes exist");
    ErrorCode ERR_CODE_FINDING_ENVELOPE_MISSING = define(
            "nop.err.code.finding-envelope-missing",
            "finding envelope field missing (captureWindow/dataSource)");
}
