package io.nop.ai.gateway.error;

import io.nop.ai.gateway.failover.OpenAiStreamFallbackErrorWire;
import io.nop.api.core.exceptions.NopException;
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.context.IGatewayContext;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_TOKEN_INVALID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * plan 2675 WI7 D2（429 wire 机制钉死，评审 Major-5）：配额预检专用码
 * {@code nop.err.ai.gateway.quota-exceeded} 的两个 mapper 出口分支——
 * 非流式出口与流式首字节前 fallback 出口均不经 ErrorClassification/status 启发式，
 * 直出 {@code 429 + type=insufficient_quota + code=insufficient_quota}（E-2.7 断言形态）。
 */
public class TestQuotaErrorWirePlan2675 {

    private static NopException quotaError() {
        return new NopException(ERR_AI_GATEWAY_QUOTA_EXCEEDED);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> errorOf(Object wire) {
        io.nop.api.core.beans.ApiResponse<?> response = (io.nop.api.core.beans.ApiResponse<?>) wire;
        return (Map<String, Object>) ((Map<?, ?>) response.getData()).get("error");
    }

    @Test
    void nonStreamMapper_quotaCode_dedicatedBranch_bypassesClassification() {
        io.nop.api.core.beans.ApiResponse<?> wire = new OpenAiGatewayErrorResponseMapper()
                .mapErrorResponse(null, quotaError(), null, null);
        assertEquals(429, wire.getHttpStatus());
        Map<String, Object> error = errorOf(wire);
        assertEquals("insufficient_quota", error.get("type"));
        assertEquals("insufficient_quota", error.get("code"));
    }

    @Test
    void streamFallbackPreFirstByte_quotaCode_dedicatedBranch() {
        // 流式首字节前形态（E-2.7 断言形态）：配额拒绝发生在流式首字节前 → 同非流式 wire
        GatewayContextImpl ctx = new GatewayContextImpl();
        ctx.setStreamingMode(true);
        io.nop.api.core.beans.ApiResponse<?> wire =
                OpenAiStreamFallbackErrorWire.mapPreFirstByteError(quotaError(), ctx);
        assertEquals(429, wire.getHttpStatus(), "流式首字节前配额拒绝 → 真实 HTTP status wire");
        Map<String, Object> error = errorOf(wire);
        assertEquals("insufficient_quota", error.get("type"));
        assertEquals("insufficient_quota", error.get("code"));
    }

    @Test
    void isQuotaExceeded_detectsInCauseChain_onlyDedicatedCode() {
        assertTrue(OpenAiGatewayErrorResponseMapper.isQuotaExceeded(
                new RuntimeException("wrap", quotaError())));
        assertFalse(OpenAiGatewayErrorResponseMapper.isQuotaExceeded(
                new NopException(ERR_AI_GATEWAY_TOKEN_INVALID)),
                "其他专用码（401 token-invalid）不走配额分支");
        assertFalse(OpenAiGatewayErrorResponseMapper.isQuotaExceeded(new RuntimeException("plain")));
    }

    @Test
    void nonStreamMapper_statusHeuristic429_staysRateLimited_notQuota() {
        // 防混淆钉子：上游 429（RATE_LIMITED 启发式）不经配额专用分支——wire type 仍为
        // rate_limit_error（上游 429 半行语义维持 2674 裁定，不与本地配额 429 混同）
        io.nop.api.core.beans.ApiResponse<?> upstream429 = io.nop.api.core.beans.ApiResponse.buildSuccess(null);
        upstream429.setHttpStatus(429);
        io.nop.api.core.beans.ApiResponse<?> wire = new OpenAiGatewayErrorResponseMapper()
                .mapErrorResponse(null, new RuntimeException("upstream"), upstream429, null);
        assertEquals(429, wire.getHttpStatus());
        Map<String, Object> error = errorOf(wire);
        assertNotNull(error);
        assertEquals("rate_limit_error", error.get("type"),
                "无配额专用码时维持既有 classifyByStatus 启发式（RATE_LIMITED）");
    }
}
