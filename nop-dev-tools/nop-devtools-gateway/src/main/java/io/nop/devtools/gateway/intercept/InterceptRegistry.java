/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 拦截注册表（plan 2594 Phase 3）：fetcherMatcher 注册（M0 methods.schema 的
 * fetcherMatcher 定义：url / method 等字段）。匹配语义 WI1 = url 精确等于 service 名
 * （schema url 字段），其余匹配键（method 等）随 WI2 织入层扩展。
 */
public class InterceptRegistry {
    private final Map<String, List<Map<String, Object>>> registrations = new ConcurrentHashMap<>();

    /** 幂等注册：同一 url 的相同 matcher 不重复登记。 */
    public boolean register(String url, Map<String, Object> matcher) {
        List<Map<String, Object>> matchers = registrations.computeIfAbsent(url, k -> new CopyOnWriteArrayList<>());
        for (Map<String, Object> existing : matchers) {
            if (existing.equals(matcher))
                return false;
        }
        matchers.add(matcher);
        return true;
    }

    public boolean unregisterAll(String url) {
        return registrations.remove(url) != null;
    }

    public boolean matches(String service) {
        return registrations.containsKey(service);
    }

    public int registrationCount() {
        return registrations.values().stream().mapToInt(List::size).sum();
    }
}
