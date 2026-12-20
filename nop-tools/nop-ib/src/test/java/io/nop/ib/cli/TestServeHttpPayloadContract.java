package io.nop.ib.cli;

import io.nop.ib.service.BuildJob;

import io.nop.ib.service.ServiceCore;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2646 Phase 4 / audit F-part3-01 consumer pin: {@code ServeHttp.jobSnapshot}
 * parses the CLI's NDJSON stdout via {@code JsonIn.silentParseSequence} and the
 * /v1/job payload contract is — one JSON document → object, multiple documents
 * → array of objects, unparseable → the raw string (single value collapsed, list
 * kept when several). {@code [nop-ib]} progress lines never become payload
 * documents.
 */
@SuppressWarnings("unchecked")
class TestServeHttpPayloadContract {

    @Test
    void multiDocumentPayloadBecomesArrayOfObjects() throws Exception {
        BuildJob job = finishedJob();
        job.payload = "[nop-ib] log: /x/y.log\n{\"ok\":true,\"exit\":0}\n{\"ok\":true,\"exit\":1}\n";

        Map<String, Object> snap = ServeHttp.jobSnapshot(job);
        List<Map<String, Object>> payload = (List<Map<String, Object>>) snap.get("payload");
        assertEquals(2, payload.size(),
                "multi-line NDJSON payload must surface as an array of objects");
        assertEquals(0, payload.get(0).get("exit"));
        assertEquals(1, payload.get(1).get("exit"));
        for (Map<String, Object> doc : payload)
            assertTrue(!doc.containsKey("[nop-ib] log: /x/y.log"),
                    "progress lines must be dropped before the sequence parse");
    }

    @Test
    void singleDocumentPayloadStaysAnObject() throws Exception {
        BuildJob job = finishedJob();
        job.payload = "{\"ok\":true}\n";

        Map<String, Object> snap = ServeHttp.jobSnapshot(job);
        Map<String, Object> payload = (Map<String, Object>) snap.get("payload");
        assertEquals(Boolean.TRUE, payload.get("ok"),
                "a single NDJSON document must surface as the object itself, not a 1-list");
    }

    @Test
    void unparseablePayloadFallsBackToRawString() throws Exception {
        BuildJob job = finishedJob();
        String raw = "half-written {output";
        job.payload = raw;

        Map<String, Object> snap = ServeHttp.jobSnapshot(job);
        assertEquals(raw, snap.get("payload"),
                "malformed output must degrade to the raw string, never an exception");
    }

    @Test
    void newlineInsideJsonStringDoesNotSplitDocuments() throws Exception {
        BuildJob job = finishedJob();
        job.payload = "{\"a\":\"x\\ny\"} {\"b\":2}\n";

        Map<String, Object> snap = ServeHttp.jobSnapshot(job);
        List<Map<String, Object>> payload = (List<Map<String, Object>>) snap.get("payload");
        assertEquals(2, payload.size(),
                "escaped newlines are string content, not document separators");
        assertEquals("x\ny", payload.get(0).get("a"));
    }

    @Test
    void nullPayloadIsNotOverwritten() throws Exception {
        BuildJob job = finishedJob();
        job.payload = null;

        Map<String, Object> snap = ServeHttp.jobSnapshot(job);
        assertInstanceOf(Map.class, snap);
        assertTrue(!snap.containsKey("payload"),
                "no payload must stay absent from the snapshot");
    }

    private BuildJob finishedJob() throws Exception {
        Path root = Files.createTempDirectory("ib-snap");
        Files.createDirectories(root.resolve(".nop-ib"));
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        ServiceCore core = new ServiceCore(4,
                (args, engine, r, out, err, budget) -> 0);
        BuildJob job = core.submit(root.toString(), "status", List.of(), false);
        core.await(job);
        return job;
    }
}
