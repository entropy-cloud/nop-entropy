package io.nop.ib.cli;

import io.nop.ib.compile.IncrementalCompileExecutor;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.EffectivePomParser;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2600 Phase 3 regression pins covering DF-10, DF-11, DF-12.
 */
class TestPhase3ArchitectureAndRefactor {

    @Test
    void surefireReportParserHandlesReorderedAttributesPassingXmlAndMalformedXml(@TempDir Path repo) throws Exception {
        IbModule mod = new IbModule();
        mod.setArtifactId("demo");
        mod.setBasedir("demo");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(mod);

        Path reports = repo.resolve("demo/target/surefire-reports");
        Files.createDirectories(reports);
        // reordered attributes (failures before tests) + passing suite must NOT be treated as failed
        Files.writeString(reports.resolve("TEST-io.demo.PassingTest.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite failures="0" skipped="1" errors="0" tests="5" name="io.demo.PassingTest">
                  <testcase classname="io.demo.PassingTest" name="ok"/>
                </testsuite>
                """);
        // failing suite with nested/hyphenated testcase classname
        Files.writeString(reports.resolve("TEST-io.demo.Outer$Inner-Test.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite errors="0" tests="2" failures="1" skipped="0" name="io.demo.Outer$Inner-Test">
                  <testcase classname="io.demo.Outer$Inner" name="boom"><failure message="bad"/></testcase>
                </testsuite>
                """);
        // malformed XML must emit explicit warning rather than crash or silently pass
        Files.writeString(reports.resolve("TEST-io.demo.Broken.xml"), "<testsuite unclosed");

        StringWriter warnBuf = new StringWriter();
        PrintWriter err = new PrintWriter(warnBuf, true);
        int[] totals = SurefireReportParser.surefireReportsSummary(model, List.of("demo"), err);
        assertArrayEquals(new int[]{7, 1, 0, 1}, totals);
        assertTrue(warnBuf.toString().contains("malformed surefire XML"),
                "malformed XML must emit warning: " + warnBuf);

        List<String> failed = SurefireReportParser.failedClassesFromReports(reports, err);
        assertEquals(List.of("io.demo.Outer$Inner"), failed,
                "passing XML must not be recorded as failed; failing classname must come from XML attribute");
    }

    @Test
    void testConfigLoadsOnceAndWarnsOnInvalidTypesOrJson(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("nop-ib.config.json"), """
                {
                  "test": {
                    "batchSize": "not-a-number",
                    "useSingleFork": true,
                    "workerBudget": 3,
                    "workerMaxClasses": 5,
                    "resetters": ["example.MyResetter"]
                  }
                }
                """);
        StringWriter errBuf = new StringWriter();
        TestConfig cfg = TestConfig.load(repo, new PrintWriter(errBuf, true));
        assertTrue(cfg.useSingleFork);
        assertEquals(3, cfg.workerBudgetCap);
        assertEquals(5, cfg.workerMaxClasses);
        assertEquals(List.of("example.MyResetter"), cfg.resetters);
        assertFalse(cfg.warnings.isEmpty(), "wrong field type must produce an explicit warning");
        assertTrue(errBuf.toString().contains("test.batchSize must be a number"), errBuf.toString());

        Files.writeString(repo.resolve("nop-ib.config.json"), "{ invalid json");
        StringWriter errBuf2 = new StringWriter();
        TestConfig broken = TestConfig.load(repo, new PrintWriter(errBuf2, true));
        assertFalse(broken.warnings.isEmpty());
        assertTrue(errBuf2.toString().contains("failed to parse"), errBuf2.toString());
    }

    @Test
    void effectivePomCapturesBuildHelperSourcesAndProtectsFromOrphanSweep(@TempDir Path repo) throws Exception {
        Path modDir = repo.resolve("mod");
        Files.createDirectories(modDir.resolve("src/main/java/p"));
        Files.createDirectories(modDir.resolve("src/main/extra/p"));
        Files.createDirectories(modDir.resolve("target/classes/p"));

        String effectivePom = """
                <project>
                  <groupId>g</groupId>
                  <artifactId>mod</artifactId>
                  <version>1.0</version>
                  <build>
                    <sourceDirectory>%s</sourceDirectory>
                    <testSourceDirectory>%s</testSourceDirectory>
                    <outputDirectory>%s</outputDirectory>
                    <testOutputDirectory>%s</testOutputDirectory>
                    <plugins>
                      <plugin>
                        <groupId>org.codehaus.mojo</groupId>
                        <artifactId>build-helper-maven-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>add-extra</id>
                            <goals><goal>add-source</goal></goals>
                            <configuration>
                              <sources><source>%s</source></sources>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(
                modDir.resolve("src/main/java"),
                modDir.resolve("src/test/java"),
                modDir.resolve("target/classes"),
                modDir.resolve("target/test-classes"),
                modDir.resolve("src/main/extra"));

        Path dump = repo.resolve("effective-pom.xml");
        Files.writeString(dump, effectivePom);
        List<IbModule> parsed = new EffectivePomParser(repo.toString()).parse(dump.toFile());
        assertEquals(1, parsed.size());
        IbModule parsedMod = parsed.get(0);
        assertEquals(List.of("mod/src/main/extra"), parsedMod.getAdditionalSourceDirs());

        // round-trip through toMap/fromMap
        IbModule roundTripped = IbModule.fromMap(parsedMod.toMap());
        assertEquals(List.of("mod/src/main/extra"), roundTripped.getAdditionalSourceDirs());

        // compile a regular source + pre-existing class from extra root; orphan sweep must NOT delete Extra.class
        Files.writeString(modDir.resolve("src/main/java/p/Main.java"), "package p; public class Main {}");
        Path extraSrc = modDir.resolve("src/main/extra/p/Extra.java");
        Files.writeString(extraSrc, "package p; public class Extra {}");
        var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d",
                modDir.resolve("target/classes").toString(), extraSrc.toString()));
        Path extraClass = modDir.resolve("target/classes/p/Extra.class");
        assertTrue(Files.isRegularFile(extraClass));

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(roundTripped);
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("mod"));
        plan.getCompileFiles().put("mod", List.of("mod/src/main/java/p/Main.java"));

        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(
                model, new UnitIndexStore(repo), false);
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);
        assertTrue(outcome.isSuccess(), "compile should succeed");
        assertTrue(Files.isRegularFile(extraClass),
                "class produced from build-helper add-source root must NOT be deleted as orphan");
    }

    @Test
    void compileCommandRefreshesUnitIndexAfterDelegatedFallback(@TempDir Path repo) throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.createDirectories(repo.resolve("mod/src/main/java/p"));
        Files.createDirectories(repo.resolve("mod/target/classes"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path src = repo.resolve("mod/src/main/java/p/Fresh.java");
        Files.writeString(src, "package p; public class Fresh {}");
        var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d",
                repo.resolve("mod/target/classes").toString(), src.toString()));

        Map<String, Object> modelMap = new LinkedHashMap<>();
        modelMap.put("formatVersion", IbModel.FORMAT_VERSION);
        modelMap.put("repoRoot", repo.toString());
        modelMap.put("pomHashes", new LinkedHashMap<>());
        Map<String, Object> mod = new LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "mod");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "mod");
        mod.put("sourceDirectory", "mod/src/main/java");
        mod.put("outputDirectory", "mod/target/classes");
        mod.put("dependencies", List.of());
        mod.put("externalArtifacts", List.of());
        modelMap.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(modelMap));

        IbEngine engine = new IbEngine(repo);
        CompileCommand.refreshDelegatedIndexes(engine, engine.model(), List.of("mod"));
        assertNotNull(engine.index("mod"));
        assertNotNull(engine.index("mod").classInfo("p.Fresh"),
                "unit index must reflect newly compiled classes after plan-level Maven fallback");
    }
}
