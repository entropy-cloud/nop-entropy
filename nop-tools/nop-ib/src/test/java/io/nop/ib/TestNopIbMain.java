package io.nop.ib;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestNopIbMain {
    private String run(String... args) {
        ByteArrayOutputStream outB = new ByteArrayOutputStream();
        ByteArrayOutputStream errB = new ByteArrayOutputStream();
        int code = NopIbMain.run(args,
                new PrintStream(outB, true, StandardCharsets.UTF_8),
                new PrintStream(errB, true, StandardCharsets.UTF_8));
        return code + "|" + outB + "|" + errB;
    }

    @Test
    void testVersion() {
        String r = run("--version");
        assertTrue(r.startsWith("0|"), r);
        assertTrue(r.contains("nop-ib "), r);
    }

    @Test
    void testHelpExitZero() {
        assertTrue(run("--help").startsWith("0|"));
        assertTrue(run().startsWith("3|"));
    }

    @Test
    void testUnimplementedCommandFailsLoudlyWithUsageCode() {
        // check/bench need a real repo state (model.json); in the surefire working dir
        // they may run deeper — assert only the pure-usage layer here
        assertTrue(run("frobnicate-x").startsWith("3|"));
        assertTrue(run().startsWith("3|"));
    }

    @Test
    void testUnknownCommandIsUsageError() {
        String r = run("frobnicate");
        assertTrue(r.startsWith("3|"), r);
        assertTrue(r.contains("unknown command"), r);
    }

    @Test
    void testClasspathOnlyFlagsRejectedOnOtherCommands() {
        // review F-nop-ib-part1-12: `ib compile --module foo` must not be
        // silently accepted (the flags only mean something for classpath);
        // validation runs before any repo/model access
        String r = run("status", "--module", "foo");
        assertTrue(r.startsWith("3|"), r);
        assertTrue(r.contains("only valid for the classpath command"), r);
        assertTrue(run("compile", "--format", "argfile").startsWith("3|"));
    }
}
