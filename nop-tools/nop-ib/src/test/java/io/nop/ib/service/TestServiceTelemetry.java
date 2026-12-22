package io.nop.ib.service;
  
import io.nop.ib.model.IbModel;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Service-side telemetry: one record per completed job, carrying the job context
 * (jobId, queue wait, workers, coalesced) that a CLI-only run cannot provide, and
 * readable back through {@link ServiceCore#telemetry(Path, int)}.
 */
@org.junit.jupiter.api.Timeout(value = 30, unit = java.util.concurrent.TimeUnit.SECONDS)
class TestServiceTelemetry {

    private Path fixtureProject() throws Exception {
        Path repo = Files.createTempDirectory("ib-telemetry");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        model.put("modules", List.of());
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        Process p = new ProcessBuilder("git", "init", "-q").directory(repo.toFile()).start();
        p.waitFor();
        new ProcessBuilder("git", "config", "user.email", "t@t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "config", "user.name", "t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "add", "-A").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "commit", "-qm", "init").directory(repo.toFile()).start().waitFor();
        return repo;
    }

    @Test
    void completedJobWritesOneServiceRecordWithJobContext() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(2, (args, engine, root, out, err, budget) -> 0);
        BuildJob job = core.submit(repo.toString(), "compile", List.of(), false);
        core.await(job);

        Map<String, Object> telemetry = core.telemetry(repo.toRealPath(), 10);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) telemetry.get("records");
        assertEquals(1, records.size(), "exactly one record for one job");
        Map<String, Object> rec = records.get(0);
        assertEquals("service", rec.get("source"));
        assertEquals(job.id, rec.get("jobId"));
        assertEquals("compile", rec.get("cmd"));
        assertEquals(0L, ((Number) rec.get("exitCode")).longValue());
        assertEquals(Boolean.TRUE, rec.get("ok"));
        assertNotNull(rec.get("queueWaitMs"));
        assertNotNull(rec.get("totalMs"));
        assertNotNull(rec.get("workers"));
    }

    @Test
    void failedJobRecordsNonZeroExit() throws Exception {
        Path repo = fixtureProject();
        ServiceCore core = new ServiceCore(2, (args, engine, root, out, err, budget) -> 1);
        BuildJob job = core.submit(repo.toString(), "check", List.of(), false);
        core.await(job);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>)
                core.telemetry(repo.toRealPath(), 10).get("records");
        assertEquals(1, records.size());
        Map<String, Object> rec = records.get(0);
        assertEquals(1L, ((Number) rec.get("exitCode")).longValue());
        assertEquals(Boolean.FALSE, rec.get("ok"));
        assertEquals("failed", rec.get("state"));
    }

    @Test
    void summaryAggregatesAcrossJobs() throws Exception {
        Path repo = fixtureProject();
        int[] codes = {0, 0, 1};
        java.util.concurrent.atomic.AtomicInteger idx = new java.util.concurrent.atomic.AtomicInteger();
        ServiceCore core = new ServiceCore(2,
                (args, engine, root, out, err, budget) -> codes[idx.getAndIncrement() % codes.length]);
        for (int i = 0; i < 3; i++) {
            BuildJob job = core.submit(repo.toString(), "compile", List.of(), false);
            core.await(job);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>)
                core.telemetry(repo.toRealPath(), 10).get("summary");
        assertEquals(3L, ((Number) summary.get("total")).longValue());
        assertEquals(1L, ((Number) summary.get("failures")).longValue());
        assertTrue(summary.containsKey("byOutcome"));
    }
}
