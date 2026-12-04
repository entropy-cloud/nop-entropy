/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.spi;

/**
 * 媒体存储 SPI（plan 2598 Phase 2 窄接口）。
 *
 * <p>{@code capture.upload} 的 {@code kind="session"} 等需要归档到录制侧对象存储的上传
 * 委派给本接口；默认的截图/视频落 VFS 由网关自身 {@code DevToolsVfsStore} 承担。
 * 未装配时 {@code kind="session"} 显式返回 {@code method-not-implemented}。
 */
public interface ICaptureMediaStoreSpi {
    /** 归档一段媒体，返回实现侧引用（如对象存储 key）。 */
    String store(String sessionId, String kind, String mime, byte[] bytes,
                 java.util.Map<String, Object> refs);

    /** 按引用读取。 */
    byte[] load(String mediaRef);
}
