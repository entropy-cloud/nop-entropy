package io.nop.cli.commands;

import io.nop.core.lang.json.JsonTool;
import io.nop.jq.IJsonQuery;
import io.nop.jq.JqEngine;
import io.nop.jq.file.JqFileSupport;
import io.nop.jq.file.JqFileSupport.DataFormat;
import picocli.CommandLine;

import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

@CommandLine.Command(
        name = "jq",
        mixinStandardHelpOptions = true,
        description = "Execute jq expression against JSON/YAML input; optionally write a single result to a file."
)
public class CliJqCommand implements Callable<Integer> {

    @CommandLine.Parameters(index = "0", description = "jq expression")
    String expression;

    @CommandLine.Option(names = {"-i", "--input"}, description = "JSON/YAML input file (default: stdin)")
    File inputFile;

    @CommandLine.Option(names = {"-o", "--output"}, description = "Write the single result to this file")
    File outputFile;

    @CommandLine.Option(names = {"-w", "--write"}, description = "Write the single result back to -i/--input")
    boolean writeBack;

    @CommandLine.Option(names = {"--dry-run"}, description = "Print the result without writing any file")
    boolean dryRun;

    @CommandLine.Option(names = {"--input-format"}, description = "Input format: json|yaml|auto")
    String inputFormat;

    @CommandLine.Option(names = {"--output-format"}, description = "Output format: json|yaml|auto")
    String outputFormat;

    @CommandLine.Option(names = {"--backup"}, description = "Copy the target to <name>.bak before writing")
    boolean backup;

    @Override
    public Integer call() {
        if (outputFile != null && writeBack) {
            System.err.println("-o/--output and -w/--write are mutually exclusive; specify only one");
            return CommandLine.ExitCode.USAGE;
        }
        if (writeBack && inputFile == null) {
            System.err.println("-w/--write requires -i/--input");
            return CommandLine.ExitCode.USAGE;
        }

        String text;
        try {
            text = inputFile != null
                    ? Files.readString(inputFile.toPath())
                    : new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.nio.file.NoSuchFileException e) {
            System.err.println("Input file not found: " + e.getFile());
            return CommandLine.ExitCode.USAGE;
        } catch (Exception e) {
            e.printStackTrace();
            return 5;
        }

        Object root;
        try {
            DataFormat format = inputFile != null
                    ? JqFileSupport.detectFormat(inputFile.getName(), explicitFormat(inputFormat))
                    : JqFileSupport.detectFormat(null, explicitFormat(inputFormat));
            // Keep the historical CLI behavior: all JSON input is non-strict
            // (comments, trailing commas, unquoted keys remain accepted).
            root = JqFileSupport.parse(text, format, false);
        } catch (Exception e) {
            e.printStackTrace();
            return 5;
        }

        IJsonQuery query;
        try {
            query = JqEngine.compile(expression);
        } catch (Exception e) {
            e.printStackTrace();
            return 3;
        }

        List<Object> results;
        try {
            results = query.apply(root);
        } catch (Exception e) {
            e.printStackTrace();
            return 5;
        }

        // A bare --dry-run without -o/-w is a read-only query: print all results
        // with the original exit-code contract instead of enforcing single output.
        boolean writeIntent = outputFile != null || writeBack;
        if (!writeIntent) {
            PrintStream out = System.out;
            for (Object result : results) {
                out.println(JsonTool.stringify(result));
            }
            return 0;
        }

        try {
            JqFileSupport.requireSingleOutput(results);
        } catch (IllegalArgumentException e) {
            e.printStackTrace();
            return results == null || results.isEmpty() ? 4 : 5;
        }

        try {
            String targetPath = outputFile != null ? outputFile.getName()
                    : (writeBack && inputFile != null ? inputFile.getName() : null);
            String explicit = explicitFormat(outputFormat);
            DataFormat format = JqFileSupport.detectFormat(targetPath, explicit);
            if (explicit != null && targetPath != null
                    && format != JqFileSupport.detectFormat(targetPath, null)) {
                System.err.println("Warning: output format " + format.id()
                        + " differs from the target file extension");
            }
            String content = JqFileSupport.serialize(
                    JqFileSupport.normalizeNumbers(results.get(0)), format);

            if (dryRun) {
                System.out.println(content);
                return 0;
            }

            Path target = outputFile != null ? outputFile.toPath() : inputFile.toPath();
            if (backup && Files.exists(target)) {
                // -o may name a new file: there is nothing to back up in that case
                Path bak = target.resolveSibling(target.getFileName().toString() + ".bak");
                Files.copy(target, bak, StandardCopyOption.REPLACE_EXISTING);
            }
            writeFileAtomically(target, content);
            return 0;
        } catch (Exception e) {
            e.printStackTrace();
            return 5;
        }
    }

    /**
     * Write via a same-directory temporary file and ATOMIC_MOVE so readers never observe a
     * partially written document. Protected for test observability, mirroring
     * CliWatchZipCommand.performZipUpdate.
     */
    protected void writeFileAtomically(Path target, String content) throws Exception {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp-" + UUID.randomUUID());
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static String explicitFormat(String value) {
        if (value == null || value.trim().isEmpty() || "auto".equalsIgnoreCase(value.trim()))
            return null;
        return value;
    }
}
