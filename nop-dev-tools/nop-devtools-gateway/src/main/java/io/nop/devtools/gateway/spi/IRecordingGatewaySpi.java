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

    /** 开始录制；返回实现侧会话标识。 */
    String start(String sessionId, String ownerUserId, java.util.Map<String, Object> options);

    /** 标记（打点）。 */
    void mark(String recordingSessionId, String label, java.util.Map<String, Object> payload);

    /** 查询状态（含进度、配额、丢弃计数）。 */
    java.util.Map<String, Object> status(String recordingSessionId);

    /** 停止并收敛在途（drain），返回封存后的引用。 */
    java.util.Map<String, Object> stop(String recordingSessionId);

    /** 导出 Bundle（{@code bundle-dir-ref} 或 {@code bundle-zip-base64}）。 */
    java.util.Map<String, Object> export(String recordingSessionId, java.util.Map<String, Object> options);

    /** 中止录制并丢弃。 */
    void abort(String recordingSessionId, String reason);

    /**
     * 连接终结回调（正常 detach / 断连超宽限 / 租约超期 forceDetach）。
     * 实现侧据此中止或封存孤儿会话。
     */
    void onSessionEnded(String sessionId, String reason);
}
