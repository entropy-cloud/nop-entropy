package io.nop.code.cli;

import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.Spec;

@CommandLine.Command(name = "nop-code", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        subcommands = {IndexCommand.class, ExportCommand.class, ResourceDepsCommand.class,
                GraphCommand.class, SymbolCommand.class, ContentCommand.class,
                ValidateCommand.class},
        description = "Headless command line entry for the nop-code index.")
public class NopCodeRootCommand implements Runnable {
    @Spec
    CommandSpec spec;

    @CommandLine.Option(names = BootstrapOptions.OPT_DB, paramLabel = "<spec>",
            description = "Database: mem, a file path, or a jdbc:h2:/jdbc:mysql: URL.")
    String db;

    @CommandLine.Option(names = BootstrapOptions.OPT_DATA_DIR, paramLabel = "<dir>",
            description = "Data directory (default: ${user.home}/.nop-code).")
    String dataDir;

    @CommandLine.Option(names = BootstrapOptions.OPT_ARTIFACT_ROOT, paramLabel = "<dir>",
            description = "Split-export artifact root (default: <data-dir>/artifacts).")
    String artifactRoot;

    @CommandLine.Option(names = BootstrapOptions.OPT_STACKTRACE,
            description = "Print the stack trace of a failure to stderr.")
    boolean stacktrace;

    @Override
    public void run() {
        throw new ParameterException(spec.commandLine(), "Missing required subcommand");
    }
}
