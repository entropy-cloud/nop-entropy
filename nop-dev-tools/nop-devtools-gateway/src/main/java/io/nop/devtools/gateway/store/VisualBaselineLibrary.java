/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import io.nop.api.core.exceptions.NopException;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_BASELINE_NOT_FOUND;

/**
 * 视觉基线版本化库（plan 2598 Phase 2，capture 专章 §8）：key
 * （schemaFingerprint+viewport+step 标识）→ append-only 版本链。**M3 裁定**：同 key
 * 并发 put 以同步块 + 原子版本自增在网关单进程内线性化（跨进程部署归宿主 successor）。
 * 版本链/版本号为模块内存档元数据，不进 RPC 面（frozen M0 形状，draft review B4 裁定）。
 * **N2 裁定**：key 从未 put 过 → 显式 ERR_DEVTOOLS_BASELINE_NOT_FOUND；
 * `baseline:null` 合法分支保留给未来"显式清空"语义，本实现不产生。
 */
public class VisualBaselineLibrary {
    private final DevToolsArchiveStore store;
    private final Map<String, List<Map<String, Object>>> versionsByKey = new ConcurrentHashMap<>();
    private final Map<String, Object> chainLocks = new ConcurrentHashMap<>();
    private final AtomicLong putSequence = new AtomicLong();
    private final Supplier<Long> clock;

    public VisualBaselineLibrary(DevToolsArchiveStore store) {
        this(store, System::currentTimeMillis);
    }

    public VisualBaselineLibrary(DevToolsArchiveStore store, Supplier<Long> clock) {
        this.store = store;
        this.clock = clock;
    }

    /** put：schema 校验由 handler 完成；此处追加版本并落元数据 blob。返回网关侧版本号。 */
    public long put(Map<String, Object> baseline) {
        String key = String.valueOf(baseline.get("key"));
        Object lock = chainLocks.computeIfAbsent(key, k -> new Object());
        long version;
        Map<String, Object> entry = new LinkedHashMap<>(baseline);
        String ref;
        synchronized (lock) {
            version = putSequence.incrementAndGet();
            entry.put("gatewayVersion", version);
            entry.put("recordedAt", clock.get());
            List<Map<String, Object>> versions = versionsByKey.computeIfAbsent(key, k -> new ArrayList<>());
            versions.add(entry);
            ref = store.put(io.nop.core.lang.json.JsonTool.stringify(entry).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    Map.of("type", "visual-baseline", "key", key, "gatewayVersion", version));
            entry.put("storedRef", ref);
        }
        return version;
    }

    /** get：最新版本条目；key 从未 put 过 → 显式 NOT_FOUND（N2 裁定）。 */
    public Map<String, Object> latest(String key) {
        Object lock = chainLocks.get(key);
        if (lock == null)
            throw new NopException(ERR_DEVTOOLS_BASELINE_NOT_FOUND).param("key", key);
        synchronized (lock) {
            List<Map<String, Object>> versions = versionsByKey.get(key);
            if (versions == null || versions.isEmpty())
                throw new NopException(ERR_DEVTOOLS_BASELINE_NOT_FOUND).param("key", key);
            return versions.get(versions.size() - 1);
        }
    }

    public int versionCount(String key) {
        List<Map<String, Object>> versions = versionsByKey.get(key);
        return versions == null ? 0 : versions.size();
    }
}
