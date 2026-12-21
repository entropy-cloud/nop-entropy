package io.nop.git.cli;

import io.nop.git.api.DiffOptions;
import io.nop.git.api.NopGitDiffEntry;
import io.nop.git.api.NopGitException;

import java.util.ArrayList;
import java.util.List;

import static io.nop.git.cli.GitCompatCli.CliContext;
import static io.nop.git.cli.GitCompatCli.EXIT_OK;
import static io.nop.git.cli.GitOutputFormatter.diffStat;

/**
 * {@code git diff}: unified diff text for the index-vs-worktree /
 * {@code --cached} / {@code <rev>}-vs-worktree shapes, {@code --stat} for the
 * diffstat layout. Exit 0 regardless of whether a diff exists (native
 * behavior without --exit-code).
 */
final class DiffCommand {

    private DiffCommand() {
    }

    static int run(CliContext ctx, List<String> args) {
        boolean cached = false;
        boolean stat = false;
        String rev = null;
        List<String> paths = new ArrayList<>();
        boolean afterSeparator = false;
        for (String arg : args) {
            if (arg.startsWith("--nop-git-internal"))
                continue;
            switch (arg) {
                case "--cached" -> cached = true;
                case "--stat" -> stat = true;
                case "--" -> afterSeparator = true;
                default -> {
                    if (arg.startsWith("-")) {
                        ctx.err().println("error: unknown option `" + strip(arg) + "'");
                        return GitCompatCli.EXIT_USAGE;
                    }
                    if (afterSeparator) {
                        paths.add(arg); // after "--" everything is a path
                    } else if (rev == null && paths.isEmpty()) {
                        rev = arg; // first non-option arg: <rev> shape
                    } else {
                        paths.add(arg);
                    }
                }
            }
        }

        // F-nop-git-07: the pathspec used to be collected and silently
        // ignored, amplifying the diff scope with exit 0; fail loudly as a
        // usage error instead of reporting a wider diff than requested
        if (!paths.isEmpty()) {
            ctx.err().println("error: nop-git diff does not support pathspec limiting; "
                    + "unhandled paths: " + String.join(" ", paths));
            return GitCompatCli.EXIT_USAGE;
        }
        if (cached && rev != null) {
            // the rev was silently dropped when --cached was also given
            ctx.err().println("error: --cached cannot be combined with a revision");
            return GitCompatCli.EXIT_USAGE;
        }

        DiffOptions options = cached ? new DiffOptions(true, null, stat)
                : new DiffOptions(false, rev, stat);

        try (var svc = ctx.openRepo()) {
            if (stat) {
                List<NopGitDiffEntry> entries = svc.diff(options);
                diffStat(entries).forEach(ctx.out()::println);
            } else {
                svc.unifiedDiff(options).forEach(ctx.out()::println);
            }
            return EXIT_OK;
        } catch (NopGitException e) {
            return GitCompatCli.nativeFatal(ctx, e);
        }
    }

    private static String strip(String arg) {
        return arg.startsWith("--") ? arg.substring(2) : arg.substring(1);
    }
}
