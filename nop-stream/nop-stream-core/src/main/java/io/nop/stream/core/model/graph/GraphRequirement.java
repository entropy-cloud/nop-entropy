package io.nop.stream.core.model.graph;

/**
 * WI2 重开契约（graph-ir-and-builder-design.md §3.2）：GraphIR 的运行需求纯枚举——
 * 运行需求的唯一 canonical 集合。枚举值与声明顺序逐一镜像
 * {@code io.nop.stream.core.model.StreamRequirement}（全枚举一一对应由
 * {@code TestGraphRequirements} 反射钉死；IR 包纯度门禁禁止直接引用该枚举，
 * 故在本包内声明镜像值，映射关系由测试守护）。
 *
 * <p>集合语义：去重后按枚举声明顺序规范化；未知枚举名（字符串边界）与无法满足的
 * 需求组合 typed fail（校验入口见 {@code io.nop.stream.core.model.GraphIRContracts}，
 * IR 包自身保持纯数据）。部署偏好可被声明为要求，但不得从环境探测结果反向生成
 * 第二份需求语义。
 */
public enum GraphRequirement {

    STATEFUL_PROCESSING,
    KEYED_STATE_PROCESSING,

    SPLITTABLE_SOURCE,
    BUNDLE_FINALIZATION,
    STABLE_INPUT,
    TIME_SORTED_INPUT,

    STRICT_EXACTLY_ONCE,
    EFFECTIVELY_ONCE,
    AT_LEAST_ONCE,

    DURABLE_CHECKPOINT,
    INCREMENTAL_CHECKPOINT,
    UNALIGNED_CHECKPOINT,

    TWO_PHASE_COMMIT_SINK,
    STAGED_ATOMIC_COMMIT_SINK,
    OUTBOX_EPOCH_LOG_SINK,

    DISTRIBUTED_EXECUTION,
    REMOTE_STATE_SERVICE,
    RESCALABLE_STATE,

    PROTOCOL_LEVEL_METRICS,
    SAMPLED_DATA_TRACING
}
