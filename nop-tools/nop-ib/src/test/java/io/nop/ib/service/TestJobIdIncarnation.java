package io.nop.ib.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IB-FIX-5 guard (2026-12-06): job ids must not recycle silently across service restarts.
 *
 * <p>Why this exists: {@code seq} is an in-memory counter that resets to 0 on every restart
 * (the production service log records 132 restarts). With ids of the form {@code job-<n>}, a
 * client still polling an old id after a restart received whatever the new incarnation had
 * allocated to that number — observed live as a poller for {@code job-3} getting a job whose
 * logPath was rooted in a different project. Ids now carry a per-process incarnation segment:
 * {@code job-<incarnation36>-<n>}.
 *
 * <p>The same change forces {@code ServiceCore.seqOf} to read the <em>last</em> segment; if it
 * kept parsing everything after {@code "job-"}, every id would throw and the lane tie-break
 * would silently degrade to {@code Long.MAX_VALUE}, destroying queue order. Both properties
 * are pinned here.
 */
class TestJobIdIncarnation {

    @Test
    void idsCarryIncarnationAndMonotonicSeq(@TempDir Path dir) {
        JobRegistry registry = new JobRegistry();
        BuildJob a = registry.create(dir.toString(), "check", dir, List.of(), false);
        BuildJob b = registry.create(dir.toString(), "check", dir, List.of(), false);

        assertTrue(a.id.startsWith("job-"), "id keeps the documented prefix: " + a.id);
        // job-<incarnation>-<seq> => exactly two dashes after the "job" token
        // "job-" + incarnation + "-" + seq. Exactly two dashes: the one inside the "job-"
        // prefix and the one separating incarnation from seq. (First written as 3 — wrong;
        // the guard caught it, which is the point of asserting the shape at all.)
        assertEquals(2, a.id.chars().filter(c -> c == '-').count(),
                "id must be job-<incarnation>-<seq>, got " + a.id);
        // Stronger than a dash count: the middle segment is the incarnation, the last is the seq.
        String[] parts = a.id.split("-");
        assertEquals(3, parts.length, "id splits into job / incarnation / seq: " + a.id);
        assertEquals("job", parts[0], "prefix unchanged");
        assertTrue(parts[1].matches("[0-9a-z]+"), "incarnation is base36: " + parts[1]);
        assertEquals("1", parts[2], "seq starts at 1 within an incarnation");
        assertNotEquals(a.id, b.id, "sequential ids differ");
        assertTrue(b.id.compareTo(a.id) > 0, "seq increases within one incarnation");
    }

    @Test
    void seqOfReadsTheLastSegmentForBothShapes() {
        // legacy shape (pre-fix, may still exist in a persisted log or a test fixture)
        long legacy = ServiceCore.seqOf(buildJobWithId("job-7"));
        assertEquals(7L, legacy, "legacy job-<n> still orders correctly");

        // new shape
        long modern = ServiceCore.seqOf(buildJobWithId("job-m9x2kq-42"));
        assertEquals(42L, modern, "job-<incarnation>-<seq> reads the LAST segment");

        // unparseable id degrades, but only then
        assertEquals(Long.MAX_VALUE, ServiceCore.seqOf(buildJobWithId("job-weird")));
    }

    private static BuildJob buildJobWithId(String id) {
        BuildJob job = new BuildJob(id, "/tmp/p", "check", Path.of("/tmp/p"), null, false);
        return job;
    }
}
