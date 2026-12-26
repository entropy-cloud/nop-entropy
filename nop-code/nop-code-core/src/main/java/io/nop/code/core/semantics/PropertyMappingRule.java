package io.nop.code.core.semantics;

import java.util.List;

/**
 * propertyMapping 规则（accessor 命名约定 → 逻辑属性归一）。
 * {@code excludes} 命中的访问器不参与归一，保持独立符号。
 */
public record PropertyMappingRule(String id, String language,
                                  List<AccessorRule> accessors,
                                  List<ExcludeRule> excludes) {

    public record AccessorRule(String pattern, String propStyle, String kind, String appliesTo) {
    }

    public record ExcludeRule(String pattern, String owner) {
    }
}
