package io.nop.jarpatch.cli;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NopJarPatchMainTest {
    private static PrintStream nullOut() {
        return new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    }

    @Test
    void placeholderFailsLoudlyNotSilently() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = NopJarPatchMain.run(new String[]{"create", "--base", "a.jar"},
                nullOut(), new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(NopJarPatchMain.EXIT_NOT_IMPLEMENTED, code);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("not yet implemented"));
    }

    @Test
    void nullArgsAlsoFailsLoudly() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = NopJarPatchMain.run(null, nullOut(),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(NopJarPatchMain.EXIT_NOT_IMPLEMENTED, code);
    }
}
