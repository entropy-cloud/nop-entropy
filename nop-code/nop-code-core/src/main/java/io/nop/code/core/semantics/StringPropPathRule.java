package io.nop.code.core.semantics;

import java.util.List;

/**
 * stringPropPath 规则：哪些字面量上下文是对属性符号的引用。
 * 每个 context 至少声明 {@code fileGlob} / {@code call} 之一（fail-closed）。
 */
public record StringPropPathRule(String id, List<PropPathContext> contexts) {

    public record PropPathContext(String fileGlob, String call, Integer argIndex,
                                  String pattern, String role) {
    }
}
