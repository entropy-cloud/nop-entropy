/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * W3C Trace Context 形状的本地 ID 生成器：traceId 为 16 字节 hex（32 字符），
 * spanId 为 8 字节 hex（16 字符）。SecureRandom 无锁共享，并发下生成唯一 ID。
 * 仅供门面 no-op 后备路径使用（跨进程传播归 WI3/WI2 的标准协议）。
 */
public final class TraceIds {
    private static final SecureRandom RANDOM = new SecureRandom();

    private TraceIds() {
    }

    public static String newTraceId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static String newSpanId() {
        byte[] bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
