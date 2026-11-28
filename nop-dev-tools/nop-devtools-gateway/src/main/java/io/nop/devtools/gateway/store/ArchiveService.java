/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_UPLOAD_TOO_LARGE;

/**
 * 归档编排面（plan 2598）：capture.upload 三 kind（screenshot/video/session）的
 * 解码 → 大小上限（M1）→ schema 校验（session）→ 脱敏终检（M2 叶子值扫描面）→
 * 存档 → 转码钩子（video/*，M4 状态入存档元数据）。frozen M0 result 形状
 * `{mediaId, url}`。
 */
public class ArchiveService {
    private final DevToolsArchiveStore store;
    private final RedactionGuard redactionGuard;
    private final MediaTranscoder transcoder;
    private final long maxUploadBytes;

    public ArchiveService(DevToolsArchiveStore store, RedactionGuard redactionGuard,
                          MediaTranscoder transcoder, long maxUploadBytes) {
        this.store = store;
        this.redactionGuard = redactionGuard;
        this.transcoder = transcoder;
        this.maxUploadBytes = maxUploadBytes;
    }

    /** params 已由 handler 按 definitions/captureUploadParams 校验。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> captureUpload(Map<String, Object> params) {
        String kind = String.valueOf(params.get("kind"));
        byte[] bytes = Base64.getDecoder().decode(String.valueOf(params.get("bytes")));
        if (bytes.length > maxUploadBytes)
            throw new NopException(ERR_DEVTOOLS_UPLOAD_TOO_LARGE)
                    .param("size", bytes.length).param("maxUploadBytes", maxUploadBytes);

        String mime = String.valueOf(params.get("mime"));
        String mediaId = String.valueOf(params.get("id"));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("type", "capture");
        metadata.put("captureKind", kind);
        metadata.put("mediaId", mediaId);
        metadata.put("mime", mime);
        Object refs = params.get("refs");
        if (refs != null)
            metadata.put("refs", refs);

        if ("session".equals(kind)) {
            // bytes = 序列化 DevSession：解码 → JSON 解析 → dev-session schema 整体校验 → 叶子值脱敏扫描
            String sessionText = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            Map<String, Object> session = JsonTool.parseMap(sessionText);
            io.nop.devtools.gateway.protocol.RpcCodec.requireValid(session,
                    io.nop.devtools.gateway.protocol.RpcCodec.DEV_SESSION, null);
            redactionGuard.checkTextSurface(session);
            metadata.put("sessionFingerprint", sessionText.length() + "-chars");
        } else {
            // screenshot / video：二进制面不扫描（M2 范围显式化）；refs 文本面扫描
            redactionGuard.checkTextSurface(refs);
        }

        // 转码钩子先于存档：状态入同一 blob 元数据（诚实标记；协议 result 保持冻结形状）
        if (mime.startsWith("video/") && transcoder != null && transcoder.available()) {
            java.nio.file.Path tmpBlob = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"),
                    "nop-devtools-transcode-tmp-" + mediaId + ".webm");
            try {
                java.nio.file.Files.write(tmpBlob, bytes);
                MediaTranscoder.Result transcodeResult = transcoder.transcodeWebmToMp4(tmpBlob, tmpBlob.getParent());
                metadata.put("transcode", Map.of(
                        "status", transcodeResult.status().name(),
                        "reason", transcodeResult.reason() == null ? "" : transcodeResult.reason()));
                java.nio.file.Files.deleteIfExists(tmpBlob);
            } catch (java.io.IOException e) {
                metadata.put("transcode", Map.of("status", "SKIPPED", "reason", "tmp-write-fail"));
            }
        }
        String ref = store.put(bytes, metadata);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mediaId", mediaId);
        result.put("url", ref);
        return result;
    }

    /** baseline.put：schema 校验由 handler 完成；返回 M0 冻结形状 `{ok:true}`。 */
    public Map<String, Object> baselinePut(VisualBaselineLibrary library, Map<String, Object> params) {
        Map<String, Object> baseline = (Map<String, Object>) params.get("baseline");
        library.put(baseline);
        return Map.of("ok", true);
    }
}
