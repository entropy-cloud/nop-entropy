package io.nop.ib.ibrun;

import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * plan 2609 (V4/W4): Java replacement for the old bash+python3+curl ib-run
 * facade. One process does health pre-check, async submit, long-poll progress
 * and the terminal summary — no python3/curl dependency, no env/argv response
 * handoff (the E2BIG mitigations died with the shell pipeline), and UTF-8 is
 * explicit at the only decode point.
 *
 * <p>Behavior contract preserved from the shell client:
 * <ul>
 *   <li>{@code ib-run [--dir <projectDir>] [--quiet] <cmd> [args...]} —
 *       projectDir defaults to the enclosing git root</li>
 *   <li>{@code ib-run wait <jobId>} — IB-FIX-9 re-attach, no resubmit</li>
 *   <li>service unreachable → stderr hint + exit 75</li>
 *   <li>{@code --json} → stdout is the terminal job snapshot (nothing else);
 *       all progress/summary lines go to stderr</li>
 *   <li>build exit code propagates (0/1/2/3/6/75)</li>
 *   <li>HTTP 429 → queueDepth/queueLimit shown (plan 2609 W5) + backoff hint,
 *       exit 3</li>
 *   <li>client deadline: {@code IB_RUN_TIMEOUT} seconds overrides; default
 *       comes from {@code GET /v1/health} {@code timeouts.jobStallTimeoutMillis}
 *       (plan 2609 W2) with a built-in 30 min fallback for old services</li>
 *   <li>on client timeout the SERVER job keeps running — hint re-attach</li>
 * </ul>
 */
public final class Main {
    private static final int EXIT_OK = 0;
    private static final int EXIT_USAGE = 3;
    private static final int EXIT_TIMEOUT = 75;

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static boolean quiet;
    private static boolean wantJson;
    private static String base;

    /** The REAL stdout — library logging that captures System.out must not
     * pollute the {@code --json} stdout contract, so main() re-points
     * System.out at stderr immediately and only STDOUT writes the snapshot. */
    private static final java.io.PrintStream STDOUT = new java.io.PrintStream(
            new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
            StandardCharsets.UTF_8);

    public static void main(String[] argv) {
        System.setOut(System.err);
        int exit = run(argv);
        System.exit(exit);
    }

    static int run(String[] argv) {
        List<String> args = new ArrayList<>();
        String dirOverride = null;
        for (int i = 0; i < argv.length; i++) {
            String a = argv[i];
            if (a.equals("--dir")) {
                if (i + 1 >= argv.length) {
                    err("--dir requires a path");
                    return EXIT_USAGE;
                }
                dirOverride = argv[++i];
            } else if (a.equals("--quiet")) {
                quiet = true;
            } else {
                args.add(a);
            }
        }
        if (args.isEmpty()) {
            err("usage: ib-run [--dir <projectDir>] <cmd> [args...]");
            err("  cmd: status|plan|compile|test|check|model|clean|mvn|classpath|wait <jobId>");
            return EXIT_USAGE;
        }

        String projectDir;
        if (dirOverride != null) {
            projectDir = Path.of(dirOverride).toAbsolutePath().normalize().toString();
        } else {
            projectDir = gitRootOrCwd();
        }

        base = "http://127.0.0.1:" + System.getenv().getOrDefault("IB_PORT", "8188");

        // health pre-check with start hint (also the W2 timeouts source)
        Map<String, Object> health = getMap("/v1/health");
        if (health == null) {
            err("nop-ib service not reachable at " + base
                    + " — run: <dist>/bin/start.sh");
            return EXIT_TIMEOUT;
        }

        String cmd = args.get(0);
        List<String> rest = args.subList(1, args.size());
        rest.removeIf("--quiet"::equals);

        String attachJid = null;
        if (cmd.equals("wait")) {
            attachJid = rest.isEmpty() ? null : rest.get(0);
            if (attachJid == null || attachJid.isBlank()) {
                err("usage: ib-run wait <jobId>   (job id is printed by timed-out runs "
                        + "and submit responses)");
                return EXIT_USAGE;
            }
        }

        wantJson = rest.contains("--json");

        long clientDeadlineSec = clientDeadlineSeconds(health);

        String jid = attachJid;
        if (jid != null) {
            say("re-attaching to job " + jid + " (no resubmit — the server-side job "
                    + "keeps running)");
        } else {
            Map<String, Object> payload = Map.of(
                    "projectDir", projectDir,
                    "cmd", cmd,
                    "args", rest,
                    "wait", false);
            HttpResponse<String> resp = post("/v1/run", JsonOut.write(payload));
            if (resp == null) {
                err("submit failed: connection error");
                return EXIT_USAGE;
            }
            int code = resp.statusCode();
            Map<String, Object> body = parseOrDump(resp.body());
            if (body == null)
                return EXIT_USAGE;
            if (code == 429) {
                // plan 2609 W5: observable backpressure
                err("error (429): " + body.get("error"));
                err("queueDepth=" + body.get("queueDepth") + " queueLimit="
                        + body.get("queueLimit"));
                err("hint: back off, then retry with the SAME clientRequestId so the "
                        + "retry is idempotent (POST /v1/run), or check GET "
                        + base + "/v1/queue");
                return EXIT_USAGE;
            }
            if (code < 200 || code >= 300) {
                err("error (" + code + "): " + body.get("error"));
                return EXIT_USAGE;
            }
            Object errField = body.get("error");
            if (errField != null && !String.valueOf(errField).isBlank()) {
                err("error (" + code + "): " + errField);
                return EXIT_USAGE;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> job = body.containsKey("job")
                    ? (Map<String, Object>) body.get("job") : body;
            jid = job.get("id") != null ? String.valueOf(job.get("id")) : null;
            if (jid == null) {
                Object topId = body.get("id");
                jid = topId != null ? String.valueOf(topId) : null;
            }
            if (jid == null) {
                err("error: no job id in response: " + body);
                return EXIT_USAGE;
            }
        }

        String snapshot = pollUntilTerminal(jid, clientDeadlineSec);
        if (snapshot == null)
            return EXIT_TIMEOUT; // deadline message + re-attach hints already printed

        // stdout contract: --json → the terminal snapshot verbatim; summary → stderr
        Map<String, Object> d = parseOrDump(snapshot);
        if (d == null)
            return EXIT_USAGE;
        Object errField = d.get("error");
        if (errField != null && !String.valueOf(errField).isBlank()) {
            err("error (0): " + errField);
            return EXIT_USAGE;
        }
        if (wantJson) {
            STDOUT.println(snapshot);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> job = d.containsKey("job")
                ? (Map<String, Object>) d.get("job") : d;
        String state = str(d.get("state"), str(job.get("state"), "-"));
        Integer exitCode = intOf(d.get("exit"), intOf(job.get("exit"), null));
        if (exitCode == null) {
            // cancelled/failed jobs may report no exit at top level — never exit 0
            // on a non-done state
            exitCode = state.equals("done") ? 0 : 1;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> fb = d.containsKey("fallback")
                ? (Map<String, Object>) d.get("fallback") : null;
        err("exit=" + exitCode + " state=" + state + " fallback="
                + (fb != null && fb.get("reason") != null ? fb.get("reason") : "-"));
        err("log: " + str(job.get("logPath"), "-"));
        for (String key : new String[] {"stderr", "logTail", "error"}) {
            Object v = job.get(key) != null ? job.get(key) : d.get(key);
            if (v != null && !String.valueOf(v).isEmpty()) {
                err("--- " + key + " ---");
                err(v instanceof String ? (String) v : JsonOut.write(v));
                break;
            }
        }
        return exitCode;
    }

    /** Long-poll chain until terminal; null when the client deadline expires. */
    private static String pollUntilTerminal(String jid, long deadlineSec) {
        long deadline = System.nanoTime() + deadlineSec * 1_000_000_000L;
        String lastState = null;
        int lastAhead = -1;
        String lastLine = "";
        long lastQueuedPrint = 0;
        long lastRunningPrint = 0;
        long lastErrorPrint = 0;
        while (true) {
            if (System.nanoTime() > deadline) {
                // IB-FIX-9: the client giving up must not dead-end the caller
                err("error: timed out waiting for job " + jid
                        + " — the server-side job KEEPS RUNNING");
                err("hint: re-attach with: ib-run wait " + jid);
                err("hint: or poll: GET " + base + "/v1/job/" + jid + "?waitMs=60000 "
                        + "(cancel: DELETE " + base + "/v1/job/" + jid + ")");
                return null;
            }
            Map<String, Object> d;
            try {
                // long-poll chain (plan 2609 V4): the server returns on state
                // change or after waitMs; ~10s slices keep progress lines live
                // without the old 2s poll cadence
                d = getMap("/v1/job/" + jid + "?waitMs=10000");
            } catch (Exception e) {
                long now = System.currentTimeMillis();
                if (now - lastErrorPrint >= 10_000) {
                    say("poll failed (" + e.getClass().getSimpleName() + ": " + e.getMessage()
                            + "); retrying — job " + jid);
                    lastErrorPrint = now;
                }
                sleep(2000);
                continue;
            }
            if (d == null) {
                sleep(2000);
                continue;
            }
            String state = str(d.get("state"), "");
            long now = System.currentTimeMillis();
            if (state.equals("queued")) {
                int ahead = intOf(d.get("queueAhead"), 0);
                String running = str(d.get("runningJobId"), "-");
                long waitMs = intOf(d.get("queueWaitMs"), 0);
                String line = "queued: " + ahead + " job(s) ahead (running: " + running
                        + ") — waiting, " + waitMs / 1000 + "s so far | log: "
                        + str(d.get("logPath"), "-")
                        + " (poll GET " + base + "/v1/job/" + jid + "?waitMs=0)";
                if (!state.equals(lastState) || ahead != lastAhead
                        || now - lastQueuedPrint >= 10_000) {
                    say(line);
                    lastQueuedPrint = now;
                }
                lastState = state;
                lastAhead = ahead;
            } else if (state.equals("running")) {
                @SuppressWarnings("unchecked")
                Map<String, Object> prog = d.containsKey("progress")
                        && d.get("progress") instanceof Map
                        ? (Map<String, Object>) d.get("progress") : Map.of();
                String phase = str(prog.get("phase"), str(prog.get("cmd"), "executing"));
                long runMs = intOf(d.get("runMs"), 0);
                String line = "running: " + phase + " (" + runMs / 1000 + "s) | log: "
                        + str(d.get("logPath"), "-");
                // IB-FIX-9: throttle to one line per 10s
                if (!state.equals(lastState) || !line.equals(lastLine)
                        || now - lastRunningPrint >= 10_000) {
                    say(line);
                    lastRunningPrint = now;
                }
                lastState = state;
                lastLine = line;
            } else if (state.equals("done") || state.equals("failed")
                    || state.equals("cancelled")) {
                return JsonOut.write(d);
            }
            // else: unknown state — keep polling
            lastState = state;
        }
    }

    /** IB_RUN_TIMEOUT overrides; default from health timeouts (W2), 30 min fallback. */
    private static long clientDeadlineSeconds(Map<String, Object> health) {
        String env = System.getenv("IB_RUN_TIMEOUT");
        if (env != null && !env.isBlank()) {
            try {
                return Long.parseLong(env.trim());
            } catch (NumberFormatException e) {
                // fall through to health-derived default
            }
        }
        long fallbackMs = 30 * 60 * 1000L;
        if (health != null && health.get("timeouts") instanceof Map<?, ?> t
                && t.get("jobStallTimeoutMillis") instanceof Number n && n.longValue() > 0)
            return n.longValue() / 1000;
        return fallbackMs / 1000;
    }

    private static String gitRootOrCwd() {
        try {
            Process p = new ProcessBuilder("git", "rev-parse", "--show-toplevel")
                    .redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8).trim();
            p.waitFor();
            if (p.exitValue() == 0 && !out.isEmpty())
                return Path.of(out.split("\n")[0]).toAbsolutePath().normalize().toString();
        } catch (Exception e) {
            // fall through to cwd
        }
        return Path.of("").toAbsolutePath().normalize().toString();
    }

    private static Map<String, Object> getMap(String pathAndQuery) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + pathAndQuery))
                .timeout(Duration.ofSeconds(70)).GET().build();
        try {
            HttpResponse<byte[]> resp = HTTP.send(req,
                    HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300)
                return null;
            // explicit UTF-8 decode — never the platform charset (cp1252 defect)
            String body = new String(resp.body(), StandardCharsets.UTF_8);
            return JsonIn.readAsMap(body);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException)
                Thread.currentThread().interrupt();
            return null;
        }
    }

    private static HttpResponse<String> post(String path, String json) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        try {
            // ofString decodes as UTF-8 by default (never the platform charset)
            return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException)
                Thread.currentThread().interrupt();
            return null;
        }
    }

    private static Map<String, Object> parseOrDump(String raw) {
        try {
            return JsonIn.readAsMap(raw);
        } catch (Exception e) {
            err(raw);
            return null;
        }
    }

    private static String str(Object v, String dflt) {
        return v == null ? dflt : String.valueOf(v);
    }

    private static Integer intOf(Object v, Integer dflt) {
        if (v instanceof Number n)
            return n.intValue();
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException e) {
                return dflt;
            }
        }
        return dflt;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void say(String msg) {
        if (!quiet)
            err(msg);
    }

    private static void err(String msg) {
        System.err.println(msg);
    }
}
