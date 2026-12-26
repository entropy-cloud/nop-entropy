package io.nop.ib.cli;

import io.nop.ib.json.JsonIn;
import io.nop.ib.service.ServiceCore;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Automated shell-script smoke tests for {@code bin/package-ib.sh} generated
 * {@code ib-run} and {@code ib-run-dev} scripts (DF-04 / DF-13b / TEST-14).
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestBinScripts {

    private static Path findPackageScript() {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (p != null) {
            Path cand1 = p.resolve("bin/package-ib.sh");
            if (Files.isRegularFile(cand1))
                return cand1;
            Path cand2 = p.resolve("nop-tools/nop-ib/bin/package-ib.sh");
            if (Files.isRegularFile(cand2))
                return cand2;
            p = p.getParent();
        }
        return null;
    }

    private static String extractHeredoc(String script, String marker) {
        String startTag = "<<'" + marker + "'";
        int s = script.indexOf(startTag);
        if (s < 0)
            throw new IllegalStateException("heredoc marker not found: " + marker);
        int bodyStart = script.indexOf('\n', s) + 1;
        int end = script.indexOf("\n" + marker + "\n", bodyStart);
        if (end < 0)
            end = script.indexOf("\n" + marker, bodyStart);
        return script.substring(bodyStart, end) + "\n";
    }

    @Test
    void ibRunEmitsJsonBodyPreservesSpacedArgsAndIbRunDevRejectsTraversal(@TempDir Path tmp) throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name").toLowerCase().contains("win"),
                "bash script tests run on Unix/macOS");
        Path pkgScript = findPackageScript();
        Assumptions.assumeTrue(pkgScript != null, "package-ib.sh not found");

        String pkgText = Files.readString(pkgScript, StandardCharsets.UTF_8);
        Path binDir = tmp.resolve("dist/bin");
        Files.createDirectories(binDir);
        Path ibRun = binDir.resolve("ib-run");
        Path ibRunDev = binDir.resolve("ib-run-dev");
        Files.writeString(ibRun, extractHeredoc(pkgText, "IBRUN"), StandardCharsets.UTF_8);
        Files.writeString(ibRunDev, extractHeredoc(pkgText, "IBRUNDEV"), StandardCharsets.UTF_8);
        ibRun.toFile().setExecutable(true);
        ibRunDev.toFile().setExecutable(true);

        // Plan 2609 wrapper loads io.nop.ib.ibrun.Main from the shaded jar by
        // default; a clean reactor test run has no jar yet — reuse this test JVM
        // classpath (main classes + deps) so the extracted wrapper exercises the
        // same code.
        String ibCp = System.getProperty("java.class.path");

        Path repo = tmp.resolve("proj");
        Files.createDirectories(repo);
        Files.writeString(repo.resolve("pom.xml"), "<project/>");

        AtomicReference<List<String>> capturedArgs = new AtomicReference<>(List.of());
        ServiceCore core = new ServiceCore(2, (args, engine, root, out, err, budget) -> {
            capturedArgs.set(List.of(args));
            out.println("{\"ok\":true,\"marker\":\"json-body\"}");
            return 0;
        });
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        try (AutoCloseable ignored = ServeHttp.start(core, port,
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(new ByteArrayOutputStream()))) {
            ProcessBuilder pb = new ProcessBuilder(
                    "bash", ibRun.toString(),
                    "--dir", repo.toString(),
                    "status", "--paths", "dir with spaces/Foo'Bar.java", "--json", "--quiet");
            pb.environment().put("IB_PORT", String.valueOf(port));
            pb.environment().put("IB_CP", ibCp);
            Process proc = pb.start();
            String stdout = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(proc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = proc.waitFor();
            assertEquals(0, code, "ib-run must exit 0; stderr=" + stderr);

            Map<String, Object> json = JsonIn.readAsMap(stdout);
            assertEquals("done", json.get("state"),
                    "ib-run --json stdout must be the JSON response body, not a temp path: " + stdout);
            assertTrue(capturedArgs.get().contains("dir with spaces/Foo'Bar.java"),
                    "arguments containing spaces and quotes must be preserved verbatim: " + capturedArgs.get());
        }

        // ib-run-dev rejects path traversal in $MODULE
        ProcessBuilder devPb = new ProcessBuilder("bash", ibRunDev.toString(), "../outside", "com.Main");
        devPb.directory(repo.toFile());
        Process devProc = devPb.start();
        String devErr = new String(devProc.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(3, devProc.waitFor(), "ib-run-dev must reject '../outside' with exit 3; stderr=" + devErr);
        assertTrue(devErr.contains("invalid module path"), devErr);
    }

    @Test
    void windowsCmdScriptsArePinned() throws Exception {
        Path pkgScript = findPackageScript();
        Assumptions.assumeTrue(pkgScript != null, "package-ib.sh not found");

        String pkgText = Files.readString(pkgScript, StandardCharsets.UTF_8);
        for (String file : List.of("ib.cmd", "ib-run.cmd", "start.cmd", "stop.cmd")) {
            assertTrue(pkgText.contains("$DEST/bin/" + file),
                    "package-ib.sh must emit Windows counterpart " + file);
        }

        for (String marker : List.of("IB_CMD", "IBRUN_CMD", "START_CMD", "STOP_CMD")) {
            String body = extractHeredoc(pkgText, marker);
            assertTrue(body.startsWith("@echo off\n"),
                    marker + " cmd script must start with @echo off");
        }

        assertTrue(extractHeredoc(pkgText, "IB_CMD").contains("io.nop.ib.NopIbMain"),
                "ib.cmd must launch the CLI main class");
        String ibRunCmd = extractHeredoc(pkgText, "IBRUN_CMD");
        assertTrue(ibRunCmd.contains("io.nop.ib.ibrun.Main"),
                "ib-run.cmd must launch the same client main as bin/ib-run");
        assertTrue(ibRunCmd.contains("IB_CP"),
                "ib-run.cmd must keep the IB_CP test-classpath seam");
        assertTrue(extractHeredoc(pkgText, "START_CMD").contains("serve --http --port"),
                "start.cmd must start the HTTP service");
        assertTrue(extractHeredoc(pkgText, "STOP_CMD").contains("taskkill"),
                "stop.cmd must terminate the service process");
    }
}
