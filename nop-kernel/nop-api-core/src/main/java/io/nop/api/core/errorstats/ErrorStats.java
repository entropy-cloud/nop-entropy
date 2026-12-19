/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import java.util.Map;

/**
 * 错误统计条目不可变视图（observability WI11，Plan 2628；设计 §7）。
 */
public interface ErrorStats {
    long getCount();

    long getFirstSeq();

    long getLastSeq();

    long getFirstAt();

    long getLastAt();

    /** 最近一次错误参数的浅拷贝快照（不可变）。 */
    Map<String, Object> getLastParams();
}
