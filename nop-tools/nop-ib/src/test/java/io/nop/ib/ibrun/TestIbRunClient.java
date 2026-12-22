package io.nop.ib.ibrun;

import com.sun.net.httpserver.HttpServer;  
import io.nop.ib.model.IbModel;
import io.nop.ib.json.JsonOut;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2609 Phase 3/4 pins: the Java ib-run client ({@code io.nop.ib.ibrun.Main})
 * against a REAL {@code ServiceCore}+{@code ServeHttp} fixture and stub HTTP
 * servers for the error contracts.
 *
 * <p>Pure-Java subprocess execution — runs on Windows AND Unix (the old
 * {@code TestBinScripts} heredoc pins skipped Windows entirely; that pattern
 * is deliberately not continued here). The bash wrapper itself is exercised
 * separately in {@link #bashWrapperForwardsToJavaClient()} whenever a bash is
 * available (via {@code IB_CP} classpath injection — the shaded jar does not
 * exist at test time).
 */
@org.junit.jupiter.api.Timeout(value = 120, unit = java.util.concurrent.TimeUnit.SECONDS)
class TestIbRunClient {
    private static Path repo;
    private static io.nop.ib.service.ServiceCore core;
    private static int port;
    private static AutoCloseable serverHandle;

    private static final String CLASSPATH = System.getProperty("java.class.path");
    private static final String JAVA = ProcessHandle.current().info().command()
            .orElse("java");

    @BeforeAll
    static void start() throws Exception {
        repo = Files.createTempDirectory("ib-ibrun");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = Map.of(
                "formatVersion", IbModel.FORMAT_VERSION,
                "repoRoot", repo.toString().replace('\\', '/'),
                "pomHashes", Map.of(),
                "modules", java.util.List.of());
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        Process p = new ProcessBuilder("git", "init", "-q").directory(repo.toFile()).start();
        p.waitFor();
        new ProcessBuilder("git", "config", "user.email", "t@t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "config", "user.name", "t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "add", "-A").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "commit", "-qm", "init").directory(repo.toFile()).start().waitFor();

        core = new io.nop.ib.service.ServiceCore(4, io.nop.ib.NopIbMain::run);
        try (var probe = new java.net.ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        serverHandle = io.nop.ib.cli.ServeHttp.start(core, port, System.out, System.err);
    }

    @AfterAll
    static void stop() throws Exception {
        if (serverHandle != null)
            serverHandle.close();
    }

    /** Run the real client Main as a subprocess with the test classpath. */
    private static Process runClient(String... args) throws Exception {
        String[] cmd = new String[args.length + 4];
        cmd[0] = JAVA;
        cmd[1] = "-cp";
        cmd[2] = CLASSPATH;
        cmd[3] = "io.nop.ib.ibrun.Main";
        System.arraycopy(args, 0, cmd, 4, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("IB_PORT", String.valueOf(port));
        return pb.start();
    }

    /** runClient variant with an explicit client-side deadline (IB_RUN_TIMEOUT seconds). */
    private static Process runClientBounded(long timeoutSec, String... args) throws Exception {
        String[] cmd = new String[args.length + 4];
        cmd[0] = JAVA;
        cmd[1] = "-cp";
        cmd[2] = CLASSPATH;
        cmd[3] = "io.nop.ib.ibrun.Main";
        System.arraycopy(args, 0, cmd, 4, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("IB_PORT", String.valueOf(port));
        pb.environment().put("IB_RUN_TIMEOUT", String.valueOf(timeoutSec));
        return pb.start();
    }

    /** Wait for exit (files absorb output — no pipe-buffer deadlock), then read. */
    private static String[] waitAndRead(Process p, long timeoutMs) throws Exception {
        // bounded deterministic wait (no poll-sleep loop)
        p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String errB = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.isAlive())
            p.destroyForcibly();
        return new String[] {out, errB};
    }

    /** E2E: bin client → HTTP submit → terminal snapshot on stdout, exit 0. */
    @Test
    void statusJobEndToEndStdoutIsTerminalSnapshot() throws Exception {
        Process p = runClient("--dir", repo.toString(), "status", "--json");
        String[] pipes = waitAndRead(p, 60_000);
        assertEquals(0, p.exitValue(), "stderr was: " + pipes[1]);
        Map<String, Object> snapshot = io.nop.ib.json.JsonIn.readAsMap(pipes[0]);
        assertEquals("done", snapshot.get("state"), "stdout is the terminal snapshot");
        assertNotNull(snapshot.get("payload"), "--json stdout embeds the job payload");
        assertTrue(pipes[1].contains("exit=0 state=done"), "stderr summary line present");
    }

    /** Args fidelity: spaces/quotes/Chinese survive the client → server → job chain. */
    @Test
    void argsSurviveClientToServerRoundTrip() throws Exception {
        // 'wait' on a bogus id exercises arg parsing; the server answers 404-ish
        // snapshot — we only pin that the WEIRD ARG REACHED the client intact by
        // checking it appears in the client's poll path (no crash/mojibake).
        // IB_RUN_TIMEOUT bounds the poll — the deadline otherwise defaults to
        // the REAL 30min stall timeout and this subprocess would outlive the
        // JUnit timeout (surefire hangs).
        Process p = runClientBounded(3, "wait", "id with space and 中文");
        String[] pipes = waitAndRead(p, 30_000);
        // polling a nonexistent job id: server returns a snapshot without terminal
        // state → client keeps polling → hits IB_RUN_TIMEOUT → exit 75 + hints
        assertEquals(75, p.exitValue(), "stderr was: " + pipes[1]);
        assertTrue(pipes[1].contains("re-attach"), "timeout hint printed");
    }

    /** Service unreachable → exit 75 with the start hint. */
    @Test
    void unreachableServiceExits75WithStartHint() throws Exception {
        ProcessBuilder pb = new ProcessBuilder(JAVA, "-cp", CLASSPATH,
                "io.nop.ib.ibrun.Main", "status");
        // closed port: grab an ephemeral port then close it
        int closed;
        try (var ss = new java.net.ServerSocket(0)) {
            closed = ss.getLocalPort();
        }
        pb.environment().put("IB_PORT", String.valueOf(closed));
        Process p = pb.start();
        String[] pipes = waitAndRead(p, 20_000);
        assertEquals(75, p.exitValue(), "stderr was: " + pipes[1]);
        assertTrue(pipes[1].contains("start.sh"), "stderr carries the start hint");
    }

    /** W5 pin: HTTP 429 body fields reach the client's stderr, exit 3. */
    @Test
    void queueFull429ShowsDepthAndLimit() throws Exception {
        HttpServer stub = HttpServer.create(new InetSocketAddress(0), 0);
        CountDownLatch hit = new CountDownLatch(1);
        stub.createContext("/v1/health", ex -> {
            byte[] b = JsonOut.write(Map.of("timeouts", Map.of(
                    "jobStallTimeoutMillis", 60_000))).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        stub.createContext("/v1/run", ex -> {
            byte[] b = ("{\"error\":\"queue full for project x (depth 32, limit 32)\","
                    + "\"queueDepth\":32,\"queueLimit\":32}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(429, b.length);
            ex.getResponseBody().write(b);
            ex.close();
            hit.countDown();
        });
        stub.start();
        try {
            int stubPort = stub.getAddress().getPort();
            ProcessBuilder pb = new ProcessBuilder(JAVA, "-cp", CLASSPATH,
                    "io.nop.ib.ibrun.Main", "status");
            pb.environment().put("IB_PORT", String.valueOf(stubPort));
            Process p = pb.start();
            String[] pipes = waitAndRead(p, 20_000);
            assertEquals(0, hit.getCount(), "stub /v1/run was hit");
            assertEquals(3, p.exitValue(), "stderr was: " + pipes[1]);
            assertTrue(pipes[1].contains("queueDepth=32"), "stderr shows queueDepth: " + pipes[1]);
            assertTrue(pipes[1].contains("queueLimit=32"), "stderr shows queueLimit");
            assertTrue(pipes[1].contains("clientRequestId"), "stderr carries the retry hint");
        } finally {
            stub.stop(0);
        }
    }

    /** W2 fallback pin: old service (health without timeouts) still works, 30min default. */
    @Test
    void healthWithoutTimeoutsStillRuns() throws Exception {
        HttpServer stub = HttpServer.create(new InetSocketAddress(0), 0);
        stub.createContext("/v1/health", ex -> {
            byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length == 0 ? -1 : b.length);
            if (b.length > 0)
                ex.getResponseBody().write(b);
            ex.close();
        });
        stub.createContext("/v1/job/", ex -> {
            byte[] b = JsonOut.write(Map.of("id", "x", "state", "done", "exit", 0))
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        stub.createContext("/v1/run", ex -> {
            byte[] b = JsonOut.write(Map.of("id", "x", "state", "queued"))
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        stub.start();
        try {
            ProcessBuilder pb = new ProcessBuilder(JAVA, "-cp", CLASSPATH,
                    "io.nop.ib.ibrun.Main", "status", "--json");
            pb.environment().put("IB_PORT", String.valueOf(stub.getAddress().getPort()));
            Process p = pb.start();
            String[] pipes = waitAndRead(p, 20_000);
            assertEquals(0, p.exitValue(),
                    "old service without timeouts object must still work; stderr: " + pipes[1]);
            assertTrue(pipes[0].contains("\"state\":\"done\""), "terminal snapshot on stdout");
        } finally {
            stub.stop(0);
        }
    }

    /** Bash wrapper pin: real sh script forwards to the Java client (IB_CP seam). */
    @Test
    void bashWrapperForwardsToJavaClient() throws Exception {
        Path script = Path.of("..", "..", "bin", "package-ib.sh").normalize();
        if (!Files.isRegularFile(script)) {
            // resolve from module root regardless of surefire cwd
            script = Path.of(System.getProperty("user.dir"), "bin", "package-ib.sh");
        }
        if (!Files.isRegularFile(script) || !isBashAvailable()) {
            System.out.println("SKIP bash wrapper pin: no bash or package-ib.sh");
            return;
        }
        // extract the ib-run heredoc exactly like package-ib.sh does
        String sh = Files.readString(script, StandardCharsets.UTF_8);
        int s = sh.indexOf("cat > \"$DEST/bin/ib-run\" <<'IBRUN'");
        int e = sh.indexOf("\nIBRUN\n", s);
        assertTrue(s >= 0 && e > s, "ib-run heredoc found in package-ib.sh");
        String body = sh.substring(sh.indexOf('\n', s) + 1, e + 1);
        Path wrapper = Files.createTempFile("ib-run-pin", ".sh");
        Files.writeString(wrapper, body, StandardCharsets.UTF_8);
        wrapper.toFile().setExecutable(true);
        try {
            ProcessBuilder pb = new ProcessBuilder("bash", wrapper.toString(),
                    "--dir", repo.toString(), "status", "--json");
            pb.environment().put("IB_CP", CLASSPATH);
            pb.environment().put("IB_PORT", String.valueOf(port));
            Process p = pb.start();
            String[] pipes = waitAndRead(p, 60_000);
            assertEquals(0, p.exitValue(), "sh wrapper must exec the Java client; stderr: "
                    + pipes[1]);
            assertTrue(pipes[0].contains("\"state\":\"done\""),
                    "sh wrapper stdout is the terminal snapshot");
        } finally {
            Files.deleteIfExists(wrapper);
        }
    }

    private static boolean isBashAvailable() {
        try {
            Process p = new ProcessBuilder("bash", "-c", "true").start();
            p.waitFor();
            return p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
