package io.nop.code.cli;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.core.lang.json.JsonTool;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

import java.io.PrintWriter;
import java.util.List;

import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ARG_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND;

/**
 * Shared command contract: stdout discipline (exactly one payload document plus one newline), the
 * indexId format check and the CLI-side index existence check. Diagnostics never go through here.
 */
final class CliCommandSupport {
    private CliCommandSupport() {
    }

    static void writePayload(CommandSpec spec, Object payload) {
        PrintWriter out = spec.commandLine().getOut();
        out.println(JsonTool.stringify(payload));
        out.flush();
    }

    /** Writes an already-serialized document verbatim, followed by exactly one newline. */
    static void writeRawLine(CommandSpec spec, String document) {
        PrintWriter out = spec.commandLine().getOut();
        out.print(document);
        out.print('\n');
        out.flush();
    }

    static CommandLine.ParameterException usage(CommandSpec spec, String message) {
        return new CommandLine.ParameterException(spec.commandLine(), message);
    }

    /**
     * Usage error carrying the contract error-code string as a diagnostic field. The code never
     * participates in exit-code computation (design §3.4): the exception type fixes the code at 2.
     */
    static CommandLine.ParameterException usage(CommandSpec spec, String message, ErrorCode code) {
        return new CommandLine.ParameterException(spec.commandLine(),
                message + " (code=" + code.getErrorCode() + ")");
    }

    static String requireValidIndexId(CommandSpec spec, String indexId) {
        if (!IndexIdSupport.isValid(indexId)) {
            throw usage(spec, "Invalid index id: '" + indexId
                            + "' (expected ^[A-Za-z0-9][A-Za-z0-9_-]{0,35}$ and not a Windows reserved device name)",
                    ERR_CLI_INVALID_INDEX_ID);
        }
        return indexId;
    }

    /** The service does not check existence; the CLI does it before read/delete commands (design §3.3). */
    static void requireIndexExists(ICodeIndexService service, String indexId) {
        List<String> ids = service.getIndexIds();
        if (ids == null || !ids.contains(indexId)) {
            throw new NopException(ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        }
    }

    static String oneLine(Throwable error) {
        String message = error.getMessage();
        String text = message == null || message.isEmpty() ? error.getClass().getName() : message;
        return text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }
}
