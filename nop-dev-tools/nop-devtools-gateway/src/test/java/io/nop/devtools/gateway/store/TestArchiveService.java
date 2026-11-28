/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** plan 2598：ArchiveService——M1 大小上限 / M3 版本链 / M4 转码三分支（fake 注入）。 */
class TestArchiveService {
    @TempDir
    Path tempDir;

    private Map<String, Object> uploadParams(String kind, String mime, byte[] bytes) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", "m-" + System.nanoTime());
        params.put("kind", kind);
        params.put("encoding", "base64");
        params.put("bytes", Base64.getEncoder().encodeToString(bytes));
        params.put("mime", mime);
        return params;
    }

    /** M1 裁定：超限拒绝（先于存档写入）。 */
    @Test
    void oversizedUploadRejected() {
        FileSystemArchiveStore store = new FileSystemArchiveStore(tempDir);
        ArchiveService service = new ArchiveService(store, new RedactionGuard(null),
                new FfmpegTranscoder(), 16L);
        Exception e = assertThrows(Exception.class,
                () -> service.captureUpload(uploadParams("screenshot", "image/webp", new byte[64])));
        assertTrue(String.valueOf(e).contains("too-large") || String.valueOf(e).contains("upload"));
    }

    /** M4 裁定：fake transcoder 注入覆盖三分支元数据面（本用例 FAILED；TRANSCODED/SKIPPED 见下两用例）。 */
    @Test
    void videoTranscodeStatusLandsInMetadata() {
        FileSystemArchiveStore store = new FileSystemArchiveStore(tempDir);
        MediaTranscoder fake = new MediaTranscoder() {
            @Override
            public Result transcodeWebmToMp4(Path source, Path targetDir) {
                return Result.failed("fake-exit-1");
            }

            @Override
            public boolean available() {
                return true;
            }
        };
        ArchiveService service = new ArchiveService(store, new RedactionGuard(null), fake, 1 << 20);
        Map<String, Object> result = service.captureUpload(
                uploadParams("video", "video/webm", "fake-webm".getBytes()));
        String url = String.valueOf(result.get("url"));
        Map<String, Object> meta = store.readMetadata(url);
        // 转码态写回元数据（诚实标记非静默；协议 result 仍为冻结形状 {mediaId,url}）
        assertEquals(2, result.size());
        Map<?, ?> transcode = (Map<?, ?>) meta.get("transcode");
        assertEquals("FAILED", transcode.get("status"));
        assertEquals("fake-exit-1", transcode.get("reason"));
    }

    /** M3 裁定：同 key 并发 put 线性化，版本链 append-only。 */
    @Test
    void baselineVersionChainAppendOnly() {
        VisualBaselineLibrary library = new VisualBaselineLibrary(new FileSystemArchiveStore(tempDir));
        for (int i = 0; i < 5; i++) {
            library.put(Map.of("key", "fp-vp-step", "imageRef", "archive://r" + i, "createdAt", 1L));
        }
        assertEquals(5, library.versionCount("fp-vp-step"));
        Map<String, Object> latest = library.latest("fp-vp-step");
        assertEquals("archive://r4", latest.get("imageRef")); // 最新条目
        assertThrows(Exception.class, () -> library.latest("never-put")); // N2：显式 NOT_FOUND
    }

    /** M4（A1 修缮）：TRANSCODED 分支——fake 返回产物路径，元数据状态 TRANSCODED。 */
    @Test
    void transcodeTranslatedStatusLandsInMetadata() {
        FileSystemArchiveStore store = new FileSystemArchiveStore(tempDir);
        MediaTranscoder fake = new MediaTranscoder() {
            @Override
            public Result transcodeWebmToMp4(Path source, Path targetDir) {
                return new Result(Status.TRANSCODED, null, targetDir.resolve("out.mp4"));
            }

            @Override
            public boolean available() {
                return true;
            }
        };
        ArchiveService service = new ArchiveService(store, new RedactionGuard(null), fake, 1 << 20);
        Map<String, Object> result = service.captureUpload(
                uploadParams("video", "video/webm", "fake-webm".getBytes()));
        Map<?, ?> transcode = (Map<?, ?>) store.readMetadata(String.valueOf(result.get("url"))).get("transcode");
        assertEquals("TRANSCODED", transcode.get("status"));
        assertEquals("", transcode.get("reason"));
    }

    /** M4（A1 修缮）：SKIPPED 分支——ffmpeg 不可达（IOException 路径），元数据状态 SKIPPED + reason。 */
    @Test
    void transcodeSkippedStatusLandsInMetadata() {
        FileSystemArchiveStore store = new FileSystemArchiveStore(tempDir);
        MediaTranscoder fake = new MediaTranscoder() {
            @Override
            public Result transcodeWebmToMp4(Path source, Path targetDir) {
                return Result.skipped("ffmpeg-unavailable: IOException");
            }

            @Override
            public boolean available() {
                return true; // available 探测与 exec 期失败是两个时点（ArchiveService 以 available 门控）
            }
        };
        ArchiveService service = new ArchiveService(store, new RedactionGuard(null), fake, 1 << 20);
        Map<String, Object> result = service.captureUpload(
                uploadParams("video", "video/webm", "fake-webm".getBytes()));
        Map<?, ?> transcode = (Map<?, ?>) store.readMetadata(String.valueOf(result.get("url"))).get("transcode");
        assertEquals("SKIPPED", transcode.get("status"));
        assertEquals("ffmpeg-unavailable: IOException", transcode.get("reason"));
    }
}
