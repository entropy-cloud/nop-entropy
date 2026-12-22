/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

/**
 * 录制器错误码（plan 2598）。
 */
@Locale("zh-CN")
public interface NopRecorderErrors {
    String ARG_RECORDING_SESSION_ID = "recordingSessionId";
    String ARG_STATE = "state";

    ErrorCode ERR_DEVTOOLS_RECORDER_DISABLED = define("nop.err.devtools.recorder.disabled",
            "全栈录制未启用（nop.devtools.recorder.enabled=false）");

    ErrorCode ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND = define("nop.err.devtools.recorder.session-not-found",
            "录制会话不存在");

    ErrorCode ERR_DEVTOOLS_RECORDER_INVALID_STATE = define("nop.err.devtools.recorder.invalid-state",
            "录制会话状态不允许该操作");

    ErrorCode ERR_DEVTOOLS_RECORDER_TOO_MANY_SESSIONS = define("nop.err.devtools.recorder.too-many-sessions",
            "并发录制会话已达上限");

    ErrorCode ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN = define(
            "nop.err.devtools.recorder.unmasked-sensitive-column",
            "导出内容含未脱敏敏感列（脱敏必须前置，禁止写出）");

    ErrorCode ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED = define(
            "nop.err.devtools.recorder.export-format-unsupported",
            "不支持的 Bundle 导出形态");

    ErrorCode ERR_DEVTOOLS_RECORDER_EXPORT_DIR_OUTSIDE_ROOT = define(
            "nop.err.devtools.recorder.export-dir-outside-root",
            "bundleDir escapes the configured export root directory (fail-closed)");

    ErrorCode ERR_DEVTOOLS_RECORDER_EXPORT_FRAME_BUDGET_EXCEEDED = define(
            "nop.err.devtools.recorder.export-frame-budget-exceeded",
            "Bundle 导出超出 WSS 帧预算（bundle-zip-base64 体积超限；分块通道需上游协议支持，禁止静默截断）");

    ErrorCode ERR_DEVTOOLS_RECORDER_PROTOCOL_UNSUPPORTED = define(
            "nop.err.devtools.recorder.protocol-unsupported",
            "该步骤协议无法在 H2 确定性回放中执行（http-raw 需真实外部环境）");

    ErrorCode ERR_DEVTOOLS_RECORDER_BUNDLE_CHECKSUM_MISMATCH = define(
            "nop.err.devtools.recorder.bundle-checksum-mismatch",
            "Bundle 校验和不匹配（文件被手工截断或损坏）");

    ErrorCode ERR_DEVTOOLS_RECORDER_MATCH_FAIL = define(
            "nop.err.devtools.recorder.match-fail",
            "回放响应/落库校验不匹配");

    ErrorCode ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING = define(
            "nop.err.devtools.recorder.replay-env-missing",
            "回放环境缺少该协议所需的引擎组件");

    ErrorCode ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_WRITE_FAIL = define(
            "nop.err.devtools.recorder.touch-ledger-write-fail",
            "touch ledger blob write failed");

    ErrorCode ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_NOT_FOUND = define(
            "nop.err.devtools.recorder.touch-ledger-not-found",
            "touch ledger blob not found for the given ledgerId");

    ErrorCode ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_PARSE_FAIL = define(
            "nop.err.devtools.recorder.touch-ledger-parse-fail",
            "touch ledger blob parse failed");

    ErrorCode ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_MERGE_ARGS_EMPTY = define(
            "nop.err.devtools.recorder.touch-ledger-merge-args-empty",
            "touch ledger merge requires at least one ledgerId");

    ErrorCode ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_INVALID_ID = define(
            "nop.err.devtools.recorder.touch-ledger-invalid-id",
            "invalid ledgerId (expected 64-char lowercase hex sha256)");

    ErrorCode ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED = define(
            "nop.err.devtools.recorder.replay-var-unresolved",
            "unresolved @var: marker in replay request (variable was not extracted)");
}
