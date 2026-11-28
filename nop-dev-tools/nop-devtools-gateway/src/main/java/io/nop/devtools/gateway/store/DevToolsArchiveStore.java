/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.util.Map;

/**
 * 归档存取 SPI（plan 2598）：模块内容器无关语义位（put/read/exists + 元数据附着）。
 * 引用格式 {@code archive://<id>}；对象存储 / DB 适配器归宿主集成 successor
 * （plan Deferred 显式裁定），模块内默认实现 = {@link FileSystemArchiveStore}。
 */
public interface DevToolsArchiveStore {
    /** 写入 blob（bytes + 元数据），返回 {@code archive://<id>} 引用。 */
    String put(byte[] bytes, Map<String, Object> metadata);

    /** 读取 blob；引用不存在返回 null。 */
    byte[] read(String ref);

    boolean exists(String ref);

    /** 读取 blob 元数据快照；引用不存在返回 null。 */
    Map<String, Object> readMetadata(String ref);
}
