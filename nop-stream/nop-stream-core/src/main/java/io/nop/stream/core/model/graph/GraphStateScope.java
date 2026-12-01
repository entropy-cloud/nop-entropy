package io.nop.stream.core.model.graph;

/**
 * WI2 重开契约：durable state 的归属类别（graph-ir-and-builder-design.md §3.2——
 * CEP、窗口、join、用户 keyed/operator state、source enumerator/reader 位点与
 * sink participant 持久状态统一由 states[] 表达）。scope 是状态声明上的稳定类别轴
 * （与 kind 的 VALUE/LIST/MAP/REDUCING 状态类型轴正交）。
 */
public enum GraphStateScope {

    /** 用户 keyed state（keyBy 后按键分区）。 */
    KEYED,

    /** 算子本地 operator state。 */
    OPERATOR,

    /** source enumerator 位点（split 发现/分配状态）。 */
    ENUMERATOR,

    /** source reader 消费位点（split 级 offset）。 */
    READER,

    /** sink 参与方提交状态（2PC/staged/outbox 的 pending/committed 边界）。 */
    PARTICIPANT
}
