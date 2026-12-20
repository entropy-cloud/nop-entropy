package io.nop.ib.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit F-part1-01 pins: pure reactor-behavior flags (-fae/-ff/-fn) must pass
 * the forbidden-flag gate; only explicitly attached pom/settings values
 * (-f/tmp/pom.xml, -s./x.xml, ...) are rejected.
 */
class TestMvnCommandFlagClassification {

    private final AtomicBoolean invoked = new AtomicBoolean(false);

    @AfterEach
    void restoreSeams() {
        MvnCommand.runner = (root, args, out, err) ->
                new io.nop.ib.compile.MavenFallback(root).delegate(args, out, err);
        MvnCommand.preCompileFn = MvnCommand::defaultPreCompile;
    }

    private record RunOut(int exit, String out, String err) {
    }

    private RunOut run(List<String> mvnArgs) throws Exception {
        Path repo = Files.createTempDirectory("ib-mvn-flags");
        MvnCommand.preCompileFn = (root, plModules, out, err) -> 0;
        MvnCommand.runner = (root, args, out, err) -> {
            invoked.set(true);
            return 0;
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = MvnCommand.mvn(repo, mvnArgs, false,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new RunOut(exit, out.toString(), err.toString());
    }

    @Test
    void pureBehaviorFlagsPass() throws Exception {
        for (String flag : List.of("-fae", "-ff", "-fn")) {
            invoked.set(false);
            RunOut r = run(List.of(flag, "install"));
            assertEquals(0, r.exit(), "flag " + flag + " must pass the gate: " + r.err());
            assertTrue(invoked.get(), "flag " + flag + " must delegate to the runner");
            assertFalse(r.err().contains("override not allowed"));
        }
    }

    @Test
    void attachedShortPomOverrideRejected() throws Exception {
        RunOut r = run(List.of("-f/tmp/pom.xml", "install"));
        assertEquals(Commands.EXIT_USAGE, r.exit());
        assertTrue(r.err().contains("override not allowed"));
        assertFalse(invoked.get());
    }

    @Test
    void attachedSettingsFormsRejected() throws Exception {
        for (String arg : List.of("-s./settings.xml", "-s/tmp/settings.xml",
                "-gs./global.xml", "-t./tc.xml", "-gt./gtc.xml")) {
            RunOut r = run(List.of(arg, "install"));
            assertEquals(Commands.EXIT_USAGE, r.exit(), arg + " must be rejected");
            assertFalse(invoked.get());
        }
    }

    @Test
    void separateShortValueFormsRejected() throws Exception {
        for (List<String> args : List.of(
                List.of("-f", "pom.xml", "install"),
                List.of("-s", "x.xml", "install"))) {
            RunOut r = run(args);
            assertEquals(Commands.EXIT_USAGE, r.exit(), args + " must be rejected");
            assertFalse(invoked.get());
        }
    }

    @Test
    void longOptionsAndSpellingsPass() throws Exception {
        for (List<String> args : List.of(
                List.of("--fail-at-end", "install"),
                List.of("--fail-fast", "install"),
                List.of("-T", "1C", "install"))) {
            invoked.set(false);
            RunOut r = run(args);
            assertEquals(0, r.exit(), args + " must reach the runner: " + r.err());
            assertTrue(invoked.get());
        }
    }

    @Test
    void attachedEqualsFormsStillRejected() throws Exception {
        RunOut r = run(List.of("-f=pom.xml", "install"));
        assertEquals(Commands.EXIT_USAGE, r.exit());
        assertFalse(invoked.get());
    }
}
