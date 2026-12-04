/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.auth;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.ISecurityContext;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.exceptions.NopException;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_NO_AUTH;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PERMISSION_DENIED;

/**
 * DevTools 权限位（canonical 出处 = flux 设计文档 §9.2，plan 2594）：fail-closed——
 * checker 缺失或用户上下文缺失即拒绝（"无鉴权不开放"红线，复用 nop-xlang-debug-web
 * ReplAccessGuard 的 IUserContextExtractor + null-eval-scope ISecurityContext 承载模式）。
 *
 * <p>{@code devtools:replay-others} 在 WI1 仅随会话登记（M0 方法清单无 replay 方法族，
 * gate 对象随后续 WI 的 capture/replay 方法族落地后挂接——plan 审查 F7）。
 */
public final class DevToolsPermissions {
    public static final String DEBUG = "devtools:debug";
    public static final String INTERCEPT_WRITE = "devtools:intercept-write";
    public static final String REPLAY_OTHERS = "devtools:replay-others";

    /** 录制控制面（plan 2598 Phase 2）：record.* 方法族与 capabilities 协商的门控位。 */
    public static final String RECORD = "devtools:record";

    /** 跨用户录制（可查看/导出他人会话的录制）。 */
    public static final String RECORD_CROSS_USER = "devtools:record:cross-user";

    private DevToolsPermissions() {
    }

    /** 校验权限位集合声明（attach 时客户端声明的集合必须落在三值域内）。 */
    public static boolean isKnownPermission(String permission) {
        return DEBUG.equals(permission) || INTERCEPT_WRITE.equals(permission) || REPLAY_OTHERS.equals(permission)
                || RECORD.equals(permission) || RECORD_CROSS_USER.equals(permission);
    }

    /** 解析 attach params.permissions；未知权限位返回 null（由调用方裁决）。 */
    public static Set<String> parseDeclared(Object declared) {
        if (!(declared instanceof Collection<?> collection))
            return null;
        Set<String> permissions = new LinkedHashSet<>();
        for (Object item : collection) {
            String permission = String.valueOf(item);
            if (!isKnownPermission(permission))
                return null;
            permissions.add(permission);
        }
        return permissions.isEmpty() ? null : permissions;
    }

    /** fail-closed 权限校验：checker/userContext 缺失、或 isPermitted=false 一律拒绝。 */
    public static void requirePermission(IActionAuthChecker checker, IUserContext userContext, String permission) {
        if (checker == null || userContext == null)
            throw new NopException(ERR_DEVTOOLS_NO_AUTH);
        if (!checker.isPermitted(permission, new Context(userContext)))
            throw new NopException(ERR_DEVTOOLS_PERMISSION_DENIED)
                    .param("permission", permission);
    }

    /** ISecurityContext 以 null eval scope 承载（权限面不消费 scope，ReplAccessGuard 同款）。 */
    static final class Context implements ISecurityContext {
        private final IUserContext userContext;

        Context(IUserContext userContext) {
            this.userContext = userContext;
        }

        @Override
        public io.nop.core.lang.eval.IEvalScope getEvalScope() {
            return null;
        }

        @Override
        public IUserContext getUserContext() {
            return userContext;
        }
    }
}
