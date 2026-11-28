/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import io.nop.api.core.exceptions.NopException;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_REDACTION_BLOCKED;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID;

/**
 * 脱敏终检（plan 2598 Phase 1，M6 验收"漏配规则被拦截的负向用例"；capture 专章 §6
 * 语义）：**M2 裁定——扫描对象 = 载荷解析后的字符串叶子值递归遍历**（非 JSON 序列化
 * 全文：转义态会使明文 regex 漏配/误配）；二进制（image/video bytes）不在扫描范围
 * （范围显式化，plan/design 记录）。命中即拒绝 ERR_DEVTOOLS_REDACTION_BLOCKED，
 * 错误 param 携带命中规则名。规则集配置化，模块内置默认集非空（规则 #24：无静默空跑）。
 */
public class RedactionGuard {
    public static final List<String> DEFAULT_PATTERNS = List.of(
            "(?i)password\\s*=\\s*[^\\s;]+",
            "(?i)(password|passwd|secret|token)\"?\\s*[:=]\\s*\"?[^\"]+",
            "(?i)authorization:\\s*bearer\\s+\\S+",
            "\\b\\d{15,19}\\b" // 银行卡/长号段粗滤
    );

    private final List<NamedPattern> patterns;

    public RedactionGuard(List<String> patternSources) {
        if (patternSources == null || patternSources.isEmpty())
            patternSources = DEFAULT_PATTERNS; // 内置默认集：无静默空跑
        this.patterns = compileAll(patternSources);
    }

    private static List<NamedPattern> compileAll(List<String> sources) {
        List<NamedPattern> compiled = new ArrayList<>();
        for (String source : sources) {
            try {
                compiled.add(NamedPattern.of(source, Pattern.compile(source)));
            } catch (PatternSyntaxException e) {
                throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID)
                        .param("detail", "invalid redaction pattern: " + source);
            }
        }
        return compiled;
    }

    /** 命中即拒绝：抛 ERR_DEVTOOLS_REDACTION_BLOCKED（param: matchedRule）。 */
    public void checkTextSurface(Object payload) {
        String matched = firstMatch(payload, 0, new java.util.IdentityHashMap<>());
        if (matched != null)
            throw new NopException(ERR_DEVTOOLS_REDACTION_BLOCKED).param("matchedRule", matched);
    }

    private String firstMatch(Object node, int depth, java.util.IdentityHashMap<Object, Boolean> seen) {
        if (node == null || depth > 32 || seen.put(node, Boolean.TRUE) != null)
            return null;
        if (node instanceof String text) {
            for (NamedPattern named : patterns) {
                if (named.pattern().matcher(text).find())
                    return named.name();
            }
            return null;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                // 键名同为文本面（如 password/token 键名本身即敏感信号）
                if (entry.getKey() instanceof String key) {
                    for (NamedPattern named : patterns) {
                        if (named.pattern().matcher(key).find())
                            return named.name();
                    }
                }
                String hit = firstMatch(entry.getValue(), depth + 1, seen);
                if (hit != null)
                    return hit;
            }
        } else if (node instanceof Collection<?> coll) {
            for (Object value : coll) {
                String hit = firstMatch(value, depth + 1, seen);
                if (hit != null)
                    return hit;
            }
        }
        return null;
    }

    private record NamedPattern(String name, Pattern pattern) {
        static NamedPattern of(String source, Pattern pattern) {
            String name = source.length() <= 40 ? source : source.substring(0, 40) + "…";
            return new NamedPattern(name, pattern);
        }
    }
}
