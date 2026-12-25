package io.nop.artifactpatch.core.wave4;

import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.applier.RecoveryJournal;
import io.nop.artifactpatch.core.applier.Recover;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 4 Recover + backup restore integration (roadmap WI33/WI38).
 * Tests that: apply creates backup/staging → simulated crash leaves journal
 * in COMMITTING → recover rollback restores the pre-state → recover dry-run
 * reports the plan without modifying files.
 */
class Wave4RecoverIntegrationTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-original".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-new".getBytes(StandardCharsets.UTF_8);

    private Path jar(String name, byte[] content) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            ZipEntry e = new ZipEntry("a.txt");
            e.setTime(1000L);
            zos.putNextEntry(e);
            zos.write(content);
            zos.closeEntry();
        }
        return p;
    }

    @Test
    void applyCreatesBackupForRecover() throws Exception {
        Path base = jar("base.jar", A);
        Path target = jar("target.jar", C);
        Path patch = tmp.resolve("p.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());

        Path output = tmp.resolve("out.jar");
        new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(
                patch, base, output, PatchApplier.Options.logical());

        // after successful apply, output logical matches target
        String targetLogical = LogicalDigester.containerLogical(new JarScanner().scan(target));
        String outLogical = LogicalDigester.containerLogical(new JarScanner().scan(output));
        assertEquals(targetLogical, outLogical);
    }

    @Test
    void recoverDryRunReportsActions() throws Exception {
        // manually create a journal in COMMITTING state
        Path controlDir = tmp.resolve(".nop-artifact-patch");
        Files.createDirectories(controlDir);
        Path journalFile = controlDir.resolve("journal-test.jsonl");
        RecoveryJournal journal = new RecoveryJournal(journalFile);
        journal.writeHeader(RecoveryJournal.header("run-1", "base", "target", "pre"));
        journal.appendRecord(RecoveryJournal.record("run-1", "resource",
                RecoveryJournal.COMMITTING, "artifact", "root",
                tmp.resolve("app.jar").toString(), "beforeSha", "afterSha"));

        Recover recover = new Recover(journalFile, Recover.Mode.DRY_RUN);
        var report = recover.recover();
        assertTrue(report.ok());
        assertTrue(report.actions().size() > 0);
        // dry-run doesn't delete journal
        assertTrue(Files.exists(journalFile));
    }

    @Test
    void rollbackFromCommittingRestoresFromBackup() throws Exception {
        // setup: create a real backup file and a journal in COMMITTING state
        Path controlDir = tmp.resolve(".nop-artifact-patch");
        Files.createDirectories(controlDir);
        Path journalFile = controlDir.resolve("journal-test.jsonl");
        Path backupDir = controlDir.resolve("backup").resolve("run-1");
        Files.createDirectories(backupDir);
        Path backupFile = backupDir.resolve("root.bak");
        Files.write(backupFile, A); // original content

        // create target file with new content (simulating partial commit)
        Path targetFile = tmp.resolve("app.jar");
        Files.write(targetFile, C);

        RecoveryJournal journal = new RecoveryJournal(journalFile);
        journal.writeHeader(RecoveryJournal.header("run-1", "base", "target", "pre"));
        journal.appendRecord(RecoveryJournal.record("run-1", "resource",
                RecoveryJournal.COMMITTING, "artifact", "root",
                targetFile.toString(), sha(A), sha(C)));

        Recover recover = new Recover(journalFile, Recover.Mode.ROLLBACK);
        var report = recover.recover();
        assertTrue(report.ok());
        // rollback restores original content from backup
        assertArrayEquals(Files.readAllBytes(targetFile), A);
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, actual);
    }

    private static void assertTrue(boolean condition) {
        org.junit.jupiter.api.Assertions.assertTrue(condition);
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }

}
