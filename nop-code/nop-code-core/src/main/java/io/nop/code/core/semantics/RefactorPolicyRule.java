package io.nop.code.core.semantics;

import java.util.List;

/**
 * refactorPolicy 规则：改动传播面 + 禁改面 + 重定向动作。
 * 本 DSL 基座只承载声明与查询（影响面清单/禁改 glob/重定向动作）；
 * rename 传播与 forbiddenEdit 路由的执行属 N10.4。
 */
public record RefactorPolicyRule(String id, List<RenameRule> renames,
                                 List<ForbiddenEditRule> forbiddenEdits) {

    public record RenameRule(String target, String propagate) {
    }

    public record ForbiddenEditRule(String pathGlob, String action, String hint) {
    }
}
