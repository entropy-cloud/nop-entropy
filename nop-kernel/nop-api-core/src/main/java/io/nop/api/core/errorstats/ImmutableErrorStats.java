/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import java.util.Collections;
import java.util.Map;

/**
 * 不可变统计条目。
 */
final class ImmutableErrorStats implements ErrorStats {
    private final long count;
    private final long firstSeq;
    private final long lastSeq;
    private final long firstAt;
    private final long lastAt;
    private final Map<String, Object> lastParams;

    ImmutableErrorStats(long count, long firstSeq, long lastSeq, long firstAt, long lastAt,
                        Map<String, Object> lastParams) {
        this.count = count;
        this.firstSeq = firstSeq;
        this.lastSeq = lastSeq;
        this.firstAt = firstAt;
        this.lastAt = lastAt;
        this.lastParams = lastParams == null ? Collections.emptyMap()
                : Collections.unmodifiableMap(lastParams);
    }

    @Override
    public long getCount() {
        return count;
    }

    @Override
    public long getFirstSeq() {
        return firstSeq;
    }

    @Override
    public long getLastSeq() {
        return lastSeq;
    }

    @Override
    public long getFirstAt() {
        return firstAt;
    }

    @Override
    public long getLastAt() {
        return lastAt;
    }

    @Override
    public Map<String, Object> getLastParams() {
        return lastParams;
    }
}
