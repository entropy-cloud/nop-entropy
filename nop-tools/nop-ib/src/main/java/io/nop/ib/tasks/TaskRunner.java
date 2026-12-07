package io.nop.ib.tasks;

import io.nop.ib.NopIbException;
import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Executes one declared code-generation task against one module (design 08 §三):
 * fingerprint skip → classpath materialization (IB-T2) → forked JVM exec
 * (IB-T3) → outputs existence validation → fingerprint write. Every failure
 * mode returns {@code ok=false} with a reason — there is no silent-skip path
 * (IB-T6).
 */
public final class TaskRunner {
    /** task watchdog (design 08 §三); generous default, sysprop overridable */
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMillis(
            Long.getLong("nop.ib.taskTimeoutMillis", 300_000));
    private static final int MAX_STDERR_BYTES = 256 * 1024;

    private final IbModel model;
    private final Path repoRoot;
    private final Duration timeout;
    /** recorded outcomes of this runner instance, for the run feedback contract */
    private final List<Map<String, Object>> record = new ArrayList<>();

    public TaskRunner(IbModel model, Path repoRoot) {
        this(model, repoRoot, DEFAULT_TIMEOUT);
    }

    public TaskRunner(IbModel model, Path repoRoot, Duration timeout) {
        this.model = model;
        this.repoRoot = repoRoot;
        this.timeout = timeout != null ? timeout : DEFAULT_TIMEOUT;
    }

    public List<Map<String, Object>> getRecord() {
        return record;
    }

    public record TaskResult(boolean ok, String kind, String reason, String stderrTail) {
    }

    /**
     * Runs one task for one module. kind ∈ skipped|executed (on ok), failed
     * otherwise; reason carries the failure summary; stderrTail the last lines
     * of a failed exec.
     */
    public TaskResult run(IbModule module, TaskConfig task) {
        Path moduleDir = moduleBasedir(module);
        try {
            return runChecked(module, task, moduleDir);
        } catch (Exception e) {
            String reason = "task '" + task.name + "' setup failed: " + e;
            recordTask(task.name, "failed", reason);
            return new TaskResult(false, "failed", reason, null);
        }
    }

    private TaskResult runChecked(IbModule module, TaskConfig task, Path moduleDir) throws Exception {
        // classpath materialization (IB-T2): compile/runtime -> main, test -> test
        ClasspathMaterializer materializer = new ClasspathMaterializer(model);
        ClasspathMaterializer.Materialized cp = "test".equals(task.exec.classpathScope)
                ? materializer.testClasspath(module)
                : materializer.mainClasspath(module);
        if (!cp.complete()) {
            return fail(task, "classpath incomplete for task '" + task.name + "' in "
                    + module.getArtifactId() + "; missing: " + String.join(", ", cp.missing()));
        }

        List<String> inputFiles = expand(moduleDir, task.inputs);
        List<String> outputsPresent = expand(moduleDir, task.outputs);
        String inputsHash = hashInputs(moduleDir, inputFiles, task, cp.entries());

        TaskFingerprint fp = TaskFingerprint.load(moduleDir, task.name);
        if (fp != null && fp.matches(inputsHash, outputsPresent)) {
            recordTask(task.name, "skipped", null);
            return new TaskResult(true, "skipped", null, null);
        }

        List<String> cmd = buildCommand(task, cp.entries().stream()
                .map(e -> repoRoot.resolve(e).toString())
                .reduce((a, b) -> a + File.pathSeparator + b).orElse(""), moduleDir);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(moduleDir.toFile());
        pb.redirectErrorStream(false);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD); // stdout is not part of the contract; stderr is
        Process process = io.nop.ib.runtime.ChildProc.startWithEofStdin(pb);
        io.nop.ib.runtime.ProcessTracker.register(repoRoot, process);
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        Thread errPump = new Thread(() -> {
            try (var errStream = process.getErrorStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = errStream.read(chunk)) != -1) {
                    if (errBuf.size() < MAX_STDERR_BYTES) {
                        int allow = Math.min(n, MAX_STDERR_BYTES - errBuf.size());
                        errBuf.write(chunk, 0, allow);
                    }
                }
            } catch (IOException ignored) {
                // stream torn down when process exits or is killed
            }
        }, "nop-ib-task-stderr");
        errPump.setDaemon(true);
        errPump.start();
        try {
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
                errPump.join(2_000L);
                return fail(task, "task '" + task.name + "' timed out after "
                        + timeout.toMillis() + "ms (killed)", tail(errBuf.toByteArray()));
            }
            errPump.join(2_000L);
            int exit = process.exitValue();
            if (exit != 0) {
                String t = tail(errBuf.toByteArray());
                return fail(task, "task '" + task.name + "' exited " + exit + " in "
                        + module.getArtifactId() + (t != null ? ";\nstderr tail:\n" + t : ""), t);
            }
        } catch (InterruptedException e) {
            io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
            Thread.currentThread().interrupt();
            return fail(task, "task '" + task.name + "' interrupted (killed)");
        } finally {
            io.nop.ib.runtime.ProcessTracker.unregister(repoRoot, process);
        }

        List<String> outputsAfter = expand(moduleDir, task.outputs);
        if (outputsAfter.isEmpty()) {
            return fail(task, "task '" + task.name + "' produced no outputs matching "
                    + String.join(", ", task.outputs));
        }
        new TaskFingerprint(inputsHash, outputsAfter).save(moduleDir, task.name);
        recordTask(task.name, "executed", null);
        return new TaskResult(true, "executed", null, null);
    }

    private List<String> buildCommand(TaskConfig task, String classpath, Path moduleDir) {
        List<String> cmd = new ArrayList<>();
        cmd.add(javaHome() + File.separator + "bin" + File.separator + "java");
        cmd.add("-cp");
        cmd.add(classpath);
        cmd.add(task.exec.mainClass);
        if ("xscript".equals(task.exec.type)) {
            // audit IB-A-009 residual (plan 2602): Path.startsWith already gives
            // component-level containment; resolve real paths so a symlink (in the
            // script path or the repo root itself) cannot smuggle an escape past
            // the check that normalize() alone misses.
            Path resolvedScript;
            Path repoReal;
            try {
                Path abs = moduleDir.resolve(task.exec.script).toAbsolutePath().normalize();
                // the script file may not exist yet (escape-rejection happens
                // BEFORE execution) — real-resolve the existing parent chain and
                // append the file name; if even the parent cannot be resolved,
                // containment still fails via the normalized path check below
                Path parent = abs.getParent();
                try {
                    resolvedScript = parent.toRealPath().resolve(abs.getFileName());
                } catch (java.io.IOException parentUnresolvable) {
                    resolvedScript = abs;
                }
                repoReal = repoRoot.toAbsolutePath().normalize().toRealPath();
            } catch (java.io.IOException e) {
                throw new NopIbException("task '" + task.name
                        + "' exec.script path cannot be resolved: " + task.exec.script, e);
            }
            if (!resolvedScript.startsWith(repoReal)) {
                throw new NopIbException("task '" + task.name
                        + "' exec.script escapes repo root: " + task.exec.script);
            }
            cmd.add(resolvedScript.toString());
        }
        cmd.addAll(task.exec.arguments);
        return cmd;
    }

    private Path moduleBasedir(IbModule module) {
        String basedir = module.getBasedir();
        return (basedir == null || basedir.isEmpty()) ? repoRoot : repoRoot.resolve(basedir).normalize();
    }

    /** expands globs under moduleDir to repo-relative FILES (directories excluded) */
    private List<String> expand(Path moduleDir, List<String> globs) throws IOException {
        List<java.util.regex.Pattern> patterns = new ArrayList<>();
        for (String g : globs)
            patterns.add(GlobMatcher.compile(g));
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(moduleDir))
            return out;
        try (var stream = Files.walk(moduleDir)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String rel = moduleDir.relativize(p).toString().replace('\\', '/');
                for (var pat : patterns) {
                    if (GlobMatcher.matches(pat, rel)) {
                        out.add(rel);
                        break;
                    }
                }
            });
        }
        out.sort(String::compareTo);
        return out;
    }

    private String hashInputs(Path moduleDir, List<String> inputFiles,
                              TaskConfig task, List<String> cpEntries) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        // DF-07 (CORE-04): fold normalized exec definition and classpath entries
        // (mtime+size of jars and classes inside reactor dirs) into the task
        // fingerprint so argument/generator changes invalidate cached skips.
        md.update("#exec:".getBytes(StandardCharsets.UTF_8));
        md.update(JsonOut.write(task.exec.toMap()).getBytes(StandardCharsets.UTF_8));
        md.update("\n".getBytes(StandardCharsets.UTF_8));
        for (String entry : cpEntries) {
            Path p = repoRoot.resolve(entry);
            md.update("#cp:".getBytes(StandardCharsets.UTF_8));
            md.update(entry.getBytes(StandardCharsets.UTF_8));
            if (Files.isRegularFile(p)) {
                var attrs = Files.readAttributes(p, java.nio.file.attribute.BasicFileAttributes.class);
                md.update((":" + attrs.size() + ":" + attrs.lastModifiedTime().toMillis() + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            } else if (Files.isDirectory(p)) {
                try (var stream = Files.walk(p)) {
                    for (Path f : stream.filter(Files::isRegularFile).sorted().toList()) {
                        var attrs = Files.readAttributes(f, java.nio.file.attribute.BasicFileAttributes.class);
                        String rel = p.relativize(f).toString().replace('\\', '/');
                        md.update((":" + rel + ":" + attrs.size() + ":"
                                + attrs.lastModifiedTime().toMillis() + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
        }
        for (String rel : inputFiles) {
            md.update(rel.getBytes(StandardCharsets.UTF_8));
            // audit IB-A-023 (plan 2602): stream the digest instead of reading the
            // whole file into memory — a generated tree input used to spike the heap
            try (var in = Files.newInputStream(moduleDir.resolve(rel))) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0)
                    md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private TaskResult fail(TaskConfig task, String reason) {
        return fail(task, reason, null);
    }

    private TaskResult fail(TaskConfig task, String reason, String stderrTail) {
        recordTask(task.name, "failed", reason);
        return new TaskResult(false, "failed", reason, stderrTail);
    }

    private void recordTask(String name, String kind, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("kind", kind);
        if (reason != null)
            m.put("reason", reason);
        record.add(m);
    }

    static String tail(byte[] stderr) {
        if (stderr == null || stderr.length == 0)
            return null;
        String s = new String(stderr, StandardCharsets.UTF_8);
        String[] lines = s.split("\n");
        int from = Math.max(0, lines.length - 20);
        return String.join("\n", java.util.Arrays.copyOfRange(lines, from, lines.length));
    }

    private static String javaHome() {
        String home = System.getProperty("java.home");
        return home != null ? home : "java";
    }
}
