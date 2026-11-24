package io.nop.ib.model;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Windows path regressions: effective-pom dumps use '\' and mvn.cmd echoes
 * `>set` lines. nop-ib must normalize both to repo-relative '/' facts itself.
 */
class TestWindowsPathNormalization {

    private static final String DUMP = """
            <?xml version="1.0" encoding="UTF-8"?>
            <projects xmlns="http://maven.apache.org/POM/4.0.0">
              <project xmlns="http://maven.apache.org/POM/4.0.0">
                <groupId>app</groupId>
                <artifactId>mod</artifactId>
                <version>1.0</version>
                <build>
                  <sourceDirectory>C:\\repo\\mod\\src\\main\\java</sourceDirectory>
                  <outputDirectory>C:\\repo\\mod\\target\\classes</outputDirectory>
                  <testOutputDirectory>C:\\repo\\mod\\target\\test-classes</testOutputDirectory>
                </build>
              </project>
            </projects>
            """;

    @Test
    void backslashDumpYieldsRepoRelativeSlashBasedir() throws Exception {
        File tmp = File.createTempFile("ib-effective-win", ".xml");
        tmp.deleteOnExit();
        Files.writeString(tmp.toPath(), DUMP, StandardCharsets.UTF_8);
        List<IbModule> modules = new EffectivePomParser("C:/repo").parse(tmp);
        assertEquals(1, modules.size());
        assertEquals("mod", modules.get(0).getBasedir());
        assertEquals("mod/target/classes", modules.get(0).getOutputDir());
    }

    @Test
    void stripMavenCmdEchoAndJavaToolBanner() {
        String raw = "C:\\can\\repo>set JAVA_HOME=C:\\jdk\\\n"
                + "Picked up JAVA_TOOL_OPTIONS: -Dnop.ib.maven=C:/maven/bin/mvn.cmd\n"
                + "C:\\Users\\dev\\.m2\\repository\n";
        assertEquals("C:\\Users\\dev\\.m2\\repository", ModelRefresher.stripMavenEchoes(raw));
    }
}
