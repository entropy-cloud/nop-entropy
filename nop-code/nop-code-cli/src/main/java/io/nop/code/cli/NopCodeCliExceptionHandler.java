package io.nop.code.cli;

import picocli.CommandLine;

/**
 * Maps every exception thrown by command business logic to exit code 1. The error code is a
 * diagnostic field only; it never participates in the exit code (no {@code ErrorBean.status}
 * passthrough, so no -1/255 on Unix). picocli's parameter exception handler keeps usage errors at 2.
 */
final class NopCodeCliExceptionHandler implements CommandLine.IExecutionExceptionHandler {
    private final boolean stacktrace;

    NopCodeCliExceptionHandler(boolean stacktrace) {
        this.stacktrace = stacktrace;
    }

    @Override
    public int handleExecutionException(Exception ex, CommandLine commandLine,
                                        CommandLine.ParseResult parseResult) {
        if (ex instanceof CommandLine.ParameterException) {
            // Cross-option validation (mode matrix, indexId format, ...) runs inside the command
            // and reports usage errors with exit code 2 (design §3.4).
            CommandLine.ParameterException parameterException = (CommandLine.ParameterException) ex;
            commandLine.getErr().println(parameterException.getMessage());
            commandLine.usage(commandLine.getErr());
            return NopCodeCliMain.EXIT_USAGE;
        }
        NopCodeCliDiagnostics.print(ex, stacktrace, commandLine.getErr());
        return NopCodeCliMain.EXIT_FAILURE;
    }
}
