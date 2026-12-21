package io.nop.code.cli;

import io.nop.api.core.exceptions.ErrorCode;

/**
 * CLI adapter private diagnostics. The design fixes the code strings but not their owner, so they
 * live in the CLI module instead of {@code nop-code-core}.
 */
public interface NopCodeCliErrors {
    ErrorCode ERR_CLI_INVALID_DB_SPEC = ErrorCode.define(
            "nop.err.code.cli.invalid-db-spec",
            "Invalid --db value: expected mem, a file path, or a jdbc:h2:/jdbc:mysql: URL");

    ErrorCode ERR_CLI_INVALID_PATH = ErrorCode.define(
            "nop.err.code.cli.invalid-path",
            "Invalid path argument: {path}");

    ErrorCode ERR_CLI_DB_URL_CONTAINS_SECRET = ErrorCode.define(
            "nop.err.code.cli.db-url-contains-secret",
            "The --db value contains credentials; pass the user name and password through the configuration chain");

    ErrorCode ERR_CLI_DATA_DIR_NOT_WRITABLE = ErrorCode.define(
            "nop.err.code.cli.data-dir-not-writable",
            "Data directory is not creatable or writable: {path}", "path");

    ErrorCode ERR_CLI_ARTIFACT_ROOT_NOT_WRITABLE = ErrorCode.define(
            "nop.err.code.cli.artifact-root-not-writable",
            "Artifact root is not creatable or writable: {path}", "path");

    ErrorCode ERR_CLI_INVALID_INDEX_ID = ErrorCode.define(
            "nop.err.code.cli.invalid-index-id",
            "Invalid index id: {indexId}", "indexId");

    ErrorCode ERR_CLI_PROJECT_NOT_FOUND = ErrorCode.define(
            "nop.err.code.cli.project-not-found",
            "Project directory does not exist or is not readable: {path}", "path");

    ErrorCode ERR_CLI_PROJECT_NOT_DIRECTORY = ErrorCode.define(
            "nop.err.code.cli.project-not-directory",
            "Project path is not a directory: {path}", "path");

    ErrorCode ERR_CLI_OUTPUT_EXISTS = ErrorCode.define(
            "nop.err.code.cli.output-exists",
            "Output file already exists: {path} (use --force to overwrite)", "path");

    ErrorCode ERR_CLI_OUTPUT_NOT_WRITABLE = ErrorCode.define(
            "nop.err.code.cli.output-not-writable",
            "Output file is not writable: {path}", "path");

    ErrorCode ERR_CLI_INDEX_ROOT_INVALID = ErrorCode.define(
            "nop.err.code.cli.index-root-invalid",
            "Index resource root is missing or not a readable directory: {path}", "path");

    ErrorCode ERR_CLI_EMPTY_RESOURCE_GRAPH = ErrorCode.define(
            "nop.err.code.cli.empty-resource-graph",
            "Rebuild produced no resolved resource edges for index {indexId} ({edgeCount} edges); "
                    + "the previous resource graph may have been cleared (use --force to accept)",
            "indexId", "edgeCount");
}
