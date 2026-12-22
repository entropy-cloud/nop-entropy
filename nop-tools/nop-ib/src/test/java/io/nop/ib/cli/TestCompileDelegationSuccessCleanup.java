package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.engine.SourceSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit F-part1-03 regression pin: the codegen task-failure Maven delegation
 * used to skip the plan-level post-success bookkeeping (snapshot save +
 * clearPendingCompileImpact + delegated-index refresh), leaving
 * {@code pending-compile-impact.json} behind — every later test run then failed
 * "pending compile recovery remains incomplete" with exit 1, dirty scans were
 * recompiled, and unit indexes went stale. Both delegation paths now funnel
 * through {@link CompileCommand#afterDelegationSuccess}.
 */
class TestCompileDelegationSuccessCleanup {

    private IbEngine engineAt(@TempDir Path repo) throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        Map<String, Object> mod = new java.util.LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "mod");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "mod");
        mod.put("sourceDirectory", "mod/src/main/java");
        mod.put("dependencies", List.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        return new IbEngine(repo);
    }

    @Test
    void clearsPendingImpactAndPersistsSnapshot(@TempDir Path repo) throws Exception {
        IbEngine engine = engineAt(repo);
        Path pending = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.writeString(pending, "{\"formatVersion\":\"2\",\"modules\":[\"a\"]}");

        SourceSnapshot snapshotRef = new SourceSnapshot(engine);
        Path src = repo.resolve("mod/src/main/java/A.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "class A {}\n");
        snapshotRef.scanSources(engine.model(), List.of("mod"));

        assertFalse(Files.exists(repo.resolve(".nop-ib/source-snapshot.json")),
                "precondition: snapshot not yet persisted");

        CompileCommand.afterDelegationSuccess(engine, engine.model(), List.of(), snapshotRef);

        assertFalse(Files.exists(pending),
                "a successful Maven delegation satisfies the pending compile intent");
        assertTrue(Files.exists(repo.resolve(".nop-ib/source-snapshot.json")),
                "the scan-refreshed snapshot must be persisted, not discarded");
    }

    @Test
    void nullSnapshotRefStillClearsPendingImpact(@TempDir Path repo) throws Exception {
        IbEngine engine = engineAt(repo);
        Path pending = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.createDirectories(pending.getParent());
        Files.writeString(pending, "{\"formatVersion\":\"2\",\"modules\":[]}");

        CompileCommand.afterDelegationSuccess(engine, engine.model(), List.of(), null);

        assertFalse(Files.exists(pending),
                "-pl scopes carry no snapshotRef but the pending marker is still cleared");
        assertFalse(Files.exists(repo.resolve(".nop-ib/source-snapshot.json")));
    }

    @Test
    void unknownDelegateModulesDoNotThrow(@TempDir Path repo) throws Exception {
        IbEngine engine = engineAt(repo);
        Path pending = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.createDirectories(pending.getParent());
        Files.writeString(pending, "{\"formatVersion\":\"2\",\"modules\":[]}");

        CompileCommand.afterDelegationSuccess(engine, engine.model(),
                List.of("no-such-module"), null);

        assertFalse(Files.exists(pending),
                "index refresh tolerates modules absent from the model");
    }
}
