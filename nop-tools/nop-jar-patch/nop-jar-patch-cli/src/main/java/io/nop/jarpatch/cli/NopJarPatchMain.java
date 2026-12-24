package io.nop.jarpatch.cli;

import io.nop.jarpatch.core.creator.PatchCreator;
import io.nop.jarpatch.core.applier.PatchApplier;
import io.nop.jarpatch.core.applier.ApplyReport;
import io.nop.jarpatch.core.creator.PatchCreator.CreateReport;
import io.nop.jarpatch.core.merge.PatchMerger;
import io.nop.jarpatch.core.merge.PatchMerger.MergeResult;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Standalone nop-jar-patch CLI (design §9). Entry point {@link #main} is the
 * only place allowed to call System.exit; embedded callers use {@link #run}.
 */
@Command(name = "nop-jar-patch",
        mixinStandardHelpOptions = true,
        version = "nop-jar-patch 1.0",
        description = "Jar / Spring Boot fat jar entry-level diff, patch and merge tool",
        subcommands = {CreateCommand.class, ApplyCommand.class, MergeCommand.class})
public class NopJarPatchMain implements Callable<Integer> {
    @Override
    public Integer call() {
        return 0; // no subcommand: picocli prints usage
    }

    public static int run(String[] args) {
        return run(args, System.out, System.err);
    }

    public static int run(String[] args, java.io.PrintStream out, java.io.PrintStream err) {
        try {
            return new CommandLine(new NopJarPatchMain())
                    .addSubcommand("create", new CreateCommand())
                    .addSubcommand("apply", new ApplyCommand())
                    .addSubcommand("merge", new MergeCommand())
                    .execute(args);
        } catch (Exception e) {
            err.println("error: " + e.getMessage());
            return 1;
        }
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }
}
