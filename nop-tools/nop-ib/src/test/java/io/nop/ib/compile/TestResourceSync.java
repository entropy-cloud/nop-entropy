package io.nop.ib.compile;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Direct regression pins for {@link ResourceSync} (DF-13b / TEST-06).
 */
class TestResourceSync {

    private IbModel model(Path repo) {
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod");
        mod.setVersion("1");
        mod.setBasedir("mod");
        mod.setOutputDir("mod/target/classes");
        mod.setTestOutputDir("mod/target/test-classes");
        mod.getResourceDirs().add("mod/src/main/resources");
        mod.getTestResourceDirs().add("mod/src/test/resources");
        IbModel m = new IbModel();
        m.setRepoRoot(repo.toString());
        m.addModule(mod);
        return m;
    }

    @Test
    void syncCopiesUpdatesDeletesMainAndTestResources(@TempDir Path repo) throws Exception {
        IbModel m = model(repo);
        Path mainRes = repo.resolve("mod/src/main/resources/cfg/app.yaml");
        Path testRes = repo.resolve("mod/src/test/resources/fixture.json");
        Files.createDirectories(mainRes.getParent());
        Files.createDirectories(testRes.getParent());
        Files.writeString(mainRes, "a: 1\n");
        Files.writeString(testRes, "{\"ok\":true}\n");

        ResourceSync sync = new ResourceSync(m);
        sync.sync(List.of("mod/src/main/resources/cfg/app.yaml",
                "mod/src/test/resources/fixture.json",
                "mod/src/main/java/Ignored.java"));

        assertEquals("a: 1\n", Files.readString(repo.resolve("mod/target/classes/cfg/app.yaml")));
        assertEquals("{\"ok\":true}\n", Files.readString(repo.resolve("mod/target/test-classes/fixture.json")));
        assertEquals(2, sync.getCopied().size());
        assertTrue(sync.getDeleted().isEmpty());

        // delete source resource -> sync removes stale copy from target/classes
        Files.delete(mainRes);
        ResourceSync sync2 = new ResourceSync(m);
        sync2.sync(List.of("mod/src/main/resources/cfg/app.yaml"));
        assertFalse(Files.exists(repo.resolve("mod/target/classes/cfg/app.yaml")),
                "deleted source resource must be removed from target/classes");
        assertEquals(List.of("mod/src/main/resources/cfg/app.yaml"), sync2.getDeleted());
    }

    @Test
    void reconcileModuleCopiesMissingAndStaleResourcesAndSkipsFresh(@TempDir Path repo) throws Exception {
        IbModel m = model(repo);
        Path res = repo.resolve("mod/src/main/resources/hello.txt");
        Files.createDirectories(res.getParent());
        Files.writeString(res, "v1");

        ResourceSync rec = new ResourceSync(m);
        int[] first = rec.reconcileModule(m.module("mod"));
        assertEquals(1, first[0], "missing target resource must be copied");
        assertEquals(0, first[1]);
        assertEquals("v1", Files.readString(repo.resolve("mod/target/classes/hello.txt")));

        // fresh target is skipped
        int[] second = rec.reconcileModule(m.module("mod"));
        assertEquals(0, second[0], "up-to-date resource must be skipped");

        // newer source triggers overwrite
        Files.writeString(res, "v2-newer");
        Files.setLastModifiedTime(res, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));
        int[] third = rec.reconcileModule(m.module("mod"));
        assertEquals(1, third[0], "stale target resource must be overwritten");
        assertEquals("v2-newer", Files.readString(repo.resolve("mod/target/classes/hello.txt")));
    }
}
