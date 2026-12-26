package io.nop.ib.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2619 Phase 1: the payload mirror was already bounded, but the line
 * assembly was not — one unterminated huge line OOM'd the service. The cap must
 * bound the buffer while the job log still receives a (marked) line.
 */
class TestLineTee {

    @TempDir
    Path dir;

    @Test
    void hugeSingleLineIsCappedButStillLogged() throws Exception {
        Path logFile = dir.resolve("job.log");
        JobLog log = new JobLog(logFile);
        ByteArrayOutputStream mirror = new ByteArrayOutputStream();
        ServiceCore.LineTee tee =
                new ServiceCore.LineTee(mirror, log, "[out] ", 1024 * 1024, null);
        byte[] huge = new byte[ServiceCore.LineTee.MAX_LINE_BYTES * 10];
        Arrays.fill(huge, (byte) 'x');

        tee.write(huge, 0, huge.length);

        assertTrue(tee.bufferedLineBytes() <= ServiceCore.LineTee.MAX_LINE_BYTES,
                "line buffer must be capped, was " + tee.bufferedLineBytes());
        assertEquals(huge.length, mirror.size(),
                "the payload mirror keeps its own bounded contract");

        tee.write('\n');
        log.close();
        String text = Files.readString(logFile, StandardCharsets.UTF_8);
        assertTrue(text.startsWith("[out] "), text.substring(0, 20));
        assertTrue(text.contains("line truncated"), "truncation must be visible in the job log");
    }

    @Test
    void nextLineIsIntactAfterATruncatedLine() throws Exception {
        Path logFile = dir.resolve("job.log");
        JobLog log = new JobLog(logFile);
        ServiceCore.LineTee tee =
                new ServiceCore.LineTee(new ByteArrayOutputStream(), log, "[err] ", 1024, null);
        byte[] huge = new byte[ServiceCore.LineTee.MAX_LINE_BYTES * 3];
        Arrays.fill(huge, (byte) 'y');
        tee.write(huge, 0, huge.length);
        tee.write('\n');
        tee.write("next line\n".getBytes(StandardCharsets.UTF_8));
        log.close();
        String text = Files.readString(logFile, StandardCharsets.UTF_8);
        assertTrue(text.contains("next line"), "a truncated line must not swallow the next one");
    }
}
