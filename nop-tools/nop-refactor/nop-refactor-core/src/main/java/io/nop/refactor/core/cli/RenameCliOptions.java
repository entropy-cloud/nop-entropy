package io.nop.refactor.core.cli;

import io.nop.refactor.core.NopRefactorException;

import java.util.ArrayList;
import java.util.List;

/**
 * The rename subcommand's parsed command line (plan 2655/WI-R1, adjudication
 * 4 — a parallel record next to {@link RefactorOptions}, not a second ruleset
 * grammar): {@code rename <preview|apply> (--symbol <fqn> | --file <p>
 * --offset <n>) --new-name <id> [--json] <paths...>}. Hand-written
 * fail-closed parsing along the RefactorOptions precedent — every illegal
 * input throws with the usage line attached, which the CLI maps to exit
 * code 2. {@code --rules} is not applicable: the rename face has no ruleset
 * (plan 12 isomorphism), and the locator pair is exactly-one, mirroring the
 * GraphQL RenameInput field-for-field (plan 12 adjudication: the separate
 * {@code --file}/{@code --offset} flags, no merged syntax).
 *
 * @param mode    preview (dry-run, nothing written) or apply (per-file write)
 * @param fqn     the FQN locator form (mutually exclusive with file+offset)
 * @param file    the offset locator's file (requires {@code offset})
 * @param offset  the offset locator's byte offset (requires {@code file})
 * @param newName a valid identifier (the RenameRequest contract)
 * @param language the SPI language id selecting the resolver adapter
 *                 (plan 2658/WI-R2 adjudication 1; default {@code java} so
 *                 the R1 no-flag call form keeps its behavior on a
 *                 multi-provider classpath)
 * @param json    render the same payload as machine-readable JSON
 * @param targets positional target files or directories — the rename's
 *                search domain (at least one)
 */
public record RenameCliOptions(RefactorOptions.Mode mode, String fqn, String file, Long offset,
                               String newName, String language, boolean json,
                               List<String> targets) {

    public RenameCliOptions {
        if (mode == null)
            throw new NopRefactorException("rename requires a mode token (preview|apply) "
                    + "immediately after 'rename' — no silent default\n" + usage());
        if (targets == null || targets.isEmpty())
            throw new NopRefactorException("at least one target file or directory is required "
                    + "(the module file set is the rename's search domain)\n" + usage());
        targets = List.copyOf(targets);
        // the --language default keeps the R1 no-flag call form byte-identical
        // on a multi-provider classpath (plan 2658 adjudication 1); a blank
        // explicit value is a usage error, never a silent default
        if (language == null) {
            language = "java";
        } else if (language.isBlank()) {
            throw new NopRefactorException("--language requires a non-blank language id "
                    + "(fail-closed)\n" + usage());
        }
        boolean hasFqn = fqn != null && !fqn.isBlank();
        boolean hasFile = file != null && !file.isBlank();
        if (hasFile != (offset != null))
            throw new NopRefactorException("the offset locator needs both '--file <p>' and "
                    + "'--offset <n>' (got " + (hasFile ? "only --file" : "only --offset")
                    + "; fail-closed)\n" + usage());
        if (hasFqn == (hasFile && offset != null))
            throw new NopRefactorException("rename requires exactly one of the two locator "
                    + "forms ('--symbol <fqn>', or '--file <p> --offset <n>'); got "
                    + (hasFqn ? "both" : "neither") + " (fail-closed)\n" + usage());
        if (newName == null || !newName.matches("[A-Za-z_$][A-Za-z0-9_$]*"))
            throw new NopRefactorException("rename requires a valid identifier as "
                    + "'--new-name' (got " + (newName == null ? "null" : "'" + newName + "'")
                    + "; fail-closed)\n" + usage());
    }

    /**
     * Parses the rename argument vector fail-closed: the bootstrap token must
     * be {@code rename}, the next token must be preview|apply, and unknown
     * flags, missing flag values, and non-numeric offsets all throw with the
     * usage line (exit code 2 territory, never a guessed default).
     */
    public static RenameCliOptions parse(String... args) {
        if (args == null || args.length == 0)
            throw new NopRefactorException(usage());
        if (!"rename".equals(args[0]))
            throw new NopRefactorException("unknown subcommand '" + args[0]
                    + "' (the rename parser handles the 'rename' bootstrap token only)\n"
                    + usage());
        int i = 1;
        if (i >= args.length)
            throw new NopRefactorException("rename requires a mode token (preview|apply) "
                    + "immediately after 'rename'\n" + usage());
        RefactorOptions.Mode mode;
        if ("preview".equals(args[i]))
            mode = RefactorOptions.Mode.PREVIEW;
        else if ("apply".equals(args[i]))
            mode = RefactorOptions.Mode.APPLY;
        else if (args[i].startsWith("--"))
            throw new NopRefactorException("rename requires a mode token (preview|apply) "
                    + "immediately after 'rename' — no silent default\n" + usage());
        else
            throw new NopRefactorException("unknown rename mode '" + args[i]
                    + "' (expected preview|apply)\n" + usage());
        i++;

        String fqn = null;
        String file = null;
        Long offset = null;
        String newName = null;
        String language = null;
        boolean json = false;
        List<String> targets = new ArrayList<>();
        for (; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--symbol" -> fqn = flagValue(args, i++);
                case "--file" -> file = flagValue(args, i++);
                case "--offset" -> {
                    String raw = flagValue(args, i++);
                    try {
                        offset = Long.valueOf(raw);
                    } catch (NumberFormatException e) {
                        throw new NopRefactorException("--offset requires a numeric byte "
                                + "offset (got '" + raw + "'; fail-closed)\n" + usage());
                    }
                }
                case "--new-name" -> newName = flagValue(args, i++);
                case "--language" -> language = flagValue(args, i++);
                case "--json" -> json = true;
                default -> {
                    if (arg.startsWith("--"))
                        throw new NopRefactorException("unknown option '" + arg + "'\n"
                                + usage());
                    targets.add(arg);
                }
            }
        }
        return new RenameCliOptions(mode, fqn, file, offset, newName, language, json,
                targets);
    }

    private static String flagValue(String[] args, int index) {
        if (index + 1 >= args.length)
            throw new NopRefactorException(args[index] + " requires a value\n" + usage());
        return args[index + 1];
    }

    public boolean isFqnForm() {
        return fqn != null && !fqn.isBlank();
    }

    public boolean isOffsetForm() {
        return !isFqnForm();
    }

    public static String usage() {
        return "usage: nop-refactor rename <preview|apply> (--symbol <fqn> | --file <p> "
                + "--offset <n>) --new-name <id> [--language <id>] [--json] <file|dir>...";
    }
}
