package io.nop.ib.cli;

import io.nop.ib.engine.IbEngine;
import io.nop.ib.model.IbModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCustomSourceDispatch {
    @Test
    void explicitCustomRootTestDelegatesToMaven(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setBasedir("module");
        module.setSourceDir("module/src/main/java");
        module.setTestSourceDir("module/custom-tests");
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path marker = repo.resolve("maven-called.txt");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Files.writeString(fakeMaven, windows ? "@echo called>\"" + marker + "\"\r\nexit /b 0\r\n"
                : "#!/bin/sh\necho called > '" + marker + "'\nexit 0\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            TestCommand.TestRun run = TestCommand.runModuleTests(new IbEngine(repo), module,
                    java.util.List.of("example.ExampleTest"), "junit", true,
                    new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), 1);
            assertEquals("surefire(custom-source-roots)", run.kind);
            assertEquals(Commands.EXIT_OK, run.exitCode);
            assertTrue(Files.isRegularFile(marker), "the Maven fallback must actually execute");
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }
}
