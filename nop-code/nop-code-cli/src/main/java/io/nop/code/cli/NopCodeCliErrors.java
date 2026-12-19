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

    ErrorCode ERR_CLI_DB_URL_CONTAINS_SECRET = ErrorCode.define(
            "nop.err.code.cli.db-url-contains-secret",
            "The --db value contains credentials; pass the user name and password through the configuration chain");

    ErrorCode ERR_CLI_DATA_DIR_NOT_WRITABLE = ErrorCode.define(
            "nop.err.code.cli.data-dir-not-writable",
            "Data directory is not creatable or writable: {path}", "path");

    ErrorCode ERR_CLI_ARTIFACT_ROOT_NOT_WRITABLE = ErrorCode.define(
            "nop.err.code.cli.artifact-root-not-writable",
            "Artifact root is not creatable or writable: {path}", "path");
}
