package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonOut;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Self-contained {@link ServeCommand} tests using {@code @TempDir} (DF-13b / TEST-11).
 */
class TestServeCommand {

    private IbEngine fixture(Path repo) throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new LinkedHashMap<>());
        model.put("modules", List.of());
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));
        return new IbEngine(repo);
    }

    @Test
    void testHandleStatusUnknownAndShutdown(@TempDir Path repo) throws Exception {
        IbEngine engine = fixture(repo);
        var status = ServeCommand.handle(engine,
                "{\"id\":1,\"cmd\":\"status\",\"args\":[]}", System.err);
        assertEquals(1, ((Number) status.get("id")).intValue());
        assertEquals(0, ((Number) status.get("exit")).intValue());

        var unknown = ServeCommand.handle(engine, "{\"id\":2,\"cmd\":\"frobnicate\"}", System.err);
        assertEquals("error", unknown.get("event"));

        var shutdown = ServeCommand.handle(engine, "{\"id\":3,\"cmd\":\"shutdown\"}", System.err);
        assertEquals("shutdown", shutdown.get("event"));
    }

    @Test
    void testStdioJsonlLoopHandlesMultipleLinesAndShutdown(@TempDir Path repo) throws Exception {
        IbEngine engine = fixture(repo);
        String input = "not-json\n{\"id\":10,\"cmd\":\"status\",\"args\":[]}\n{\"id\":11,\"cmd\":\"shutdown\"}\n";
        InputStream origIn = System.in;
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            int code = ServeCommand.serve(engine,
                    new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                    new PrintStream(errBuf, true, StandardCharsets.UTF_8));
            assertEquals(0, code);
        } finally {
            System.setIn(origIn);
        }
        String out = outBuf.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("\"event\":\"hello\""), out);
        assertTrue(out.contains("\"unparseable request line\""), out);
        assertTrue(out.contains("\"id\":10"), out);
        assertTrue(out.contains("\"event\":\"shutdown\""), out);
    }
}
