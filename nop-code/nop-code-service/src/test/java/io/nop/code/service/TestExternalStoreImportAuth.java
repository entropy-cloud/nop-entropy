package io.nop.code.service;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.annotations.core.OptionalBoolean;
import io.nop.api.core.auth.IUserContext;
import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.beans.ApiResponse;
import io.nop.auth.api.AuthApiErrors;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.GraphQLEngine;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI16 导入 mutation 的 admin 鉴权证明（plan 2641 Phase 4）：
 * {@code @Auth(roles="admin")} → GraphQLActionAuthChecker → isUserInAnyRole。
 */
@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE,
        enableActionAuth = OptionalBoolean.TRUE)
public class TestExternalStoreImportAuth extends TestExternalStoreImportSupport {

    /**
     * 平台真正的 IActionAuthChecker 实现在 nop-auth-service（不在本模块测试 classpath）；
     * 注册最小 checker 以启用 GraphQLActionAuthChecker 的 @Auth 判定链
     * （角色判定在 checker 之前由 isUserInAnyRole 完成，checker 只承接 permission 面）。
     */
    @BeforeEach
    public void installActionAuthChecker() {
        IActionAuthChecker checker = (permission, context) -> true;
        if (graphQLEngine instanceof GraphQLEngine engine)
            engine.setActionAuthChecker(checker);
    }

    @AfterEach
    public void clearUserContext() {
        IUserContext.set(null);
    }

    private void setUserContext(String userId, String... roles) {
        IUserContext.set(userContext(userId, roles));
    }

    private ApiResponse<?> importViaRpc(String indexId) {
        Map<String, Object> args = new HashMap<>();
        args.put("indexId", indexId);
        args.put("jsonPath", samplePath("external-graph.json"));
        return rpc(GraphQLOperationType.mutation, "NopCodeIndex__importExternalStore", args);
    }

    @Test
    public void testAdminCanImport() {
        String indexId = newIndex("auth-admin");
        setUserContext("admin-user", "admin");
        ApiResponse<?> response = importViaRpc(indexId);
        assertTrue(response.isOk(), "admin should pass: " + response);
        assertEquals(3, externalRowsOf(indexId).size());
    }

    @Test
    public void testNonAdminDenied() {
        String indexId = newIndex("auth-user");
        setUserContext("regular-user", "user");
        ApiResponse<?> response = importViaRpc(indexId);
        assertEquals(AuthApiErrors.ERR_AUTH_NO_PERMISSION.getErrorCode(), response.getCode(),
                "non-admin must be denied: " + response);
        assertTrue(externalRowsOf(indexId).isEmpty(), "denied import writes nothing");
    }
}
