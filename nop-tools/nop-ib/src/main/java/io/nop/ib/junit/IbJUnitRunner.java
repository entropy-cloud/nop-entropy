package io.nop.ib.junit;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.TagFilter;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Fork-side JUnit Platform runner for nop-ib (design 02-test-execution: per-module
 * forked JVM, cwd = module basedir, snapshot recording explicitly off).
 *
 * <p>Runs ONLY on the module's own JUnit artifacts plus the matching
 * junit-platform-launcher jar chosen by the parent — this class has zero
 * dependencies on nop-ib internals so the fork classpath stays clean.
 *
 * <p>Usage: java IbJUnitRunner &lt;resultJsonPath&gt; &lt;testClassName...&gt;
 * Writes a JSON result document and exits 0 (green) / 1 (failures) / 2 (a
 * requested class could not be discovered).
 */
public class IbJUnitRunner {

    /** worker protocol lines are prefixed to survive test-code stdout logging */
    public static final String PROTOCOL_PREFIX = "@@NOP-IB@@";

    /** service-level --force-save switch; per-class reset restores this baseline. */
    static final String INITIAL_FORCE_SAVE =
            System.getProperty("nop.autotest.force-save-output", "false");

    /**
     * JUnit tags excluded at discovery (defect 27): mirrors surefire's
     * &lt;excludedGroups&gt; (zeebe excludes performance/randomized/slow/... via
     * tag groups; without this filter ib over-dispatched those tests — 526 vs
     * mvn's 462 on zeebe-gateway-grpc). Populated by the parent through the
     * {@code nop.ib.excludeTags} system property (comma-separated), which the
     * fork command forwards like the other surefire system properties.
     */
    static final Set<String> EXCLUDED_TAGS = Stream.of(
            System.getProperty("nop.ib.excludeTags", "").split("[,\\s]+"))
            .filter(s -> !s.isBlank())
            .collect(Collectors.toUnmodifiableSet());

    /**
     * JUnit tags INCLUDED at discovery (wave6 6A-2): mirrors surefire's
     * &lt;groups&gt; — surefire runs only the tag-matched subset, so an unparsed
     * {@code groups} would dispatch the full set (deterministic over-dispatch).
     * Populated through {@code nop.ib.includeTags} (comma-separated), forwarded
     * by the fork command like the excluded counterpart.
     */
    static final Set<String> INCLUDED_TAGS = Stream.of(
            System.getProperty("nop.ib.includeTags", "").split("[,\\s]+"))
            .filter(s -> !s.isBlank())
            .collect(Collectors.toUnmodifiableSet());

    /**
     * Worker-lifetime Launcher singleton: LauncherFactory.create() runs a full
     * classpath ServiceLoader engine scan; doing it per class turned every class
     * into a classpath-wide disk sweep across all workers (surefire creates one
     * Launcher per fork for the same reason).
     */
    private static volatile Launcher sharedLauncher;

    private static Launcher launcher() {
        Launcher l = sharedLauncher;
        if (l == null) {
            synchronized (IbJUnitRunner.class) {
                if (sharedLauncher == null)
                    sharedLauncher = LauncherFactory.create();
                l = sharedLauncher;
            }
        }
        return l;
    }

    public static void main(String[] args) throws Exception {
        // worker mode: --worker <resetterClassCsv> — stdin pull protocol (design 06 §二)
        if (args.length >= 1 && "--worker".equals(args[0])) {
            runWorker(args.length >= 2 ? args[1] : "");
            return;
        }
        if (args.length < 1) {
            System.err.println("usage: IbJUnitRunner <resultJsonPath> <testClass...>");
            System.exit(3);
        }
        // the fork's stdin is the surefire-style control channel owned by the
        // parent: test code must see EOF, never the channel (a test blocked in
        // System.in.read used to hang the whole fork until the batch watchdog)
        System.setIn(java.io.InputStream.nullInputStream());
        Path resultFile = Path.of(args[0]);
        List<String> classes = new ArrayList<>();
        for (int i = 1; i < args.length; i++)
            classes.add(args[i]);

        LauncherDiscoveryRequestBuilder builder = LauncherDiscoveryRequestBuilder.request();
        for (String cls : classes)
            builder.selectors(DiscoverySelectors.selectClass(cls));
        applyExcludedTagFilter(builder);

        // containment mirrors the worker loop: a discovery/execution error must
        // surface as this class's failure in the result document, not as a fork
        // crash without a document
        java.io.PrintStream protocolOut = System.out;
        try {
            Launcher launcher = LauncherFactory.create();
            TestPlan plan = launcher.discover(builder.build());

            List<String> discovered = new ArrayList<>();
            plan.getRoots().forEach(root -> collectClasses(plan, root, discovered));
            List<String> missing = new ArrayList<>();
            for (String cls : classes) {
                boolean found = discovered.stream()
                        .anyMatch(d -> d.equals(cls) || d.startsWith(cls + "$") || cls.startsWith(d + "$"));
                // surefire excludedGroups (e.g. @Tag("perf")) filter the class out
                // of the discovery plan entirely; such a class is not "missing" —
                // it is intentionally not executed. Verify the class is on the
                // test classpath instead of reporting a phantom missing class.
                if (!found) {
                    try {
                        Class.forName(cls, false, IbJUnitRunner.class.getClassLoader());
                        found = true;
                    } catch (Throwable ignored) {
                        // genuinely absent from the classpath
                    }
                }
                if (!found)
                    missing.add(cls);
            }

            long[] counts = new long[3]; // tests, failures, skipped
            List<Map<String, String>> failures = new ArrayList<>();
            long start = System.currentTimeMillis();
            // Differential rerun executes all classes in one fresh JVM; without
            // per-class reset hooks, Nop's global config/VFS state leaks across
            // classes (e.g. @NopTestProperty delta layer never applied when the
            // platform is already initialized). Mirror the worker loop here.
            List<Class<?>> resetters = loadResetters(System.getProperty("nop.ib.resetters", ""));
            for (String cls : classes) {
                emitEvent(protocolOut, Map.of("event", "class-start", "class", cls));
                long classStart = System.currentTimeMillis();
                long testsBefore = counts[0], failuresBefore = counts[1], skippedBefore = counts[2];
                for (Class<?> r : resetters)
                    invokeReset(r, "resetBefore", cls);
                LauncherDiscoveryRequestBuilder one = LauncherDiscoveryRequestBuilder.request()
                        .selectors(DiscoverySelectors.selectClass(cls));
                applyExcludedTagFilter(one);
                launcher.execute(one.build(), new TestExecutionListener() {
                    @Override
                    public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                        // audit IB-A-001: a FAILED container (@BeforeAll / extension /
                        // @Nested init) used to be dropped here, leaving the class with
                        // tests=0/failures=0 and fork exit 0 — a fake green. Surefire
                        // reports such a container failure as an Error, so we count it
                        // as a failure of the owning class (leaf count unchanged: the
                        // leaves were skipped, never executed).
                        if (!id.isTest()) {
                            if (r.getStatus() == TestExecutionResult.Status.FAILED) {
                                synchronized (counts) {
                                    counts[1]++;
                                    Throwable t = r.getThrowable().orElse(null);
                                    Map<String, String> f = new LinkedHashMap<>();
                                    f.put("class", parentClassOf(id));
                                    f.put("method", id.getDisplayName());
                                    f.put("type", t == null ? "java.lang.AssertionError" : t.getClass().getName());
                                    f.put("message", t == null ? "" : String.valueOf(t.getMessage()));
                                    f.put("stackTrace", stackTraceOf(t));
                                    failures.add(f);
                                    emitFailure(protocolOut, f);
                                }
                            }
                            return;
                        }
                        synchronized (counts) {
                            counts[0]++;
                            if (r.getStatus() == TestExecutionResult.Status.FAILED) {
                                counts[1]++;
                                Throwable t = r.getThrowable().orElse(null);
                                Map<String, String> f = new LinkedHashMap<>();
                                f.put("class", parentClassOf(id));
                                f.put("method", id.getDisplayName());
                                f.put("type", t == null ? "java.lang.AssertionError" : t.getClass().getName());
                                f.put("message", t == null ? "" : String.valueOf(t.getMessage()));
                                f.put("stackTrace", stackTraceOf(t));
                                failures.add(f);
                                emitFailure(protocolOut, f);
                            } else if (r.getStatus() == TestExecutionResult.Status.ABORTED) {
                                counts[2]++;
                            }
                        }
                    }

                    @Override
                    public void executionSkipped(TestIdentifier id, String reason) {
                        // only leaf skips are counted; a skipped container is
                        // represented by its skipped children
                        if (id.isTest()) {
                            synchronized (counts) {
                                counts[2]++;
                            }
                        }
                    }
                });
                for (Class<?> r : resetters)
                    invokeReset(r, "resetAfter", cls);
                Map<String, Object> end = new LinkedHashMap<>();
                end.put("event", "class-end");
                end.put("class", cls);
                end.put("tests", counts[0] - testsBefore);
                end.put("failures", counts[1] - failuresBefore);
                end.put("skipped", counts[2] - skippedBefore);
                end.put("timeMs", System.currentTimeMillis() - classStart);
                emitEvent(protocolOut, end);
            }
            long elapsed = System.currentTimeMillis() - start;

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("tests", counts[0]);
            result.put("failures", counts[1]);
            result.put("skipped", counts[2]);
            result.put("timeMs", elapsed);
            result.put("failed", failures);
            result.put("missingClasses", missing);

            Files.writeString(resultFile, toJson(result), StandardCharsets.UTF_8);
            System.exit(!missing.isEmpty() ? 2 : (counts[1] > 0 ? 1 : 0));
        } catch (Throwable t) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("tests", 0);
            result.put("failures", 1);
            result.put("skipped", 0);
            result.put("timeMs", 0);
            List<Map<String, String>> failures = new ArrayList<>();
            Map<String, String> f = new LinkedHashMap<>();
            f.put("class", classes.isEmpty() ? "" : classes.get(0));
            f.put("method", "");
            f.put("type", t.getClass().getName());
            String msg = String.valueOf(t);
            Throwable cause = t.getCause();
            if (cause != null)
                msg = msg + " / caused by " + cause;
            f.put("message", msg.length() > 2000 ? msg.substring(0, 2000) : msg);
            f.put("stackTrace", stackTraceOf(t));
            failures.add(f);
            result.put("failed", failures);
            Files.writeString(resultFile, toJson(result), StandardCharsets.UTF_8);
            System.exit(1);
        }
    }

    /**
     * Worker loop (design 06 WR-D1): reads {"cmd":"run","class":"..."} lines from
     * stdin, one result JSON line per run on stdout, {"cmd":"shutdown"} exits.
     * Between classes: generic reset layer (System.properties snapshot restore +
     * snapshot switches forced off) then the configured resetters via reflection
     * (contract: optional static resetBefore/resetAfter(String testClass)).
     */
    /**
     * Worker-side deadlock self-check (2026-12-21): JMX findDeadlockedThreads
     * names a real lock cycle EARLY — long before the parent watchdog kills the
     * fork at forkTimeout, and with the guilty frames attached. Reported once
     * per deadlock signature to the real stderr (the parent's err tee), never
     * to test-swapped streams.
     */
    private static void startDeadlockWatchdog(java.io.PrintStream realErr) {
        Thread t = new Thread(() -> {
            java.lang.management.ThreadMXBean mx =
                    java.lang.management.ManagementFactory.getThreadMXBean();
            long lastSignature = 0L;
            while (true) {
                try {
                    long[] ids = mx.findDeadlockedThreads();
                    if (ids != null && ids.length > 0) {
                        long signature = 0L;
                        for (long id : ids)
                            signature = signature * 31L + id;
                        if (signature != lastSignature) {
                            lastSignature = signature;
                            java.lang.management.ThreadInfo[] infos =
                                    mx.getThreadInfo(ids, true, true);
                            StringBuilder sb = new StringBuilder(
                                    "[nop-ib] DEADLOCK detected in test worker ("
                                            + ids.length + " threads):\n");
                            for (java.lang.management.ThreadInfo info : infos) {
                                sb.append(info.toString()).append('\n');
                            }
                            realErr.println(sb);
                            realErr.flush();
                        }
                    } else {
                        lastSignature = 0L;
                    }
                } catch (Throwable ignored) {
                    // diagnostics must never kill the worker
                }
                try {
                    Thread.sleep(20_000L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "nop-ib-deadlock-watch");
        t.setDaemon(true);
        t.start();
    }

    static void runWorker(String resetterCsv) throws Exception {
        List<Class<?>> resetters = loadResetters(resetterCsv);
        java.io.BufferedReader in = new java.io.BufferedReader(
                new java.io.InputStreamReader(System.in, StandardCharsets.UTF_8));
        io.nop.ib.util.BoundedLines lines =
                io.nop.ib.util.BoundedLines.strict(in, 1024 * 1024);
        // The protocol channel must never be the test-visible System.out: CLI
        // tests routinely re-point System.out (and a lost protocol line hangs
        // the parent until its watchdog). Keep the real stream, restore the
        // standard streams per class, and always frame with a leading newline
        // in case test output ended without one.
        java.io.PrintStream protocolOut = System.out;
        startDeadlockWatchdog(System.err);
        // startup handshake: the parent only enqueues a worker after hello, so a
        // boot-time crash (classpath breakage, static-init failure) is attributed
        // to spawn — never mistaken for a hung class
        emit(protocolOut, toJson(Map.of("cmd", "hello")));
        String line;
        while ((line = lines.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty())
                continue;
            Map<String, String> req = parseWorkerRequest(line);
            if (req == null) {
                emit(protocolOut, toJson(Map.of("error", "unparseable request")));
                continue;
            }
            if (!"run".equals(req.get("cmd"))) {
                if ("shutdown".equals(req.get("cmd")))
                    break;
                emit(protocolOut, toJson(Map.of("error", "unknown cmd")));
                continue;
            }
            String cls = req.get("class");
            Map<String, Object> out;
            java.io.InputStream savedIn = System.in;
            java.io.PrintStream savedOut = System.out;
            java.io.PrintStream savedErr = System.err;
            try {
                // tests never own the protocol pipe: EOF stdin, and any stream
                // replacement they leave behind is undone before the next frame
                System.setIn(java.io.InputStream.nullInputStream());
                out = runOne(cls, resetters);
            } catch (Throwable t) {
                // per-class containment: a discovery/execution error (e.g.
                // NoClassDefFoundError for an optional driver touched by a nested
                // helper's type signatures) must fail THIS class, not kill the
                // worker — a dead worker used to stall the parent for a full
                // watchdog period
                out = new LinkedHashMap<>();
                out.put("class", cls);
                out.put("tests", 0);
                out.put("failures", 1);
                out.put("skipped", 0);
                out.put("timeMs", 0);
                java.util.List<Map<String, String>> fl = new ArrayList<>();
                Map<String, String> f = new LinkedHashMap<>();
                f.put("class", cls);
                f.put("method", "");
                f.put("type", t.getClass().getName());
                String msg = String.valueOf(t);
                Throwable cause = t.getCause();
                if (cause != null)
                    msg = msg + " / caused by " + cause;
                f.put("message", msg.length() > 2000 ? msg.substring(0, 2000) : msg);
                f.put("stackTrace", stackTraceOf(t));
                fl.add(f);
                out.put("failed", fl);
            } finally {
                System.setIn(savedIn);
                System.setOut(savedOut);
                System.setErr(savedErr);
            }
            String nonce = req.get("nonce");
            if (nonce != null)
                out.put("nonce", nonce);
            emit(protocolOut, toJson(out));
        }
    }

    private static void emitEvent(java.io.PrintStream out, Map<String, Object> event) {
        out.println();
        out.println(PROTOCOL_PREFIX + toJson(event));
        out.flush();
    }

    private static void emitFailure(java.io.PrintStream out, Map<String, String> failure) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("event", "failure");
        ev.put("class", failure.getOrDefault("class", ""));
        ev.put("method", failure.getOrDefault("method", ""));
        ev.put("type", failure.getOrDefault("type", ""));
        ev.put("message", failure.getOrDefault("message", ""));
        if (failure.get("stackTrace") != null)
            ev.put("stackTrace", failure.get("stackTrace"));
        emitEvent(out, ev);
    }

    /** One protocol frame on the saved real stdout, newline-terminated first. */
    private static void emit(java.io.PrintStream out, String payload) {
        out.println();
        out.println(PROTOCOL_PREFIX + payload);
        out.flush();
    }

    /**
     * Zero-dependency parser for the worker stdin command line
     * ({@code {"cmd":"run","class":"..."}} / {@code {"cmd":"shutdown"}}) so the
     * forked runner never needs {@code nop-core} on its classpath even in
     * unpackaged dev/test runs.
     */
    private static Map<String, String> parseWorkerRequest(String line) {
        if (line == null || !line.startsWith("{") || !line.endsWith("}"))
            return null;
        Map<String, String> out = new LinkedHashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(line);
        while (m.find()) {
            out.put(m.group(1), m.group(2).replace("\\\"", "\"").replace("\\\\", "\\"));
        }
        return out.isEmpty() ? null : out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> runOne(String cls, List<Class<?>> resetters) throws Exception {
        Map<String, Object> propsSnapshot = new LinkedHashMap<>((Map<String, Object>) (Map<?, ?>) System.getProperties());
        List<String> resetWarnings = new ArrayList<>();
        long resetMs = 0;
        boolean resetFailed = false;
        long t0 = System.currentTimeMillis();
        for (Class<?> r : resetters) {
            try {
                invokeReset(r, "resetBefore", cls);
            } catch (Throwable t) {
                resetFailed = true;
                resetWarnings.add("resetBefore failed on " + r.getName() + ": " + t);
            }
        }
        resetMs += System.currentTimeMillis() - t0;
        // snapshot switches forced off AFTER resetters: the reset contract may set
        // them, the safety layer always wins
        System.setProperty("nop.autotest.force-save-output", INITIAL_FORCE_SAVE);
        System.setProperty("nop.autotest.disable-snapshot", "false");

        Map<String, Object> result = executeClass(cls);

        long t1 = System.currentTimeMillis();
        for (Class<?> r : resetters) {
            try {
                invokeReset(r, "resetAfter", cls);
            } catch (Throwable t) {
                resetFailed = true;
                resetWarnings.add("resetAfter failed on " + r.getName() + ": " + t);
            }
        }
        resetMs += System.currentTimeMillis() - t1;
        System.getProperties().clear();
        System.getProperties().putAll(propsSnapshot);
        System.setProperty("nop.autotest.force-save-output", INITIAL_FORCE_SAVE);
        System.setProperty("nop.autotest.disable-snapshot", "false");

        result.put("class", cls);
        result.put("resetMs", resetMs);
        result.put("resetFailed", resetFailed);
        if (!resetWarnings.isEmpty())
            result.put("resetWarnings", resetWarnings);
        return result;
    }

    private static void invokeReset(Class<?> r, String method, String testClass) throws Exception {
        try {
            var m = r.getMethod(method, String.class);
            m.setAccessible(true);
            m.invoke(null, testClass);
        } catch (NoSuchMethodException e) {
            // optional method — contract allows absence
        }
    }

    private static List<Class<?>> loadResetters(String csv) {
        List<Class<?>> out = new ArrayList<>();
        if (csv == null || csv.isBlank())
            return out;
        for (String name : csv.split(",")) {
            try {
                out.add(Class.forName(name.trim()));
            } catch (Throwable t) {
                System.err.println("nop-ib resetter not loadable: " + name + " (" + t + ")");
            }
        }
        return out;
    }

    /** mirrors surefire excludedGroups at the discovery level (defect 27) */
    private static void applyExcludedTagFilter(LauncherDiscoveryRequestBuilder builder) {
        if (!EXCLUDED_TAGS.isEmpty())
            builder.filters(TagFilter.excludeTags(List.copyOf(EXCLUDED_TAGS)));
        // mirrors surefire groups (wave6 6A-2): only tag-matched tests run
        if (!INCLUDED_TAGS.isEmpty())
            builder.filters(TagFilter.includeTags(List.copyOf(INCLUDED_TAGS)));
    }

    /** Single-class execution shared by single-run and worker modes. */
    private static Map<String, Object> executeClass(String cls) throws Exception {
        LauncherDiscoveryRequestBuilder builder = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClass(cls));
        applyExcludedTagFilter(builder);
        Launcher launcher = launcher();
        TestPlan plan;
        try {
            plan = launcher.discover(builder.build());
        } catch (Throwable discoveryFailure) {
            // jupiter surfaces an unloadable selected class as a critical
            // discovery issue — classify it via the classpath fact (missing →
            // exit-2 retry contract; present → genuine failure doc)
            try {
                Class.forName(cls, false, IbJUnitRunner.class.getClassLoader());
                throw discoveryFailure; // class exists: keep the failure loud
            } catch (ClassNotFoundException absent) {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("class", cls);
                result.put("missing", true);
                result.put("excluded", false);
                result.put("tests", 0);
                result.put("failures", 0);
                result.put("skipped", 0);
                result.put("timeMs", 0);
                result.put("failed", new ArrayList<Map<String, String>>());
                return result;
            }
        }
        List<String> discovered = new ArrayList<>();
        plan.getRoots().forEach(root -> collectClasses(plan, root, discovered));
        boolean found = discovered.stream()
                .anyMatch(d -> d.equals(cls) || d.startsWith(cls + "$") || cls.startsWith(d + "$"));
        // audit IB-A-003: mirror the single-fork main path (main() :128-137) —
        // a class filtered out by the tag filter is "excluded", not "missing";
        // only a class absent from the test classpath is genuinely missing.
        // The parent pool keys its retry gate on these facts instead of the
        // ambiguous tests==0 proxy.
        boolean missing = false;
        boolean excluded = false;
        if (!found) {
            try {
                Class.forName(cls, false, IbJUnitRunner.class.getClassLoader());
                excluded = true; // present on classpath, dropped by discovery filters
            } catch (Throwable ignored) {
                missing = true;  // genuinely absent from the classpath
            }
        } else {
            // plan 2602 Phase 1 refinement: jupiter turns a selected-but-unloadable
            // class into a container-level DiscoveryIssueException — that is the
            // exit-2 "missing" contract, not a test failure (the pre-2602 behavior
            // silently counted it as tests=0 green)
            try {
                Class.forName(cls, false, IbJUnitRunner.class.getClassLoader());
            } catch (Throwable t) {
                missing = true;
                excluded = false;
            }
        }
        long[] counts = new long[3]; // tests, failures, skipped
        List<Map<String, String>> failures = new ArrayList<>();
        long start = System.currentTimeMillis();
        final boolean missingFinal = missing;
        launcher.execute(builder.build(), new TestExecutionListener() {
            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                // audit IB-A-001: container FAILED must surface as the class's
                // failure (same rationale as the single-fork main listener)
                if (!id.isTest()) {
                    if (r.getStatus() == TestExecutionResult.Status.FAILED && !missingFinal) {
                        synchronized (counts) {
                            counts[1]++;
                            Throwable t = r.getThrowable().orElse(null);
                            Map<String, String> f = new LinkedHashMap<>();
                            f.put("class", classFromUniqueId(id.getUniqueId().toString()));
                            f.put("method", id.getDisplayName());
                            f.put("type", t == null ? "java.lang.AssertionError" : t.getClass().getName());
                            f.put("message", t == null ? "" : String.valueOf(t.getMessage()));
                            f.put("stackTrace", stackTraceOf(t));
                            failures.add(f);
                        }
                    }
                    return;
                }
                synchronized (counts) {
                    counts[0]++;
                    if (r.getStatus() == TestExecutionResult.Status.FAILED) {
                        counts[1]++;
                        Throwable t = r.getThrowable().orElse(null);
                        Map<String, String> f = new LinkedHashMap<>();
                        f.put("class", classFromUniqueId(id.getUniqueId().toString()));
                        f.put("method", id.getDisplayName());
                        f.put("type", t == null ? "java.lang.AssertionError" : t.getClass().getName());
                        f.put("message", t == null ? "" : String.valueOf(t.getMessage()));
                        f.put("stackTrace", stackTraceOf(t));
                        failures.add(f);
                    } else if (r.getStatus() == TestExecutionResult.Status.ABORTED) {
                        counts[2]++;
                    }
                }
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                // only leaf skips are counted; a skipped container is represented
                // by its skipped children
                if (id.isTest()) {
                    synchronized (counts) {
                        counts[2]++;
                    }
                }
            }
        });
        long elapsed = System.currentTimeMillis() - start;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("class", cls);
        result.put("missing", missing);
        result.put("excluded", excluded);
        result.put("tests", counts[0]);
        result.put("failures", counts[1]);
        result.put("skipped", counts[2]);
        result.put("timeMs", elapsed);
        result.put("failed", failures);
        return result;
    }

    /** full stack of the failure throwable ("" when the engine supplies none). */
    private static String stackTraceOf(Throwable t) {
        if (t == null)
            return "";
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        return sw.toString();
    }

    private static void collectClasses(TestPlan plan, TestIdentifier root, List<String> out) {
        String uniqueId = root.getUniqueId().toString();
        if (uniqueId.contains("[class:")) {
            String name = classFromUniqueId(uniqueId);
            if (!name.isBlank() && !out.contains(name))
                out.add(name);
        }
        for (TestIdentifier child : plan.getChildren(root))
            collectClasses(plan, child, out);
    }

    /** class name parsed from the test identifier's own unique id
     *  ([engine:junit-jupiter]/[class:pkg.Cls]/[method:...]) */
    private static String parentClassOf(TestIdentifier id) {
        return classFromUniqueId(id.getUniqueId().toString());
    }

    private static String classFromUniqueId(String uid) {
        int idx = uid.lastIndexOf("[class:");
        if (idx < 0)
            return "";
        String name = uid.substring(idx + 7);
        int close = name.indexOf(']');
        if (close >= 0)
            name = name.substring(0, close);
        // drop parameter/instantiation suffixes after a '/' separator
        int slash = name.indexOf('/');
        if (slash >= 0)
            name = name.substring(0, slash);
        return name;
    }

    static String toJson(Map<String, Object> m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!first)
                sb.append(',');
            first = false;
            esc(sb, e.getKey()).append(':');
            writeVal(sb, e.getValue());
        }
        return sb.append('}').toString();
    }

    private static void writeVal(StringBuilder sb, Object v) {
        if (v instanceof Number || v instanceof Boolean) {
            sb.append(v);
        } else if (v instanceof Map<?, ?> map) {
            sb.append('{');
            boolean f = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!f)
                    sb.append(',');
                f = false;
                esc(sb, String.valueOf(e.getKey())).append(':');
                writeVal(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof Iterable<?> iter) {
            sb.append('[');
            boolean f = true;
            for (Object o : iter) {
                if (!f)
                    sb.append(',');
                f = false;
                writeVal(sb, o);
            }
            sb.append(']');
        } else {
            esc(sb, String.valueOf(v));
        }
    }

    private static StringBuilder esc(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20)
                        sb.append(String.format("\\u%04x", (int) c));
                    else
                        sb.append(c);
                }
            }
        }
        return sb.append('"');
    }
}
