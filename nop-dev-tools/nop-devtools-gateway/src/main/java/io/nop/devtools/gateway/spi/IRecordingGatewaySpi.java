/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.spi;

/**
 * 录制控制面 SPI（plan 2598 Phase 2 窄接口，零 ORM / 零 DB）。
 *
 * <p>{@code nop-devtools-gateway} 只持有本接口，不依赖录制实现；默认实现位于
 * {@code nop-devtools-recorder} 模块，经 IoC 注入。未装配时网关对 {@code record.*}
 * 方法族显式返回 {@code nop.err.devtools.method-not-implemented}——禁止静默成功。
 *
 * <p>网关只做协议搬运与权限校验，会话状态机、配额、事务感知采集全部在实现侧。
 */
public interface IRecordingGatewaySpi {
    /** 能力标识；{@code session.attach} 的 capabilities 协商据此回显。 */
    String CAPABILITY_RECORDING_V1 = "recording.v1";

    /**
     * record.start options 键：发起者持有 {@code devtools:record:cross-user} 权限位时由
     * 网关置位（P2 triage F-05）；实现侧据此放行跨用户归属写入。与 recorder 侧
     * {@code RecordingConstants.META_ALLOW_CROSS_USER} 同名（实现经 options 透传为
     * 会话 metadata）。
     */
    String OPTION_ALLOW_CROSS_USER = "allowCrossUser";

    /** 开始录制；返回实现侧会话标识。 */
    String start(String sessionId, String ownerUserId, java.util.Map<String, Object> options);

    /** 标记（打点）。 */
    void mark(String recordingSessionId, String label, java.util.Map<String, Object> payload);

    /** 查询状态（含进度、配额、丢弃计数）。 */
    java.util.Map<String, Object> status(String recordingSessionId);

    /** 停止并收敛在途（drain），返回封存后的引用。 */
    java.util.Map<String, Object> stop(String recordingSessionId);

    /**
     * FT4.4（plan 2606，协议 v1.1 record.resume）：断连宽限内的录制恢复——
     * GRACE → ACTIVE（条目连续）。非 GRACE 会话显式失败。
     */
    java.util.Map<String, Object> resume(String recordingSessionId, String gatewaySessionId);

    /** 导出 Bundle（{@code bundle-dir-ref} 或 {@code bundle-zip-base64}）。 */
    java.util.Map<String, Object> export(String recordingSessionId, java.util.Map<String, Object> options);

    /** 中止录制并丢弃。 */
    void abort(String recordingSessionId, String reason);

    /**
     * FT4.2/FT4.3（plan 2606）：前端录制条目批量上行合并（capture.upload kind=session，
     * bytes = base64(JSON entries 数组)）。实现侧按发起 WS 会话解析其活跃录制会话
     * （会话绑定关系由 start() 建立），条目统一分配会话内单调 serverSeq 并标记
     * {@code source=frontend}；配额/预算约束与后端条目同构。
     *
     * @param gatewaySessionId 发起上行的 DevTools WS 会话 id
     * @return {acceptedCount, lastServerSeq}
     */
    java.util.Map<String, Object> appendClientEntries(String gatewaySessionId, String ownerUserId,
                                                      java.util.List<java.util.Map<String, Object>> entries);

    /**
     * 连接终结回调（正常 detach / 断连超宽限 / 租约超期 forceDetach）。
     * 实现侧据此中止或封存孤儿会话。
     */
    void onSessionEnded(String sessionId, String reason);
}
