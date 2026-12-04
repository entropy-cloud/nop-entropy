package io.nop.ib.engine;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSourceSnapshotVerification {
    @Test
    void failedCompileDoesNotAdvancePersistedSourceState(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path source = repo.resolve("module/src/main/java/Source.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class Source { }");
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setBasedir("module");
        module.setSourceDir("module/src/main/java");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module);
        IbEngine engine = new IbEngine(repo);
        SourceSnapshot initial = new SourceSnapshot(engine);
        initial.scan(model, List.of("module"));
        assertTrue(initial.save());
        Files.writeString(source, "class Source { int value; }");

        SourceSnapshot failedAttempt = new SourceSnapshot(engine);
        assertTrue(failedAttempt.scan(model, List.of("module")).dirtyFiles()
                .contains("module/src/main/java/Source.java"));
        // A failed compile deliberately does not save the changed snapshot.
        SourceSnapshot retry = new SourceSnapshot(engine);
        assertTrue(retry.scan(model, List.of("module")).dirtyFiles()
                        .contains("module/src/main/java/Source.java"),
                "the next invocation must retry a change after compile failure");
    }

    @Test
    void scopedVerificationDoesNotSkipAnotherModuleAfterRestart(@TempDir Path repo) throws Exception {
        String key = "nop.ib.snapshot.verifyIntervalMs";
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "0");
            Files.writeString(repo.resolve("pom.xml"), "<project/>");
            IbModel model = new IbModel();
            model.setRepoRoot(repo.toString());
            for (String id : List.of("a", "b")) {
                IbModule module = new IbModule();
                module.setGroupId("example");
                module.setArtifactId(id);
                module.setBasedir(id);
                module.setSourceDir(id + "/src/main/java");
                model.addModule(module);
                Path source = repo.resolve(id + "/src/main/java/Source.java");
                Files.createDirectories(source.getParent());
                Files.writeString(source, "class Source { int value = 1; }");
            }
            IbEngine engine = new IbEngine(repo);
            SourceSnapshot initial = new SourceSnapshot(engine);
            initial.scan(model, List.of("a", "b"));
            assertTrue(initial.save());
            Path changed = repo.resolve("b/src/main/java/Source.java");
            FileTime mtime = Files.getLastModifiedTime(changed);
            Files.writeString(changed, "class Source { int value = 2; }");
            Files.setLastModifiedTime(changed, mtime);

            SourceSnapshot first = new SourceSnapshot(engine);
            first.scan(model, List.of("a"));
            assertTrue(first.save());
            SourceSnapshot restarted = new SourceSnapshot(engine);
            assertTrue(restarted.scan(model, List.of("b")).dirtyFiles()
                            .contains("b/src/main/java/Source.java"),
                    "verifying one module must not postpone another module's verification");
        } finally {
            if (previous == null)
                System.clearProperty(key);
            else
                System.setProperty(key, previous);
        }
    }

    @Test
    void forcedContentVerificationDetectsSameSizeAndTimestamp(@TempDir Path repo) throws Exception {
        String key = "nop.ib.snapshot.verifyIntervalMs";
        String previous = System.getProperty(key);
        try {
            System.setProperty(key, "0");
            Files.writeString(repo.resolve("pom.xml"), "<project/>");
            Path file = repo.resolve("module/src/main/java/example/Source.java");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "class Source { int value = 1; }");
            IbModule module = new IbModule();
            module.setGroupId("example");
            module.setArtifactId("module");
            module.setBasedir("module");
            module.setSourceDir("module/src/main/java");
            IbModel model = new IbModel();
            model.setRepoRoot(repo.toString());
            model.addModule(module);
            IbEngine engine = new IbEngine(repo);
            SourceSnapshot initial = new SourceSnapshot(engine);
            assertTrue(initial.scan(model, List.of("module")).dirtyFiles()
                    .contains("module/src/main/java/example/Source.java"));
            assertTrue(initial.save());

            FileTime mtime = Files.getLastModifiedTime(file);
            Files.writeString(file, "class Source { int value = 2; }");
            Files.setLastModifiedTime(file, mtime);

            SourceSnapshot restarted = new SourceSnapshot(engine);
            assertTrue(restarted.scan(model, List.of("module")).dirtyFiles()
                            .contains("module/src/main/java/example/Source.java"),
                    "forced content verification must detect an edit with unchanged size and mtime");
        } finally {
            if (previous == null)
                System.clearProperty(key);
            else
                System.setProperty(key, previous);
        }
    }

    @Test
    void singleModuleEmptyBasedirReportsSourceDeletion(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path source = repo.resolve("src/main/java/Single.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class Single {}");

        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("rootmod");
        module.setBasedir("");
        module.setSourceDir("src/main/java");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module);
        IbEngine engine = new IbEngine(repo);

        SourceSnapshot initial = new SourceSnapshot(engine);
        assertTrue(initial.scan(model, List.of("rootmod")).dirtyFiles()
                .contains("src/main/java/Single.java"));
        assertTrue(initial.save());

        Files.delete(source);
        SourceSnapshot afterDelete = new SourceSnapshot(engine);
        assertTrue(afterDelete.scan(model, List.of("rootmod")).deletedFiles()
                        .contains("src/main/java/Single.java"),
                "single-module root project (empty basedir) must report deleted Java sources");
    }

    @Test
    void resourceEditAndDeletionAreDetectedBySnapshot(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path res = repo.resolve("mod/src/main/resources/app.yaml");
        Files.createDirectories(res.getParent());
        Files.writeString(res, "k: v1\n");

        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("mod");
        module.setBasedir("mod");
        module.setSourceDir("mod/src/main/java");
        module.getResourceDirs().add("mod/src/main/resources");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module);
        IbEngine engine = new IbEngine(repo);

        SourceSnapshot initial = new SourceSnapshot(engine);
        assertTrue(initial.scan(model, List.of("mod")).dirtyFiles()
                .contains("mod/src/main/resources/app.yaml"));
        assertTrue(initial.save());

        Files.writeString(res, "k: v2-updated\n");
        SourceSnapshot edited = new SourceSnapshot(engine);
        assertTrue(edited.scan(model, List.of("mod")).dirtyFiles()
                        .contains("mod/src/main/resources/app.yaml"),
                "resource edits must be detected by SourceSnapshot");
        assertTrue(edited.save());

        Files.delete(res);
        SourceSnapshot deleted = new SourceSnapshot(engine);
        assertTrue(deleted.scan(model, List.of("mod")).deletedFiles()
                        .contains("mod/src/main/resources/app.yaml"),
                "resource deletions must be detected by SourceSnapshot");
    }

    /**
     * {@code --paths} expansion uses the source-only scan (design 12 §2.2).
     * Skipping resource roots there must not advance their snapshot entries:
     * an unsynced resource edit has to remain visible to the next full scan,
     * otherwise a later bare build would mistake stale target copies for fresh.
     */
    @Test
    void sourceOnlyScanLeavesResourceChangesForFullScan(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path res = repo.resolve("mod/src/main/resources/app.yaml");
        Files.createDirectories(res.getParent());
        Files.writeString(res, "k: v1\n");

        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("mod");
        module.setBasedir("mod");
        module.setSourceDir("mod/src/main/java");
        module.getResourceDirs().add("mod/src/main/resources");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module);
        IbEngine engine = new IbEngine(repo);

        SourceSnapshot initial = new SourceSnapshot(engine);
        initial.scan(model, List.of("mod"));
        assertTrue(initial.save());

        Files.writeString(res, "k: v2-unsynced\n");
        SourceSnapshot sourceOnly = new SourceSnapshot(engine);
        assertFalse(sourceOnly.scanSources(model, List.of("mod")).dirtyFiles()
                        .contains("mod/src/main/resources/app.yaml"),
                "source-only expansion must not claim resource coverage");

        SourceSnapshot full = new SourceSnapshot(engine);
        assertTrue(full.scan(model, List.of("mod")).dirtyFiles()
                        .contains("mod/src/main/resources/app.yaml"),
                "the unsynced resource edit must stay visible to a full scan");
    }
}
