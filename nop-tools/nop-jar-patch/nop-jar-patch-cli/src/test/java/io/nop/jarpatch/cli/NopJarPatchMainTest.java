package io.nop.jarpatch.cli;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class NopJarPatchMainTest {
    @Test
    void runReturnsIntegerExitCode() {
        // picocli handles usage/subcommand dispatch internally;
        // the key contract is that run() returns without crashing
        int code = NopJarPatchMain.run(new String[0]);
        assertTrue(code >= 0, "exit code must be non-negative: " + code);
    }

    @Test
    void classIsPublicAndHasMainMethod() throws Exception {
        var clazz = Class.forName("io.nop.jarpatch.cli.NopJarPatchMain");
        assertNotNull(clazz);
        var main = clazz.getMethod("main", String[].class);
        assertNotNull(main);
        var run = clazz.getMethod("run", String[].class);
        assertEquals(int.class, run.getReturnType());
    }

    private static void assertTrue(boolean condition, String message) {
        org.junit.jupiter.api.Assertions.assertTrue(condition, message);
    }

    private static void assertNotNull(Object o) {
        org.junit.jupiter.api.Assertions.assertNotNull(o);
    }

    private static void assertEquals(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
