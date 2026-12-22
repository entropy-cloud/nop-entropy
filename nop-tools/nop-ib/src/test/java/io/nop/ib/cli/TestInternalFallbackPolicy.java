package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.UnitIndexer;
import io.nop.ib.json.JsonOut;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestInternalFallbackPolicy {
    @Test
    void failPolicyRejectsInternalMavenBeforeLaunching(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Path source = repo.resolve("module/src/main/java/example/Source.java");
        Path output = repo.resolve("module/target/classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(output);
        Files.writeString(repo.resolve("module/pom.xml"), "<project><build><generated-sources/></build></project>");
        Files.writeString(source, "package example; public class Source { }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", output.toString(), source.toString()));
        Map<String, Object> module = new LinkedHashMap<>();
        module.put("groupId", "example");
        module.put("artifactId", "module");
        module.put("version", "1");
        module.put("packaging", "jar");
        module.put("basedir", "module");
        module.put("sourceDirectory", "module/src/main/java");
        module.put("outputDirectory", "module/target/classes");
        module.put("dependencies", List.of());
        module.put("externalArtifacts", List.of());
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", Map.of());
        model.put("modules", List.of(module));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));
        IbEngine engine = new IbEngine(repo);
        engine.getUnitStore().save(new UnitIndexer().scan("module", List.of(output), repo.resolve("module")));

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
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int exit = CompileCommand.runCompile(engine, List.of("module/src/main/java/example/Source.java"),
                    null, "fail", false, true, new PrintWriter(out, true), new PrintWriter(err, true),
                    RunLog.start(repo, "compile"));
            assertEquals(Commands.EXIT_FALLBACK_REJECTED, exit, () -> "out=" + out + " err=" + err);
            assertFalse(Files.exists(marker), "fail policy must not launch Maven");
            assertTrue(out.toString().contains("\"required\":true"), () -> "out=" + out);
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }
}
