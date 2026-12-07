package io.nop.ib.engine;

import io.nop.ib.NopIbException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Working-tree change detection for {@code --changed} (uncommitted edits vs HEAD,
 * the AI loop's default baseline since commits land per task).
 */
public final class GitChanges {
    private GitChanges() {
    }

    public static List<String> changedPaths(Path repoRoot) {
        List<String> paths = new ArrayList<>();
        // DF-16 (CORE-13): disable C-quoting and use NUL-delimited output so non-ASCII
        // and quoted paths never mismatch moduleForPath.
        paths.addAll(runGitNul(repoRoot, "-c", "core.quotePath=false", "diff", "--name-only", "-z", "HEAD"));
        paths.addAll(runGitNul(repoRoot, "-c", "core.quotePath=false", "ls-files", "--others", "--exclude-standard", "-z"));
        return paths.stream()
                .filter(p -> !p.startsWith(".nop-ib/") && !p.startsWith("_tmp/")
                        && !p.contains("/.nop-ib/") && !p.contains("/_tmp/"))
                .distinct().sorted().toList();
    }

    private static List<String> runGitNul(Path repoRoot, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        for (String arg : args)
            cmd.add(arg);
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(repoRoot.toFile());
            pb.redirectErrorStream(false);
            // audit IB-A-032 (plan 2602): stderr must be consumed — an unread
            // stderr pipe can fill and deadlock the git child on large-repo
            // warnings; redirect to the service stderr instead of buffering
            pb.redirectError(java.lang.ProcessBuilder.Redirect.INHERIT);
            Process process = io.nop.ib.runtime.ChildProc.startWithEofStdin(pb);
            byte[] raw;
            try (var in = process.getInputStream()) {
                raw = in.readAllBytes();
            }
            int code = process.waitFor();
            if (code != 0)
                throw new NopIbException("git " + String.join(" ", args) + " failed with exit " + code);
            List<String> out = new ArrayList<>();
            int start = 0;
            for (int i = 0; i < raw.length; i++) {
                if (raw[i] == 0) {
                    if (i > start) {
                        String entry = new String(raw, start, i - start, StandardCharsets.UTF_8);
                        if (!entry.isBlank())
                            out.add(entry);
                    }
                    start = i + 1;
                }
            }
            if (start < raw.length) {
                String entry = new String(raw, start, raw.length - start, StandardCharsets.UTF_8);
                if (!entry.isBlank())
                    out.add(entry);
            }
            return out;
        } catch (IOException e) {
            throw new NopIbException("failed to run git", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NopIbException("interrupted while running git");
        }
    }
}
