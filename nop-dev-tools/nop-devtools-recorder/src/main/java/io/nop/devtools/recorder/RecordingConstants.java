/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import java.util.Set;

/**
 * 录制常量（plan 2598 Phase 3）。属性槽键约定与 Phase 1 计划中的 {@code ApiConstants.ATTR_RECORDING_CONTEXT}
 * 保持同值；Phase 1 落地后可统一切换到 api-core 常量。
 */
public final class RecordingConstants {
    private RecordingConstants() {
    }

    /** IContext 属性槽键：录制上下文。 */
    public static final String ATTR_RECORDING_CONTEXT = "nop.devtools.recording";

    /** 请求头：客户端声称的录制会话 id（防伪造：必须存在于 manager 且归属匹配）。 */
    public static final String HEADER_RECORDING_SESSION = "nop-record-session";

    /** 请求头：前端交互级因果键（FT1.1：一次交互引发的多个并发请求的聚合键）。 */
    public static final String HEADER_INTERACTION_ID = "nop-interaction-id";

    /** 响应头：入口序回写。 */
    public static final String HEADER_NOP_ID = "nop-id";

    /** 响应头：完成序回写。 */
    public static final String HEADER_NOP_SERVER_SEQ = "nop-server-seq";
    /** R2.2（plan 2716）：客户端会话内单调序（浏览器录制头）；服务端消费点 RecordingHttpServerFilter。 */
    public static final String HEADER_CLIENT_SEQ = "nop-client-seq";

    /** 会话 metadata 键：允许跨用户录制（网关 attach 时已核验 devtools:record:cross-user 才会置位）。 */
    public static final String META_ALLOW_CROSS_USER = "allowCrossUser";

    /** 采集点永不写出的敏感请求头。 */
    public static final Set<String> SENSITIVE_HEADERS = Set.of(
            "authorization", "cookie", "x-access-token", "set-cookie");
}
