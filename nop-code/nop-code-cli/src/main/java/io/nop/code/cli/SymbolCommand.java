package io.nop.code.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * {@code symbol} parent command (design §3.3): a pure grouping node. Every query lives in a
 * subcommand; running the parent alone is a usage error like the root command, not an unmatched
 * argument.
 */
@Command(name = "symbol", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        subcommands = {SymbolFindCommand.class, SymbolGetCommand.class, SymbolOutlineCommand.class,
                SymbolSourceCommand.class, SymbolRefsCommand.class,
                SymbolTypeHierarchyCommand.class, SymbolCallHierarchyCommand.class},
        description = "Query indexed symbols.")
public class SymbolCommand implements Runnable {
    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        throw new CommandLine.ParameterException(spec.commandLine(), "Missing required subcommand");
    }
}
