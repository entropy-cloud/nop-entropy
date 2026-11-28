/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ffmpeg 默认转码实现（plan 2598 Phase 2，M4 裁定：真实 ProcessBuilder 路径仅在
 * ffmpeg 可达时断言转码产物，不可达时 skipped——两种环境判别性均成立；测试的
 * success/failed/skipped 三分支由 fake transcoder 注入覆盖）。
 */
public class FfmpegTranscoder implements MediaTranscoder {
    static final Logger LOG = LoggerFactory.getLogger(FfmpegTranscoder.class);

    private final String ffmpegBinary;
    private final long timeoutSeconds;

    public FfmpegTranscoder() {
        this("ffmpeg", 60);
    }

    public FfmpegTranscoder(String ffmpegBinary, long timeoutSeconds) {
        this.ffmpegBinary = ffmpegBinary;
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public boolean available() {
        try {
            Process probe = new ProcessBuilder(ffmpegBinary, "-version")
                    .redirectErrorStream(true).start();
            boolean finished = probe.waitFor(5, TimeUnit.SECONDS);
            probe.destroyForcibly();
            return finished && probe.exitValue() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Result transcodeWebmToMp4(Path source, Path targetDir) {
        Path target = targetDir.resolve(source.getFileName().toString().replaceAll("\\.webm$", "") + ".mp4");
        try {
            Files.createDirectories(targetDir);
            Process process = new ProcessBuilder(ffmpegBinary, "-y", "-i", source.toString(),
                    "-c:v", "libx264", "-preset", "fast", target.toString())
                    .redirectErrorStream(true).start();
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return Result.failed("transcode-timeout-" + timeoutSeconds + "s");
            }
            if (process.exitValue() != 0 || !Files.exists(target))
                return Result.failed("ffmpeg-exit-" + process.exitValue());
            LOG.debug("nop.devtools.gateway.transcode-ok: {}", target);
            return new Result(Status.TRANSCODED, null, target);
        } catch (IOException e) {
            LOG.debug("nop.devtools.gateway.ffmpeg-unavailable", e);
            return Result.skipped("ffmpeg-unavailable: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failed("interrupted");
        }
    }
}
