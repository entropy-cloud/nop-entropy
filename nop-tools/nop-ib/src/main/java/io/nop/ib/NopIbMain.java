package io.nop.ib;

import io.nop.ib.cli.BenchCommand;
import io.nop.ib.cli.CleanCommand;
import io.nop.ib.cli.CompileCommand;
import io.nop.ib.cli.Commands;
import io.nop.ib.cli.MvnCommand;
import io.nop.ib.cli.ClasspathCommand;
import io.nop.ib.cli.ServeCommand;
import io.nop.ib.cli.TestCommand;
import io.nop.ib.engine.IbEngine;

import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * CLI entry point for the nop-ib incremental build engine.
 *
 * <p>Wave 1 wires the read-only surface (model/status/plan/explain/cache).
 * compile/test/check/serve/bench land with Waves 2-4 and still fail loudly here.
 * Exit codes: 0 ok; 1 compile/test failure; 2 fallback rejected; 3 usage error;
 * 6 partial; 75 lock timeout (design 05 §九).
 */
public class NopIbMain {
    public static final String VERSION = io.nop.ib.runtime.IbRuntimeConstants.VERSION;

    public static final String[] COMMANDS = {
            "status", "plan", "compile", "test", "check",
            "explain", "model", "serve", "cache", "bench", "clean", "mvn", "classpath"
    };

    private static final List<String> IMPLEMENTED =
            List.of("status", "plan", "explain", "model", "cache", "compile", "test", "check",
                    "serve", "bench", "clean", "classpath");

    public static void main(String[] args) {
        int code = run(args, System.out, System.err);
        if (code != 0)
            System.exit(code);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        // CLI entry: repo root discovered from the process cwd (unchanged behavior)
        return run(args, Paths.get("").toAbsolutePath(), out, err);
    }

    /**
     * Wave 10 root-aware entry (design 07 B1): the service layer calls this with
     * the requested projectDir's repo root — the service process cwd is NOT the
     * target project. Identical semantics otherwise; the CLI overload delegates
     * here with the cwd so one code path serves both.
     */
    public static int run(String[] args, java.nio.file.Path repoRoot, PrintStream out, PrintStream err) {
        return run(args, null, repoRoot, out, err);
    }

    /**
     * Engine-injecting entry (wave 10 IB-S6): the service layer passes a cached
     * IbEngine per repo root; the CLI overloads pass null and the engine is
     * constructed here, preserving per-invocation discovery semantics.
     */
    public static int run(String[] args, IbEngine injectedEngine, java.nio.file.Path repoRoot,
                          PrintStream out, PrintStream err) {
        return run(args, injectedEngine, repoRoot, out, err, 0);
    }

    /**
     * plan 2583: service entry carrying the per-job test worker budget override
     * as an explicit parameter (design 07 §2.3). The old static
     * {@code setWorkerBudgetOverride} was overwritten by concurrent service
     * jobs; the value now travels with the invocation. CLI callers pass 0.
     */
    public static int run(String[] args, IbEngine injectedEngine, java.nio.file.Path repoRoot,
                          PrintStream out, PrintStream err, int testWorkerBudgetOverride) {
        if (args.length == 0) {
            usage(err);
            return 3;
        }
        String cmd = args[0];
        if ("--version".equals(cmd) || "-v".equals(cmd)) {
            out.println("nop-ib " + VERSION);
            return 0;
        }
        if ("--help".equals(cmd) || "-h".equals(cmd)) {
            usage(out);
            return 0;
        }
        if ("mvn".equals(cmd)) {
            // wave 11 item 2: whitelisted real-Maven passthrough. Dispatched
            // BEFORE the common flag parser — mvn owns its own flag syntax
            // (`mvn -pl :mod install` would otherwise be eaten by the ib parser).
            List<String> mvnArgs = new ArrayList<>();
            boolean json = false;
            for (int i = 1; i < args.length; i++) {
                if ("--json".equals(args[i]))
                    json = true;
                else
                    mvnArgs.add(args[i]);
            }
            return MvnCommand.mvn(repoRoot, mvnArgs, json, out, err);
        }
        if (!List.of(COMMANDS).contains(cmd)) {
            err.println("usage error: unknown command '" + cmd + "'");
            return 3;
        }
        if (!IMPLEMENTED.contains(cmd)) {
            err.println("not yet implemented: command '" + cmd
                    + "' lands in a later wave (see ai-dev/backlog/nop-ib-roadmap.md)");
            return 3;
        }

        // parse common flags
        boolean json = false;
        boolean allowPartial = false;
        String onFallback = "maven";
        String plModules = null;
        boolean rerunFailed = false;
        String runner = "junit";
        // 2026-11-20 owner adjudication: green-result cache is ON by default —
        // unchanged inputs + last green run skip re-execution ("cached": true is
        // always disclosed in output). --no-cache restores run-always; --force
        // bypasses a hit for a single invocation.
        boolean useCache = true;
        boolean forceRun = false;
        boolean failFast = false;
        // wave 11: test defaults to a pre-compile (same channel as check);
        // --no-compile restores the v1 dispatch-without-compile behavior
        boolean noCompile = false;
        String cpModule = null;
        String cpScope = "main";
        String cpFormat = "raw";
        Path cpArgFile = null;
        List<String> explicitClasses = new ArrayList<>();
        List<String> positional = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            if ("--json".equals(arg)) {
                json = true;
            } else if ("--allow-partial".equals(arg)) {
                allowPartial = true;
            } else if ("--on-fallback".equals(arg) && i + 1 < args.length) {
                onFallback = args[++i];
            } else if (arg.startsWith("--on-fallback=")) {
                onFallback = arg.substring("--on-fallback=".length());
            } else if ("-pl".equals(arg) && i + 1 < args.length) {
                // repeated -pl flags accumulate (wave6 6C-4): `test -pl a -pl b`
                // now equals `-pl a,b` — matching mvn's multi-flag semantics
                plModules = plModules == null ? args[++i] : plModules + "," + args[++i];
            } else if ("--class".equals(arg) && i + 1 < args.length) {
                // IB-FIX-9 (2026-12-06): `--class A,B,C` used to be treated as ONE
                // class simple-name and failed with "cannot resolve module for test
                // class: A,B,C". Split on commas (parity with --paths below); a
                // whitespace form `--class A B` stays unsupported because the value
                // is a single argv token by contract — repeated --class flags also
                // accumulate (same semantics as repeated -pl).
                for (String c : args[++i].split(","))
                    if (!c.isBlank())
                        explicitClasses.add(c.trim());
            } else if ("--affected".equals(arg)) {
                // default selection mode; explicit for readability
            } else if ("--rerun-failed".equals(arg)) {
                rerunFailed = true;
            } else if ("--runner".equals(arg) && i + 1 < args.length) {
                runner = args[++i];
            } else if ("--cache".equals(arg)) {
                // accepted for backward compatibility (cache is the default now)
            } else if ("--no-cache".equals(arg)) {
                // run-always: skip the green-result cache entirely (see TestCacheStore)
                useCache = false;
            } else if ("--force".equals(arg)) {
                forceRun = true;
            } else if ("--fail-fast".equals(arg)) {
                failFast = true;
            } else if ("--no-compile".equals(arg)) {
                noCompile = true;
            } else if ("--module".equals(arg) && i + 1 < args.length) {
                cpModule = args[++i];
            } else if ("--scope".equals(arg) && i + 1 < args.length) {
                cpScope = args[++i];
            } else if ("--format".equals(arg) && i + 1 < args.length) {
                cpFormat = args[++i];
            } else if ("--out".equals(arg) && i + 1 < args.length) {
                cpArgFile = Paths.get(args[++i]);
            } else if ("--fork-parallelism".equals(arg)) {
                // legacy flag: one-fork-per-class execution was replaced by the
                // persistent worker pool (design 06) — reject loudly instead of
                // silently ignoring
                err.println("usage error: --fork-parallelism removed (worker pool replaced per-class forks; use nop.ib.workerBudget)");
                return 3;
            } else if ("--paths".equals(arg)) {
                // --paths <comma-separated> or remaining positional args
                if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    for (String p : args[++i].split(","))
                        if (!p.isBlank())
                            positional.add(p.trim());
                }
            } else if (arg.startsWith("--")) {
                // audit m6 (plan 2602): unknown flags must not masquerade as source
                // paths — a typo like --jsno silently compiled a wrong scope. serve
                // pass-through options (--http/--port) stay positional by contract.
                boolean servePassThrough = "serve".equals(cmd)
                        && (arg.equals("--http") || arg.equals("--port")
                            || (arg.startsWith("--port=") && arg.length() > "--port=".length()));
                if (!servePassThrough) {
                    err.println("usage error: unknown flag '" + arg + "' for command '" + cmd + "'");
                    return 3;
                }
                positional.add(arg);
            } else if (arg.startsWith("-") && arg.length() > 1) {
                // IB-FIX-4 (2026-12-06): single-dash flags must not become source paths.
                // `-Dtest=A,B` used to fall through to positional.add(arg), which made `paths`
                // non-empty, which skipped TestCommand's -pl full-suite branch
                // (TestCommand.java:356 requires empty paths) — the run then selected zero
                // tests and still exited 0 (`{"ok":true,"tests":{...,"run":0,"selected":0}}`).
                // Reject with a hint instead of silently building the wrong scope.
                err.println("usage error: unsupported JVM-style flag '" + arg + "' for command '"
                        + cmd + "'");
                err.println("hint: select test classes with --class <SimpleName,...>;");
                err.println("      to pass raw Maven flags use: ib mvn -pl :<module>"
                        + " surefire:test -Dtest='A,B' -DjacocoArgLine=");
                return 3;
            } else {
                positional.add(arg);
            }
        }

        // review F-nop-ib-part1-12: classpath-only flags must fail loudly on
        // other commands instead of being silently ignored (same discipline as
        // the unknown-flag audit-m6 gate above)
        if (!"classpath".equals(cmd) && (cpModule != null || cpArgFile != null
                || !"main".equals(cpScope) || !"raw".equals(cpFormat))) {
            err.println("usage error: --module/--scope/--format/--out are only valid for the classpath command");
            return 3;
        }

        try {
            // 2026-12-04: --http serve is multi-project by design — per-request
            // projectDirs construct their own engines, so the eager cwd-based
            // engine here only served to fail startup from a non-Maven cwd.
            // Defer it: the bare (stdio JSONL) serve keeps engine semantics.
            boolean httpServe = "serve".equals(cmd) && positional.contains("--http");
            IbEngine engine = injectedEngine != null ? injectedEngine
                    : (httpServe ? null : new IbEngine(repoRoot));
            switch (cmd) {
                case "model":
                    return Commands.model(engine, positional, out, err, json);
                case "status":
                    return Commands.status(engine, out, json);
                case "plan":
                    return Commands.plan(engine, positional, allowPartial, out, json);
                case "compile":
                    return CompileCommand.compile(engine, positional, plModules, onFallback,
                            allowPartial, json,
                            new java.io.PrintWriter(out, true), new java.io.PrintWriter(err, true),
                            java.util.Arrays.asList(args));
                case "test":
                case "check":
                    return TestCommand.test(engine, positional, plModules, explicitClasses,
                            allowPartial, json, "check".equals(cmd), onFallback, rerunFailed, runner,
                            useCache, forceRun, noCompile, failFast, testWorkerBudgetOverride,
                            new java.io.PrintWriter(out, true), new java.io.PrintWriter(err, true),
                            java.util.Arrays.asList(args));
                case "serve":
                    return ServeCommand.serve(engine, positional, out, err);
                case "bench":
                    return BenchCommand.bench(engine, positional, json, out, err);
                case "explain":
                    if (positional.isEmpty()) {
                        err.println("usage error: explain <file|module>");
                        return 3;
                    }
                    return Commands.explain(engine, positional.get(0), out, json);
                case "cache":
                    return Commands.cache(engine, positional, out, json);
                case "clean":
                    return CleanCommand.clean(engine, plModules, positional, json, out, err);
                case "classpath":
                    return ClasspathCommand.classpath(engine, cpModule, cpScope, cpFormat,
                            cpArgFile, json, out, err);
                default:
                    err.println("not yet implemented: command '" + cmd + "'");
                    return 3;
            }
        } catch (NopIbUsageException e) {
            err.println("usage/config error: " + String.valueOf(e));
            return 3;
        } catch (IllegalArgumentException e) {
            err.println("usage/config error: " + String.valueOf(e));
            return 3;
        } catch (NopIbException e) {
            // wave 12: task-config and other fail-loud internals map to explicit
            // usage/config error, never an uncaught stack (design 08 §二)
            err.println("usage/config error: " + String.valueOf(e));
            return 3;
        }
    }

    private static void usage(PrintStream out) {
        out.println("usage: nop-ib <command> [options]");
        out.println("commands: " + String.join(" | ", COMMANDS));
        out.println("common options: --json, --allow-partial, --paths <paths> (comma-separated; paths containing commas are not supported), --no-compile (test only)");
        out.println("classpath: --module <artifactId|basedir> [--scope main|test|runtime] [--format raw|argfile] [--out <path>]");
        out.println("test/check: green-result cache ON by default (cached runs disclose cached:true); --no-cache run-always, --force bypass a hit, --fail-fast stop after first failure");
        out.println("implemented (wave 1): status plan explain model cache");
        out.println("try 'nop-ib --version'");
    }
}
