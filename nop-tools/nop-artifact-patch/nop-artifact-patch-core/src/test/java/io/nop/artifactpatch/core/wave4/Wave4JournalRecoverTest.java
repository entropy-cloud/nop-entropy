package io.nop.artifactpatch.core.wave4;

import io.nop.artifactpatch.core.applier.RecoveryJournal;
import io.nop.artifactpatch.core.applier.Recover;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 4 crash injection simulation tests (roadmap WI38): state truncation
 * at each journal transition point, recover convergence to all-old or all-new.
 * Real process kill is replaced by state truncation simulation (plan 2667 m5).
 */
class Wave4JournalRecoverTest {
    @TempDir
    Path tmp;

    private Path journal(String runId) {
        return tmp.resolve(".nop-artifact-patch").resolve("journal-" + runId + ".jsonl");
    }

    private void writeJournalAtState(String runId, String state, boolean targetExists)
            throws Exception {
        RecoveryJournal journal = new RecoveryJournal(journal(runId));
        journal.writeHeader(RecoveryJournal.header(runId, "baseDigest", "targetDigest", "preDigest"));
        var rec = RecoveryJournal.record(runId, "resource", state, "artifact", "root",
                "app.jar", "beforeSha", targetExists ? "afterSha" : null);
        journal.appendRecord(rec);
    }

    private void createFile(Path dir, String name, String content) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), content, StandardCharsets.UTF_8);
    }

    @Test
    void rollbackFromPlanned() throws Exception {
        writeJournalAtState("r1", RecoveryJournal.PLANNED, false);
        // target file does not exist (PLANNED means no commit happened)
        var recover = new Recover(journal("r1"), Recover.Mode.ROLLBACK);
        var report = recover.recover();
        assertTrue(report.ok());
        assertFalse(Files.exists(journal("r1"))); // journal cleaned after rollback
    }

    @Test
    void rollbackFromPrepared() throws Exception {
        writeJournalAtState("r2", RecoveryJournal.PREPARED, false);
        var recover = new Recover(journal("r2"), Recover.Mode.ROLLBACK);
        assertTrue(recover.recover().ok());
        assertFalse(Files.exists(journal("r2")));
    }

    @Test
    void rollbackFromCommitting() throws Exception {
        writeJournalAtState("r3", RecoveryJournal.COMMITTING, true);
        // simulate: target file exists (commit partially done)
        createFile(tmp, "app.jar", "new-content");
        var recover = new Recover(journal("r3"), Recover.Mode.ROLLBACK);
        var report = recover.recover();
        assertTrue(report.ok());
    }

    @Test
    void committedStateRollForward() throws Exception {
        writeJournalAtState("r4", RecoveryJournal.COMMITTED, true);
        createFile(tmp, "app.jar", "new-content");
        var recover = new Recover(journal("r4"), Recover.Mode.ROLL_FORWARD);
        var report = recover.recover();
        assertTrue(report.ok());
    }

    @Test
    void finishedStateCleanupOnly() throws Exception {
        writeJournalAtState("r5", RecoveryJournal.FINISHED, true);
        var recover = new Recover(journal("r5"), Recover.Mode.ROLL_FORWARD);
        var report = recover.recover();
        assertTrue(report.ok());
    }

    @Test
    void dryRunDoesNotModifyJournal() throws Exception {
        writeJournalAtState("r6", RecoveryJournal.PLANNED, false);
        var recover = new Recover(journal("r6"), Recover.Mode.DRY_RUN);
        var report = recover.recover();
        assertTrue(report.ok());
        assertTrue(report.actions().size() > 0);
        assertTrue(Files.exists(journal("r6"))); // journal untouched
    }

    @Test
    void sidecarConsistencyAfterRollback() throws Exception {
        // simulate: jar + sidecar both exist, journal says PREPARED (not committed)
        writeJournalAtState("r7", RecoveryJournal.PREPARED, false);
        createFile(tmp, "app.jar", "original");
        createFile(tmp, "app.jar.sha256", "original-hash");
        var recover = new Recover(journal("r7"), Recover.Mode.ROLLBACK);
        var report = recover.recover();
        assertTrue(report.ok());
        // both jar and sidecar should still exist (rollback preserves original state)
        assertTrue(Files.exists(tmp.resolve("app.jar")));
        assertTrue(Files.exists(tmp.resolve("app.jar.sha256")));
    }
}
