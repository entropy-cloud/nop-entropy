/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.config.AppConfig.varRef;

/**
 * 录制器配置（plan 2598 §8.3）。全部默认关闭——录制是显式开启的诊断能力，
 * 未开启时采集点零开销短路（{@code activeSessionCount == 0}）。
 */
@Locale("zh-CN")
public interface NopRecorderConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(NopRecorderConfigs.class);

    @Description("是否启用全栈录制（默认关闭）")
    IConfigReference<Boolean> CFG_RECORDER_ENABLED = varRef(s_loc, "nop.devtools.recorder.enabled", Boolean.class,
            false);

    @Description("单次录制的内存预算（字节）。达到 80% 发出 limit-warning，100% 自动封存并标记 truncated")
    IConfigReference<Long> CFG_RECORDER_MEMORY_BUDGET_BYTES = varRef(s_loc,
            "nop.devtools.recorder.memory-budget-bytes", Long.class, 64L * 1024 * 1024);

    @Description("停止录制时在途请求的收敛等待（毫秒），超期强制封存")
    IConfigReference<Long> CFG_RECORDER_DRAIN_TIMEOUT_MS = varRef(s_loc,
            "nop.devtools.recorder.drain-timeout-ms", Long.class, 5_000L);

    @Description("封存后会话的保留时长（毫秒），超期由定时回收释放内存")
    IConfigReference<Long> CFG_RECORDER_SEALED_RETENTION_MS = varRef(s_loc,
            "nop.devtools.recorder.sealed-retention-ms", Long.class, 30L * 60 * 1000);

    @Description("同时进行中的录制会话上限")
    IConfigReference<Integer> CFG_RECORDER_MAX_ACTIVE_SESSIONS = varRef(s_loc,
            "nop.devtools.recorder.max-active-sessions", Integer.class, 8);

    @Description("单会话保留的事件/步骤条目上限，超限丢弃最早并累计 droppedCount")
    IConfigReference<Integer> CFG_RECORDER_MAX_ENTRIES = varRef(s_loc,
            "nop.devtools.recorder.max-entries", Integer.class, 10_000);

    @Description("http-raw 入口请求体捕获模式：auto（容器能力探测）/ on（强制读取，仅可缓冲体容器）/ off")
    IConfigReference<String> CFG_HTTP_RAW_BODY_CAPTURE = varRef(s_loc,
            "nop.devtools.recorder.http-raw-body-capture", String.class, "auto");

    @Description("http-raw 请求体捕获的最大字符数，超长截断并登记 captureGap")
    IConfigReference<Integer> CFG_HTTP_RAW_BODY_MAX_CHARS = varRef(s_loc,
            "nop.devtools.recorder.http-raw-body-max-chars", Integer.class, 64 * 1024);

    @Description("bundle-zip-base64 导出的 WSS 帧预算（字节）；超限显式失败（分块通道需上游协议支持）")
    IConfigReference<Integer> CFG_EXPORT_FRAME_BUDGET_BYTES = varRef(s_loc,
            "nop.devtools.recorder.export-frame-budget-bytes", Integer.class, 4 * 1024 * 1024);

    @Description("WS detach 后录制会话的宽限期（毫秒），0 = 关闭宽限（立即中止，维持既有行为）")
    IConfigReference<Long> CFG_DETACH_GRACE_MS = varRef(s_loc,
            "nop.devtools.recorder.detach-grace-ms", Long.class, 15_000L);

    @Description("bundle 导出允许写出的根目录（fail-closed：客户端 bundleDir 归一化后必须位于该根之下，拒绝 ../与符号链接逃逸；默认相对进程 cwd 的 target/recording-bundles）")
    IConfigReference<String> CFG_RECORDER_EXPORT_ROOT_DIR = varRef(s_loc,
            "nop.devtools.recorder.export-root-dir", String.class, "target/recording-bundles");

    @Description("单会话触达账本条目上限，超限拒绝新键并累计 droppedCount（observability WI3，plan 2636）")
    IConfigReference<Integer> CFG_TOUCH_LEDGER_MAX_ENTRIES = varRef(s_loc,
            "nop.devtools.recorder.touch-ledger.max-entries", Integer.class, 10_000);
}
