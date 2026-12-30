package io.nop.autotest.core.dbsnapshot;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2722 P1：副本生命周期三层单测（登记/显式删除/JVM shutdown hook/孤儿清扫）。
 */
public class TestAutoTestDbSnapshotCopyLifecycle {
    @TempDir
    Path tempDir;

    @AfterEach
    public void tearDown() {
        AutoTestDbSnapshotCopyLifecycle.clearForTest();
    }

    @Test
    public void testNewCopyBaseOwnershipAndUniqueness() {
        Path a = AutoTestDbSnapshotCopyLifecycle.newCopyBase(tempDir);
        Path b = AutoTestDbSnapshotCopyLifecycle.newCopyBase(tempDir);
        assertNotEquals(a, b);
        assertFalse(a.getFileName().toString().endsWith(".mv.db"), "URL base must not carry .mv.db suffix");
        String owner = AutoTestDbSnapshotCopyLifecycle.ownerOf(a.getFileName().toString());
        assertEquals(AutoTestDbSnapshotCopyLifecycle.jvmUuid() + "-"
                + AutoTestDbSnapshotCopyLifecycle.pid(), owner);
        assertNull(AutoTestDbSnapshotCopyLifecycle.ownerOf("random-file.mv.db"));
    }

    @Test
    public void testRegisterAndExplicitDeleteRemovesMvDbAndTraceDb() throws Exception {
        Path base = AutoTestDbSnapshotCopyLifecycle.newCopyBase(tempDir);
        Files.writeString(Path.of(base + ".mv.db"), "H:2,block");
        Files.writeString(Path.of(base + ".trace.db"), "trace");

        AutoTestDbSnapshotCopyLifecycle.register(base);
        assertTrue(AutoTestDbSnapshotCopyLifecycle.activeCopies().containsKey(base));
        assertTrue(AutoTestDbSnapshotCopyLifecycle.deleteCopy(base));
        assertFalse(Files.exists(Path.of(base + ".mv.db")));
        assertFalse(Files.exists(Path.of(base + ".trace.db")));
        assertFalse(AutoTestDbSnapshotCopyLifecycle.activeCopies().containsKey(base));
    }

    @Test
    public void testShutdownHookCleansRegisteredCopies() throws Exception {
        Path base = AutoTestDbSnapshotCopyLifecycle.newCopyBase(tempDir);
        Files.writeString(Path.of(base + ".mv.db"), "H:2,block");
        AutoTestDbSnapshotCopyLifecycle.register(base);
        AutoTestDbSnapshotCopyLifecycle.cleanupOnShutdown();
        assertFalse(Files.exists(Path.of(base + ".mv.db")));
        assertTrue(AutoTestDbSnapshotCopyLifecycle.activeCopies().isEmpty());
    }

    @Test
    public void testOrphanSweepByDeadPidAndUnownedAge() throws Exception {
        String deadPid = "99999999";
        String deadJvm = "a".repeat(32);
        String liveJvm = "b".repeat(32);
        String curPid = AutoTestDbSnapshotCopyLifecycle.pid();
        String curJvm = AutoTestDbSnapshotCopyLifecycle.jvmUuid();

        Path dead = tempDir.resolve(AutoTestDbSnapshotCopyLifecycle.COPY_PREFIX
                + deadJvm + "-" + deadPid + "-1111.mv.db");
        Path live = tempDir.resolve(AutoTestDbSnapshotCopyLifecycle.COPY_PREFIX
                + liveJvm + "-" + curPid + "-2222.mv.db");
        Path mine = tempDir.resolve(AutoTestDbSnapshotCopyLifecycle.COPY_PREFIX
                + curJvm + "-" + curPid + "-3333.mv.db");
        Path unownedOld = tempDir.resolve(AutoTestDbSnapshotCopyLifecycle.COPY_PREFIX
                + "legacy-file-4444.mv.db");
        Path unownedFresh = tempDir.resolve(AutoTestDbSnapshotCopyLifecycle.COPY_PREFIX
                + "recent-file-5555.mv.db");
        for (Path p : new Path[]{dead, live, mine, unownedOld, unownedFresh}) {
            Files.writeString(p, "H:2,block");
        }
        Files.setLastModifiedTime(unownedOld,
                FileTime.fromMillis(System.currentTimeMillis() - 2 * 3600_000L));
        Files.setLastModifiedTime(unownedFresh, FileTime.fromMillis(System.currentTimeMillis()));

        int removed = AutoTestDbSnapshotCopyLifecycle.sweepOrphans(tempDir, Instant.now(),
                AutoTestDbSnapshotCopyLifecycle.ORPHAN_AGE_MILLIS);
        assertEquals(2, removed, "dead-pid copy + old unowned copy removed; live-fork and recent kept");
        assertFalse(Files.exists(dead));
        assertFalse(Files.exists(unownedOld));
        assertTrue(Files.exists(live));
        assertTrue(Files.exists(mine));
        assertTrue(Files.exists(unownedFresh));
    }
}
