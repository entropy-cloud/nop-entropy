package io.nop.devtools.recorder.lineage;

import java.util.List;
import java.util.Map;

/**
 * 导出期离线血缘变量化求解器（plan 2598 §6.2 三步算法）。
 */
public interface IRecordingLineageResolver {
    /**
     * @param steps 按因果拓扑排序的步骤
     * @param metaProvider 实体元数据适配器（可为 null，退化为纯启发式）
     */
    LineageResult resolve(List<RecordedStep> steps, LineageEntityMetaProvider metaProvider);
}
