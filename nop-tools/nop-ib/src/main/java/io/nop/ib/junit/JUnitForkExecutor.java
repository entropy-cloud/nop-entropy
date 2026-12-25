package io.nop.ib.junit;

import io.nop.ib.NopIbException;
import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.json.JsonIn;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.util.BoundedLines;
import io.nop.ib.util.BoundedTailBuffer;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Parent-side orchestrator for the forked JUnit JVM (design 02-test-execution §三):
 * cwd = module basedir; classpath = materialized ordered entries (test-classes →
 * classes → deps), never merged across modules; JVM options = the module's
 * effective argLine (unresolvable ${...} placeholders are dropped with a warning —
 * they belong to Maven profile machinery like jacoco); snapshot recording is
 * explicitly disabled; batch watchdog kills a hung fork.
 *
 * <p>The JUnit platform artifacts come from the module's own resolved test
 * classpath; nop-ib only adds the version-matched junit-platform-launcher jar
 * (version read from junit-platform-commons on that classpath) plus the runner
 * class directory.
 */
public final class JUnitForkExecutor {
    /** per-fork batch timeout (design 02 §七); configurable per run (plan 2609 W2: read via IbTimeouts). */
    public static final Duration DEFAULT_BATCH_TIMEOUT = io.nop.ib.runtime.IbTimeouts.forkTimeout();

    private final IbModel model;
    private Duration timeout = DEFAULT_BATCH_TIMEOUT;
    private java.util.List<String> resetters = java.util.List.of();
    private java.util.function.Consumer<String> progress = line -> { };

    public JUnitForkExecutor(IbModel model) {
        this.model = model;
    }

    public JUnitForkExecutor timeout(Duration timeout) {
        this.timeout = timeout;
        return this;
    }

    /** Reset hooks are also needed by the non-worker (differential rerun) fork. */
    public JUnitForkExecutor resetters(java.util.List<String> resetters) {
        this.resetters = resetters == null ? java.util.List.of() : resetters;
        return this;
    }

    /** Live per-class progress sink (formatted `[nop-ib]` lines). */
    public JUnitForkExecutor progress(java.util.function.Consumer<String> progress) {
        this.progress = progress != null ? progress : line -> { };
        return this;
    }

    public record ForkResult(int exitCode, Map<String, Object> summary, List<String> warnings) {
    }

    public ForkResult execute(IbModule module, ClasspathMaterializer.Materialized classpath,
                              List<String> testClasses) {
        return execute(module, classpath, testClasses, timeout);
    }

    /**
     * Per-call timeout: the differential rerun derives it from the worker-measured
     * class time (design 06 WR-D4) — this executor instance is shared across
     * concurrent retries, so a mutable field would race.
     */
    public ForkResult execute(IbModule module, ClasspathMaterializer.Materialized classpath,
                              List<String> testClasses, Duration batchTimeout) {
        return execute(module, classpath, testClasses, batchTimeout, null);
    }

    /**
     * Tagged variant: a non-blank {@code logTag} (e.g. {@code "rerun"}) marks the
     * fork-log file name so a differential-rerun dump is distinguishable from the
     * worker-run dump for the same class.
     */
    public ForkResult execute(IbModule module, ClasspathMaterializer.Materialized classpath,
                              List<String> testClasses, Duration batchTimeout, String logTag) {
        List<String> warnings = new ArrayList<>();
        String platformVersion = detectPlatformVersion(classpath.entries());
        if (platformVersion == null) {
            warnings.add("junit-platform-commons not found on module test classpath");
            return new ForkResult(-3, Map.of(), warnings);
        }
        Path launcherJar = locateLauncherJar(platformVersion);
        if (launcherJar == null) {
            warnings.add("junit-platform-launcher " + platformVersion + " missing in local repos");
            return new ForkResult(-3, Map.of(), warnings);
        }
        Path nopIbClasses = locateRunnerClasses();
        if (nopIbClasses == null) {
            warnings.add("nop-ib runner classes not found");
            return new ForkResult(-3, Map.of(), warnings);
        }

        Path resultFile;
        try {
            resultFile = Files.createTempFile("nop-ib-junit-", ".json");
        } catch (IOException e) {
            throw new NopIbException("cannot create junit result temp file", e);
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(javaHomeBin("java"));
        // module argLine from the model; unresolvable ${...} tokens are dropped
        // with a per-token warning (they belong to Maven profile machinery)
        String argLine = module.getSurefireArgLine();
        if (argLine != null && !argLine.isBlank()) {
            for (String token : tokenizeArgLine(argLine)) {
                // @{...} is surefire late-binding (jacoco argLine) — Maven machinery,
                // dropped with a warning. ${g:a:type} IS resolvable from the module
                // classpath (mockito javaagent etc.): substitute and keep the token.
                if (token.contains("@{")) {
                    warnings.add("argLine token dropped (unresolvable placeholder): " + token);
                    continue;
                }
                if (token.contains("${")) {
                    String resolved = resolveArgLineToken(token, classpath.entries());
                    if (resolved != null)
                        cmd.add(resolved);
                    else
                        warnings.add("argLine token dropped (unresolvable placeholder): " + token);
                    continue;
                }
                cmd.add(token);
            }
        }
        cmd.add("-Dnop.autotest.force-save-output=" + Boolean.getBoolean("nop.ib.force-save"));
        // JFR diagnostics: -Dnop.ib.jfr=<dir> enables per-fork recordings with
        // allocation + execution sampling (settings=profile).
        String jfrDir = System.getProperty("nop.ib.jfr");
        if (jfrDir != null && !jfrDir.isBlank()) {
            try {
                java.nio.file.Files.createDirectories(java.nio.file.Path.of(jfrDir));
                cmd.add("-XX:StartFlightRecording=dumponexit=true,settings=profile,"
                        + "filename=" + jfrDir + "/jfr-%p.jfr");
            } catch (Exception e) {
                warnings.add("JFR setup failed: " + e);
            }
        }
        cmd.add("-Dnop.autotest.disable-snapshot=false");
        cmd.add("-Dnop.ib.resetters=" + String.join(",", resetters));
        module.getSurefireSystemProperties().forEach((k, v) -> cmd.add("-D" + k + "=" + v));
        // excludedGroups tag parity (defect 27): forwarded to the runner via a
        // system property (worker protocol unchanged)
        if (module.getSurefireExcludedGroups() != null)
            cmd.add("-Dnop.ib.excludeTags=" + module.getSurefireExcludedGroups());
        // groups tag parity (wave6 6A-2): forwarded to the runner like the
        // excluded counterpart (defect 27 mechanism)
        if (module.getSurefireGroups() != null)
            cmd.add("-Dnop.ib.includeTags=" + module.getSurefireGroups());
        cmd.add("-cp");
        // fork cwd = module basedir; classpath entries are repo-relative -> absolutize
        Path repoRoot = Path.of(model.getRepoRoot());
        List<String> cp = new ArrayList<>();
        for (String entry : classpath.entries()) {
            Path p = Path.of(entry);
            cp.add(p.isAbsolute() ? entry : repoRoot.resolve(entry).toString());
        }
        // surefire normally supplies the platform runtime set at runtime; the fork
        // needs it explicitly, version-matched to the module classpath. Three
        // pieces: junit-jupiter-engine (test API implementation), and — when the
        // module only declares the API split (e.g. jupiter-api without the
        // jupiter aggregate, as OpenPDF does) — junit-platform-engine, which the
        // engine requires and which OutputDirectoryCreator et al. live in.
        if (cp.stream().noneMatch(e -> e.contains("junit-jupiter-engine"))) {
            String jupiterVersion = detectArtifactVersion(cp, "junit-jupiter-");
            if (jupiterVersion != null) {
                Path engineJar = locateArtifactJar("org.junit.jupiter", "junit-jupiter-engine",
                        jupiterVersion, null);
                if (engineJar != null)
                    cp.add(engineJar.toString());
                else
                    warnings.add("junit-jupiter-engine " + jupiterVersion
                            + " not found in local repos - engine missing, tests cannot run");
            } else {
                warnings.add("junit-jupiter version not detectable on classpath");
            }
        }
        if (cp.stream().noneMatch(e -> e.contains("junit-platform-engine"))) {
            Path platformEngine = locateArtifactJar("org.junit.platform", "junit-platform-engine",
                    platformVersion, null);
            if (platformEngine != null)
                cp.add(platformEngine.toString());
            else
                warnings.add("junit-platform-engine " + platformVersion
                        + " not found in local repos - tests cannot run");
        }
        // vintage parity (defect 27): when the module's test classpath carries
        // JUnit 4 (junit:junit) the surefire run executes those classes through
        // junit-vintage-engine (surefire's plugin dependencies supply it — zeebe
        // via zeebe-build-tools). Without it the fork discovers JUnit4 classes as
        // found-but-zero-tests: 35 classes silently executed nothing on
        // zeebe-gateway-grpc (270 vs mvn's 462).
        boolean junit4 = cp.stream().anyMatch(e -> e.matches(".*junit-4[\\d.]*\\.jar"));
        if (junit4 && cp.stream().noneMatch(e -> e.contains("junit-vintage-engine"))) {
            Path vintage = locateArtifactJar("org.junit.vintage", "junit-vintage-engine",
                    platformVersion, null);
            if (vintage != null)
                cp.add(vintage.toString());
            else
                warnings.add("junit4 on classpath but junit-vintage-engine " + platformVersion
                        + " not found in local repos - JUnit4 tests cannot run");
        }
        // guard: a launcher without any TestEngine fails at boot — fall back to
        // surefire instead of a doomed fork (JUnit4-only or exotic stacks)
        if (cp.stream().noneMatch(e -> e.contains("junit-platform-engine"))) {
            warnings.add("no JUnit Platform engine assemblable from module classpath");
            return new ForkResult(-3, Map.of(), warnings);
        }
        cp.add(launcherJar.toString());
        cp.add(nopIbClasses.toString());
        // surefire parity (2026-12-26 fix): surefire injects this property into
        // the forked JVM; tests that spawn a child JVM with the real test
        // classpath (nop-db-migration two-process crash-recovery/lock tests)
        // read it and failed 9/9 with "surefire.test.class.path is not set"
        // under the ib fast path while passing under real Maven surefire.
        // NOTE: "-cp" was already appended at the head of the command, so the
        // property must be inserted directly BEFORE it — anything after "-cp"
        // is consumed as its value by the java launcher.
        String cpString = String.join(java.io.File.pathSeparator, cp);
        cmd.add(cmd.size() - 1, "-Dsurefire.test.class.path=" + cpString);
        cmd.add(cpString);
        cmd.add(IbJUnitRunner.class.getName());
        cmd.add(resultFile.toAbsolutePath().toString());
        cmd.addAll(testClasses);

        if (System.getenv().keySet().stream().anyMatch(k -> k.startsWith("nop.")))
            warnings.add("nop.* environment variables present: they override fork system properties");

        Path argFile;
        try {
            argFile = Files.createTempFile("nop-ib-junit-args-", ".txt");
            StringBuilder argsBuf = new StringBuilder();
            for (int i = 1; i < cmd.size(); i++) {
                argsBuf.append(quoteArgFileToken(cmd.get(i))).append('\n');
            }
            Files.writeString(argFile, argsBuf.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new NopIbException("cannot create junit argfile", e);
        }

        ProcessBuilder pb = new ProcessBuilder(List.of(cmd.get(0), "@" + argFile.toAbsolutePath()));
        pb.directory(model.resolve(module.getBasedir())); // cwd = module basedir, 硬约束
        applySurefireEnvironment(pb, module);
        pb.redirectErrorStream(false);
        // plan 2588: registered while alive so a running-cancel can tree-kill
        // the fork (surefire-parity batch process)
        java.nio.file.Path forkRoot = java.nio.file.Path.of(model.getRepoRoot());
        Process process = null;
        java.nio.file.Path outFile = null;
        try {
            // IB-FIX-11b: 通道型 fork —— stdin 是 surefire 协议控制通道，父端须持写端驱动；
            // 不得做 EOF stdin（IB-FIX-11 第一版误伤：fork 通道立收 EOF → Stream Closed）。
            // 放弃/超时路径的兜底关闭见 finally（IB-FIX-11c）。
            process = pb.start();
            final Process fork = process; // effectively-final view for the pumps
            io.nop.ib.runtime.ProcessTracker.register(forkRoot, fork);
            // bounded stderr tail: a chatty fork must not OOM the service while
            // its stderr is retained for the failure diagnostics
            BoundedTailBuffer forkErr = new BoundedTailBuffer(64 * 1024);
            Thread errT = new Thread(() -> {
                try (var r = fork.errorReader(StandardCharsets.UTF_8)) {
                    BoundedLines lines = BoundedLines.truncating(r, 64 * 1024);
                    String line;
                    while ((line = lines.readLine()) != null)
                        forkErr.append(line).append('\n');
                } catch (IOException ignored) {
                    // stream closed at process teardown
                }
            }, "nop-ib-junit-err");
            errT.setDaemon(true);
            errT.start();
            // stdout MUST be drained continuously: a chatty test class fills the
            // 64KB pipe and the fork deadlocks on System.out.write until the batch
            // watchdog kills it — this path feeds the differential rerun, so the
            // deadlock used to turn every noisy failed class into a 300s stall.
            // The runner's result document travels via the temp file, not stdout.
            // stdout goes to a temp FILE, never into a full in-memory String:
            // chatty forks produced >100MB logs and OOM'd the 4G service JVM in
            // dumpForkLog's string concatenation. Only the tail stays in memory.
            java.util.concurrent.atomic.AtomicReference<String> outTail =
                    new java.util.concurrent.atomic.AtomicReference<>("");
            outFile = Files.createTempFile("nop-ib-forkout-", ".log");
            java.io.BufferedWriter outWriter = Files.newBufferedWriter(outFile, StandardCharsets.UTF_8);
            Thread outT = new Thread(() -> {
                try (var r = fork.inputReader(StandardCharsets.UTF_8);
                     java.io.BufferedWriter w = outWriter) {
                    BoundedLines lines = BoundedLines.truncating(r, 1024 * 1024);
                    String line;
                    while ((line = lines.readLine()) != null) {
                        if (line.startsWith(IbJUnitRunner.PROTOCOL_PREFIX)) {
                            Map<String, Object> ev = JsonIn.asMapOrEmpty(JsonIn.silentParse(
                                    line.substring(IbJUnitRunner.PROTOCOL_PREFIX.length())));
                            if (ev.get("event") != null) {
                                for (String progressLine : JUnitWorkerPool.renderEvent(
                                        module.getArtifactId(), ev))
                                    progress.accept(progressLine);
                                continue;
                            }
                        }
                        w.write(line);
                        w.newLine();
                        outTail.accumulateAndGet(line, (cur, l) -> {
                            String next = cur + l + "\n";
                            return next.length() > 4096
                                    ? next.substring(next.length() - 4096) : next;
                        });
                    }
                } catch (IOException ignored) {
                    // stream closed at process teardown
                }
            }, "nop-ib-junit-out");
            outT.setDaemon(true);
            outT.start();

            boolean finished = process.waitFor(batchTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
                outT.join(2000);
                warnings.add("fork killed by batch watchdog after " + batchTimeout.toSeconds() + "s");
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("tests", 0);
                summary.put("failures", 1);
                summary.put("timedOut", true);
                // a timed-out fork is a failure: dump whatever was captured so far
                dumpForkLog(model, module, logTag, testClasses, outFile,
                        forkErr.toString(), null, summary, warnings);
                Files.deleteIfExists(outFile);
                return new ForkResult(1, summary, warnings);
            }
            errT.join(2000);
            outT.join(2000);

            Map<String, Object> summary = readResultSummary(resultFile, process.exitValue(),
                    forkErr.toString(), outTail.get(), warnings);
            String resultDoc = Files.isRegularFile(resultFile) && Files.size(resultFile) > 0
                    ? Files.readString(resultFile) : null;
            Files.deleteIfExists(resultFile);
            int exit = process.exitValue();
            if (exit != 0)
                dumpForkLog(model, module, logTag, testClasses, outFile,
                        forkErr.toString(), resultDoc, summary, warnings);
            Files.deleteIfExists(outFile);
            if (exit != 0 && exit != 1 && exit != 2)
                warnings.add("unexpected fork exit code: " + exit);
            return new ForkResult(exit, summary, warnings);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                io.nop.ib.runtime.ProcessTracker.killProcessTree(process);
                Thread.currentThread().interrupt();
            }
            throw new NopIbException("failed to run junit fork for " + module.getArtifactId(), e);
        } finally {
            if (process != null)
                io.nop.ib.runtime.ProcessTracker.unregister(forkRoot, process);
            // IB-FIX-11c（2026-12-07）：放弃路径兜底——fork 仍在跑而执行线程已离开
            // （cancel/异常/上层放弃）时，通道写端无人持有即孤儿挂起（实证：测试 JVM 在
            // System.in.read 挂 4.5h）。关闭父端写端 = fork 通道收 EOF = 协议层正常终止；
            // 对已退出进程是 no-op。守护重启导致 ProcessTracker 失忆的孤儿由此不再产生。
            if (process != null && process.isAlive()) {
                try (OutputStream stdinEof = process.getOutputStream()) {
                    // close-only：通知 fork 控制通道 EOF
                } catch (IOException ignored) {
                    // fork 已自行退出
                }
            }
            // audit m1 (plan 2602): resultFile leaked on the watchdog-timeout and
            // exception paths (only the success path deleted it) — every fork
            // crash/timeout dropped a stray JSON in the system tmp dir
            if (resultFile != null) {
                try {
                    Files.deleteIfExists(resultFile);
                } catch (IOException e) {
                    System.err.println("nop-ib fork result temp cleanup failed: " + e);
                }
            }
            if (outFile != null) {
                try {
                    Files.deleteIfExists(outFile);
                } catch (IOException e) {
                    // best-effort temp file cleanup; never affects the test verdict
                    System.err.println("nop-ib fork stdout temp cleanup failed: " + e);
                }
            }
            try {
                Files.deleteIfExists(argFile);
            } catch (IOException e) {
                System.err.println("nop-ib fork argfile temp cleanup failed: " + e);
            }
        }
    }

    private static String quoteArgFileToken(String s) {
        if (s.isEmpty()
                || s.indexOf(' ') >= 0
                || s.indexOf('\t') >= 0
                || s.indexOf('"') >= 0
                || s.indexOf('\\') >= 0) {
            return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
        return s;
    }

    /**
     * Read the runner's result document into a summary map. The result file is
     * PRE-CREATED as an empty temp file before the fork starts (flink
     * observation, defect 17): when the fork JVM cannot even start (e.g. an
     * argLine option rejected by the JDK, Security Manager removal), the file
     * still EXISTS but is EMPTY — treating mere existence as success yielded
     * run=0/failed=0/exit-OK fake green where Maven fails loudly. Only a
     * non-empty parseable document counts as a result; anything else is a
     * crashed fork with failures=1 and the captured stderr/stdout tails.
     */
    static Map<String, Object> readResultSummary(Path resultFile, int exitValue,
                                                 String forkErr, String outTail,
                                                 List<String> warnings) throws IOException {
        Map<String, Object> summary = new LinkedHashMap<>();
        boolean hasDocument = Files.isRegularFile(resultFile) && Files.size(resultFile) > 0;
        if (hasDocument) {
            return JsonIn.asMapOrEmpty(JsonIn.silentParse(Files.readString(resultFile)));
        }
        summary.put("tests", 0);
        summary.put("failures", exitValue == 0 ? 0 : 1);
        summary.put("crashed", true);
        if (forkErr != null && !forkErr.isEmpty()) {
            summary.put("forkError", forkErr.length() > 2000
                    ? forkErr.substring(0, 2000) : forkErr);
        }
        if (outTail != null && !outTail.isEmpty()) {
            summary.put("forkStdoutTail", outTail.length() > 2000
                    ? outTail.substring(outTail.length() - 2000) : outTail);
        }
        warnings.add("fork produced no result document (exit " + exitValue + ")");
        return summary;
    }

    /**
     * Failure diagnostic dump: full fork stdout+stderr to a predictable file under
     * {@code <repoRoot>/_tmp/nop-ib/fork-logs/} (repo scratch convention). The
     * failedDetail surface only carries truncated messages, so a caller that needs
     * the full stack would otherwise have to reproduce the run by hand. Success
     * never writes a log (no growth on green runs); there is no automatic
     * retention/cleanup. On any write failure the path warning is replaced by the
     * IO error (never silently swallowed), and the run verdict is unaffected.
     */
    static void dumpForkLog(IbModel model, IbModule module, String logTag,
                            List<String> testClasses, java.nio.file.Path stdoutFile, String stderr,
                            String resultDoc,
                            Map<String, Object> summary, List<String> warnings) {
        String simple = testClasses == null || testClasses.isEmpty()
                ? "fork"
                : simpleClassName(testClasses.get(0));
        String stamp = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        String tag = logTag == null || logTag.isBlank() ? "" : logTag + "-";
        Path file = Path.of(model.getRepoRoot(), "_tmp", "nop-ib", "fork-logs",
                module.getArtifactId() + "-" + tag + simple + "-" + stamp + ".log");
        try {
            Files.createDirectories(file.getParent());
            // 流式落盘：fork stdout 可达上百 MB，绝不在服务 JVM 内整体拼接
            try (java.io.OutputStream os = Files.newOutputStream(file,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                os.write("== fork stdout ==\n".getBytes(StandardCharsets.UTF_8));
                if (stdoutFile != null && Files.isRegularFile(stdoutFile))
                    Files.copy(stdoutFile, os);
                os.write(("\n== fork stderr ==\n" + (stderr == null ? "" : stderr)
                        + (resultDoc == null || resultDoc.isBlank() ? ""
                        : "\n== result document ==\n" + resultDoc))
                        .getBytes(StandardCharsets.UTF_8));
            }
            summary.put("forkLog", file.toAbsolutePath().toString());
            warnings.add("fork log: " + file.toAbsolutePath());
        } catch (IOException e) {
            warnings.add("fork log write failed (" + file.toAbsolutePath() + "): " + e);
        }
    }

    /** pkg.Cls$nested → Cls (fork-log file name component). */
    static String simpleClassName(String cls) {
        String name = cls.substring(cls.lastIndexOf('.') + 1);
        int dollar = name.indexOf('$');
        return dollar >= 0 ? name.substring(0, dollar) : name;
    }

    /**
     * surefire <environmentVariables> parity (defect 31, jsr352/JBeret
     * observation): surefire injects these into the forked test JVM — jberet-se
     * reads DB_PASS from the env to resolve jberet.properties placeholders; a
     * fork without them died 34/34 with ServiceConfigurationError while the
     * `--runner maven` fallback (real surefire) matched the baseline exactly.
     */
    static void applySurefireEnvironment(ProcessBuilder pb, IbModule module) {
        module.getSurefireEnvironmentVariables()
                .forEach((k, v) -> pb.environment().put(k, v));
    }

    /** junit-platform-commons-<version>.jar on the materialized classpath → version. */
    static String detectPlatformVersion(List<String> entries) {
        return detectArtifactVersion(entries, "junit-platform-commons-");
    }

    /** first artifact with the given filename prefix on the classpath → its version.
     *  The artifact id itself may extend the prefix (junit-jupiter-API-6.1.0.jar):
     *  the version is the trailing token starting at the first digit. */
    static String detectArtifactVersion(List<String> entries, String prefix) {
        for (String entry : entries) {
            int sep = Math.max(entry.lastIndexOf('/'), entry.lastIndexOf('\\'));
            String name = sep >= 0 ? entry.substring(sep + 1) : entry;
            if (name.startsWith(prefix) && name.endsWith(".jar")) {
                String rest = name.substring(prefix.length(), name.length() - ".jar".length());
                int firstDigit = -1;
                for (int i = 0; i < rest.length(); i++) {
                    if (Character.isDigit(rest.charAt(i))) {
                        firstDigit = i;
                        break;
                    }
                }
                return firstDigit >= 0 ? rest.substring(firstDigit) : rest;
            }
        }
        return null;
    }

    /** common repo first (read-only), then the worktree repo fallback. */
    Path locateArtifactJar(String group, String artifact, String version, String classifier) {
        return locateArtifactJar(group, artifact, version, classifier, null);
    }

    Path locateArtifactJar(String group, String artifact, String version, String classifier,
                           List<String> entries) {
        if (entries != null) {
            String jarName = artifact + "-" + version
                    + (classifier != null && !classifier.isEmpty() ? "-" + classifier : "") + ".jar";
            for (String entry : entries) {
                if (entry.endsWith("/" + jarName) || entry.endsWith("\\" + jarName) || entry.equals(jarName))
                    return Path.of(entry);
            }
        }
        String rel = relativeRepoPath(group, artifact, version, classifier);
        String common = commonRepo();
        Path jar = Path.of(common, rel);
        if (Files.isRegularFile(jar))
            return jar;
        jar = Path.of(model.getLocalRepo(), rel);
        return Files.isRegularFile(jar) ? jar : null;
    }

    private String commonRepo() {
        String env = System.getenv("NOP_IB_COMMON_REPO");
        if (env != null && !env.isBlank())
            return env;
        return Path.of(System.getProperty("user.home"), ".m2", "repository").toString();
    }

    private String relativeRepoPath(String group, String artifact, String version, String classifier) {
        StringBuilder name = new StringBuilder(artifact).append('-').append(version);
        if (classifier != null && !classifier.isEmpty())
            name.append('-').append(classifier);
        name.append(".jar");
        return Path.of(group.replace('.', '/'), artifact, version, name.toString()).toString();
    }

    Path locateLauncherJar(String version) {
        return locateArtifactJar("org.junit.platform", "junit-platform-launcher", version, null);
    }

    /** the runner must live on the fork classpath; nop-ib's own classes dir is it. */
    private Path locateRunnerClasses() {
        // IbJUnitRunner.class protection domain = nop-tools/nop-ib/target/classes
        // (dev CLI) or the shaded nop-ib.jar (wave 11 packaged CLI) — both work:
        // the fork cp gets the directory or the jar as-is
        var pd = IbJUnitRunner.class.getProtectionDomain();
        if (pd.getCodeSource() != null && pd.getCodeSource().getLocation() != null) {
            Path p;
            try {
                p = Path.of(pd.getCodeSource().getLocation().toURI());
            } catch (Exception ignored) {
                p = Path.of(pd.getCodeSource().getLocation().getPath());
            }
            if (Files.isDirectory(p) || Files.isRegularFile(p))
                return p;
        }
        return null;
    }

    private static String javaHomeBin(String tool) {
        String javaHome = System.getProperty("java.home");
        return javaHome != null ? Path.of(javaHome, "bin", tool).toString() : tool;
    }
    /**
     * Resolve Maven ${groupId:artifactId:type} placeholders inside an argLine
     * token against the module classpath (e.g. surefire's
     * -javaagent:"${org.mockito:mockito-core:jar}" — the mockito inline agent
     * Activiti conformance tests require). Returns the token with placeholders
     * substituted, or null when any placeholder is unresolvable (caller drops
     * it with a warning, previous behavior).
     */
/**
     * audit m4 (plan 2602): quote-aware argLine tokenization — a plain
     * whitespace split fragmented {@code -javaagent:"/a b/agent.jar"} into two
     * tokens and the agent never loaded.
     */
    static java.util.List<String> tokenizeArgLine(String argLine) {
        java.util.List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < argLine.length(); i++) {
            char c = argLine.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
                cur.append(c);
            } else if (Character.isWhitespace(c) && !inQuotes) {
                if (cur.length() > 0) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0)
            tokens.add(cur.toString());
        return tokens;
    }

        static String resolveArgLineToken(String token, List<String> cpEntries) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\$\\{([^}]+)\\}").matcher(token);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            String spec = m.group(1);
            String jar = findClasspathJar(spec, cpEntries);
            if (jar == null)
                return null;
            out.append(token, last, m.start()).append(jar);
            last = m.end();
        }
        out.append(token.substring(last));
        // audit m4 (plan 2602): strip ONLY a wrapping quote pair — the old global
        // strip destroyed embedded quotes, so a jar path with spaces inside
        // -javaagent:"-Xmx... -javaagent:/a b/agent.jar" fragmented the fork
        // command line and the agent silently never loaded
        String resolved = out.toString();
        if (resolved.length() >= 2 && resolved.startsWith("\"") && resolved.endsWith("\""))
            resolved = resolved.substring(1, resolved.length() - 1);
        return resolved.isBlank() ? null : resolved;
    }

    /** classpath entry ending with /artifact-<version>.jar for ${g:a:type}. */
    private static String findClasspathJar(String spec, List<String> cpEntries) {
        String[] parts = spec.split(":");
        if (parts.length < 2)
            return null;
        String artifact = parts[1];
        String suffix = "/" + artifact + "-";
        String best = null;
        for (String entry : cpEntries) {
            String norm = entry.replace('\\', '/');
            int idx = norm.lastIndexOf(suffix);
            if (idx >= 0 && norm.endsWith(".jar")) {
                if (best == null || entry.length() > best.length())
                    best = entry;
            }
        }
        return best;
    }

}
