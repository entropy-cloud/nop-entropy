package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.boot.NopApplication;
import picocli.CommandLine;
import picocli.CommandLine.ParseResult;

import java.util.function.IntSupplier;

/**
 * Process entry of the {@code nop-code} command line tool.
 *
 * <p>The process contract is: one invocation runs one command, a successful invocation writes
 * exactly one payload document to stdout, diagnostics go to stderr only, and the exit code is
 * {@code 0} success / {@code 1} execution failure / {@code 2} usage or input error. {@code --db}
 * syntax errors are argv input errors (2); directory/datasource environment failures are 1.
 */
public class NopCodeCliMain {
    public static final int EXIT_SUCCESS = 0;
    public static final int EXIT_FAILURE = 1;
    public static final int EXIT_USAGE = 2;

    /**
     * Test-only seam: production {@code main} always uses {@link NopApplication}. Tests inject a
     * fake to assert that short-circuit and prescan-failure paths never start the container.
     */
    @FunctionalInterface
    interface BootRunner {
        int run(String[] argv, IntSupplier task);
    }

    private static final BootRunner DEFAULT_BOOT_RUNNER = (argv, task) -> new NopApplication().run(argv, task);

    public static void main(String[] argv) {
        // The container is torn down by the shutdown hook registered in NopApplication.
        System.exit(run(argv));
    }

    static int run(String[] argv) {
        return run(argv, new CommandLine(new NopCodeRootCommand()), DEFAULT_BOOT_RUNNER);
    }

    static int run(String[] argv, BootRunner bootRunner) {
        return run(argv, new CommandLine(new NopCodeRootCommand()), bootRunner);
    }

    /** Renders a picocli usage error: the message and the usage text go to stderr, exit code 2. */
    private static int renderUsageError(CommandLine cmd, CommandLine.ParameterException e) {
        cmd.getErr().println(e.getMessage());
        cmd.usage(cmd.getErr());
        return EXIT_USAGE;
    }

    static int run(String[] argv, CommandLine cmd, BootRunner bootRunner) {
        ParseResult parse;
        try {
            parse = cmd.parseArgs(argv);
        } catch (CommandLine.ParameterException e) {
            return renderUsageError(cmd, e);
        }

        if (isHelpOrVersionRequested(parse)) {
            // --help/--version short-circuit after a successful parse at any command level (the
            // root or the deepest matched subcommand): an invalid --db is not validated and the
            // container is not started (design §3.2).
            return cmd.execute(argv);
        }

        if (parse.subcommand() == null) {
            cmd.usage(System.err);
            return EXIT_USAGE;
        }

        BootstrapOptions options = BootstrapOptions.read(parse);
        try {
            options.validate();
        } catch (NopException e) {
            NopCodeCliDiagnostics.print(e, options.isStacktrace());
            return EXIT_USAGE;
        }

        try {
            options.apply();
        } catch (NopException e) {
            NopCodeCliDiagnostics.print(e, options.isStacktrace());
            return EXIT_FAILURE;
        }

        cmd.setExecutionExceptionHandler(new NopCodeCliExceptionHandler(options.isStacktrace()));
        try {
            return bootRunner.run(argv, () -> cmd.execute(argv));
        } catch (Exception e) {
            NopCodeCliDiagnostics.print(e, options.isStacktrace());
            return EXIT_FAILURE;
        }
    }

    /** True when the parse result chain (root to the deepest matched subcommand) requests help/version. */
    private static boolean isHelpOrVersionRequested(ParseResult parse) {
        for (ParseResult level = parse; level != null; level = level.subcommand()) {
            if (level.isUsageHelpRequested() || level.isVersionHelpRequested()) {
                return true;
            }
        }
        return false;
    }
}
