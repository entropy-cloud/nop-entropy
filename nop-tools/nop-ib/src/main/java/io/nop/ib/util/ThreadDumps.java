package io.nop.ib.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Thread-dump capture for hung child JVMs, via {@code $JAVA_HOME/bin/jcmd
 * <pid> Thread.print}. Used by the fork watchdog right before it kills a hung
 * worker: without the dump, a 300s+ silence is indistinguishable between a
 * deadlock, an infinite loop, and a genuinely slow build — the dump names the
 * guilty frames (observed: PulsarMessageService.doStop lock-order inversion).
 *
 * <p>Best-effort by contract: any failure (no jcmd, attach refused, timeout)
 * returns {@code null} and the caller proceeds with the kill. Diagnostics must
 * never make the teardown worse.
 */
public final class ThreadDumps {

    private ThreadDumps() {
    }

    /** null when the dump cannot be captured for any reason. */
    public static String capture(long pid, long timeoutMillis) {
        Path jcmd = locateJcmd();
        if (jcmd == null)
            return null;
        try {
            Process proc = new ProcessBuilder(jcmd.toString(), Long.toString(pid), "Thread.print")
                    .redirectErrorStream(true)
                    .start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (out.length() < 64_000)
                        out.append(line).append('\n');
                }
            }
            if (!proc.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
                return null;
            }
            // jcmd reports "not a Java process" / unknown pid on stdout with a
            // non-zero exit: only a clean run is a real dump
            if (proc.exitValue() != 0)
                return null;
            String text = out.toString();
            return text.isBlank() ? null : text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    /** null when this JDK installation ships no jcmd (JRE-only layouts). */
    static Path locateJcmd() {
        String javaHome = System.getProperty("java.home");
        if (javaHome == null)
            return null;
        String exe = ProcessHandle.current().info().command()
                .map(c -> c.endsWith(".exe") ? "jcmd.exe" : "jcmd")
                .orElse(System.getProperty("os.name", "").toLowerCase().contains("win")
                        ? "jcmd.exe" : "jcmd");
        Path p = Path.of(javaHome, "bin", exe);
        return Files.isRegularFile(p) ? p : null;
    }
}
