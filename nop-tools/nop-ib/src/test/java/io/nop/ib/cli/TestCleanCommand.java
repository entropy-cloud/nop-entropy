package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 11 clean pins: fast-path product invalidation with explicit
 * invalidation of every derived state (unit index, test-cache entry) — a
 * cleaned module must not serve a cached green or an index-derived selection.
 */
class TestCleanCommand {

    /** fixture root with two modules; both targets pre-populated + index + cache */
    private IbEngine setup(boolean withCache) throws Exception {
        Path repo = Files.createTempDirectory("ib-clean");
        Files.createDirectories(repo.resolve(".nop-ib/units"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        java.util.List<Map<String, Object>> mods = new java.util.ArrayList<>();
        for (String name : new String[]{"modA", "modB"}) {
            Map<String, Object> mod = new java.util.LinkedHashMap<>();
            mod.put("groupId", "g");
            mod.put("artifactId", name);
            mod.put("version", "1");
            mod.put("packaging", "jar");
            mod.put("basedir", name);
            mod.put("dependencies", List.of());
            mod.put("compilerExecutions", List.of());
            mod.put("execExecutionIds", List.of());
            mod.put("surefire", new java.util.LinkedHashMap<>());
            mod.put("externalArtifacts", List.of());
            mod.put("resources", List.of());
            mod.put("testResources", List.of());
            mod.put("outputDirectory", name + "/target/classes");
            mod.put("testOutputDirectory", name + "/target/test-classes");
            mods.add(mod);
            Files.createDirectories(repo.resolve(name + "/target/classes"));
            Files.writeString(repo.resolve(name + "/target/classes/A.class"), "x");
            Files.createDirectories(repo.resolve(name + "/target/test-classes"));
            io.nop.ib.index.UnitIndex index = io.nop.ib.index.UnitIndex.empty(name);
            io.nop.ib.index.ClassInfo info = new io.nop.ib.index.ClassInfo();
            info.setClassName(name + ".Fix");
            info.setContentHash("h");
            info.setAbiDigest("abi");
            info.setSourceFile("src/main/java/x.java");
            index.put(info);
            engineSave(repo, name, index);
        }
        model.put("modules", mods);
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        IbEngine engine = new IbEngine(repo);
        if (withCache) {
            TestCacheStore cache = new TestCacheStore(engine);
            cache.record("modA", "fpA", 0, 10, 0, 0, 0);
            cache.save();
        }
        return engine;
    }

    private void engineSave(Path repo, String id, io.nop.ib.index.UnitIndex index) {
        new io.nop.ib.index.UnitIndexStore(repo).save(index);
    }

    /** -pl cleans only the selected module; the other stays intact. */
    @Test
    void plSelectsSingleModule() throws Exception {
        IbEngine engine = setup(false);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int code = CleanCommand.clean(engine, "modA", false,
                new java.io.PrintStream(out), new java.io.PrintStream(out));
        assertEquals(0, code);
        assertFalse(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")),
                "selected module target must be gone");
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modB/target/classes")),
                "unselected module must stay");
        assertNull(engine.index("modA"), "cleaned module's unit index must be dropped");
        assertEquals("abi", engine.index("modB").getClasses().values().iterator().next().getAbiDigest(),
                "unselected module's index must survive");
    }

    /** clean-all covers every module and drops matching test-cache entries. */
    @Test
    void cleanAllDropsTestCacheEntries() throws Exception {
        IbEngine engine = setup(true);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int code = CleanCommand.clean(engine, null, true,
                new java.io.PrintStream(out), new java.io.PrintStream(out));
        assertEquals(0, code);
        String json = out.toString();
        assertTrue(json.contains("\"cleaned\""), "json output carries the cleaned list");
        assertFalse(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")));
        assertFalse(Files.exists(engine.getRepoRoot().resolve("modB/target/classes")));
        assertNull(engine.index("modA"));
        assertNull(engine.index("modB"));
        TestCacheStore reloaded = new TestCacheStore(engine);
        assertNull(reloaded.hit("modA", "fpA"),
                "cleaned module's cached green must be dropped");
    }

    /** unknown -pl id and stale model are explicit usage errors, not partial cleans. */
    @Test
    void explicitFailuresNoPartialClean() throws Exception {
        IbEngine engine = setup(false);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        assertEquals(3, CleanCommand.clean(engine, "nope", false,
                new java.io.PrintStream(out), new java.io.PrintStream(out)),
                "unknown -pl id is a usage error");
        // stale model: record a pom hash then change the pom on disk
        engine.model().getPomHashes().put("pom.xml",
                io.nop.ib.model.ModelStore.sha256(engine.getRepoRoot().resolve("pom.xml")));
        Files.writeString(engine.getRepoRoot().resolve("pom.xml"), "<project changed/>");
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        assertEquals(3, CleanCommand.clean(engine, null, false,
                new java.io.PrintStream(out), new java.io.PrintStream(err)),
                "stale model must refuse clean (no partial clean)");
        assertTrue(err.toString().contains("model refresh"),
                "the error names the remedy");
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")),
                "nothing was deleted under a stale model");
    }

    /**
     * 2026-11-25 regression: {@code clean --paths <file>} used to ignore the
     * paths entirely and fall through to the no-selection default, wiping the
     * whole reactor. Paths must now select their owning modules.
     */
    @Test
    void pathsSelectOwningModulesOnly() throws Exception {
        IbEngine engine = setup(false);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int code = CleanCommand.clean(engine, null,
                List.of("modA/src/main/java/A.java", "modA/pom.xml"), false,
                new java.io.PrintStream(out), new java.io.PrintStream(out));
        assertEquals(0, code);
        assertFalse(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")),
                "path-selected module target must be gone");
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modB/target/classes")),
                "module not named by any path must stay");
        assertNull(engine.index("modA"));
        assertTrue(engine.index("modB") != null);
    }

    /** a path outside every reactor module is a loud usage error, not a full clean. */
    @Test
    void unmappablePathIsUsageErrorNoWipe() throws Exception {
        IbEngine engine = setup(false);
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        int code = CleanCommand.clean(engine, null, List.of("outside/dir/Foo.java"), false,
                new java.io.PrintStream(err), new java.io.PrintStream(err));
        assertEquals(3, code, "unmappable path is a usage error");
        assertTrue(err.toString().contains("cannot map path"), "error names the cause");
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")),
                "nothing deleted — the old code silently wiped the whole reactor here");
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modB/target/classes")));
    }

    /** absolute paths resolve against the repo root. */
    @Test
    void absolutePathSelectsOwningModule() throws Exception {
        IbEngine engine = setup(false);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int code = CleanCommand.clean(engine, null,
                List.of(engine.getRepoRoot().resolve("modB/src/B.java").toString()), false,
                new java.io.PrintStream(out), new java.io.PrintStream(out));
        assertEquals(0, code);
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")),
                "modA untouched");
        assertFalse(Files.exists(engine.getRepoRoot().resolve("modB/target/classes")),
                "modB cleaned via absolute path");
    }

    /** -pl and --paths together are an ambiguous selection: usage error. */
    @Test
    void plAndPathsTogetherIsUsageError() throws Exception {
        IbEngine engine = setup(false);
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        assertEquals(3, CleanCommand.clean(engine, "modA", List.of("modB/pom.xml"), false,
                new java.io.PrintStream(err), new java.io.PrintStream(err)),
                "mixed selection is a usage error");
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modA/target/classes")));
        assertTrue(Files.exists(engine.getRepoRoot().resolve("modB/target/classes")));
    }
}
