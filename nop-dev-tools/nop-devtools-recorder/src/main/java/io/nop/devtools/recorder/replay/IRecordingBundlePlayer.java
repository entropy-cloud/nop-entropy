package io.nop.devtools.recorder.replay;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Mode 2 纯后端 H2 确定性回放器（plan 2598 Phase 4 / 设计 §7.4）。
 */
public interface IRecordingBundlePlayer {
    /**
     * @param bundleDir 导出的 Recording Bundle 目录
     * @return 回放结果；任何步骤失败或校验不匹配都抛出显式错误（不静默跳过）
     */
    ReplayResult replay(File bundleDir);
}
