/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 媒体转码钩子（plan 2598 Phase 2，capture 专章 §9 webm→mp4 语义位）：可选能力面——
 * 不可用/失败时调用方以 skipped/failed 标记入存档元数据（诚实标记非静默，规则 #24）。
 * 转码态只入存档元数据，不进 RPC 面（M0 captureUploadResult 冻结形状，draft review
 * B2 裁定）。
 */
public interface MediaTranscoder {
    enum Status {TRANSCODED, SKIPPED, FAILED}

    record Result(Status status, String reason, Path output) {
        public static Result skipped(String reason) {
            return new Result(Status.SKIPPED, reason, null);
        }

        public static Result failed(String reason) {
            return new Result(Status.FAILED, reason, null);
        }
    }

    /** webm → mp4；source 必须已是落盘 blob。 */
    Result transcodeWebmToMp4(Path source, Path targetDir);

    boolean available();
}
