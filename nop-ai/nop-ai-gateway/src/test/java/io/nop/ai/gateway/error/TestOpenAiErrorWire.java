package io.nop.ai.gateway.error;

import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.ErrorClassification;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenAI error wire 映射表钉子测试（plan 2671 WI3 Phase 1）：ErrorClassification 全部
 * 7 值 × status/type/code/Retry-After 输出断言 + fail-loud（null 分类显式异常，Minimum
 * Rules #24；未知枚举值与 null 走同一 fail-loud 通道）。
 */
class TestOpenAiErrorWire {

    private static void assertBody(ApiResponse<?> response, int status, String type, String code) {
        assertEquals(status, response.getHttpStatus());
        Object data = response.getData();
        assertTrue(data instanceof Map, "error body map expected in data: " + data);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) data;
        Object errorObj = body.get("error");
        assertTrue(errorObj instanceof Map, "nested error object expected: " + body);
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) errorObj;
        assertEquals(type, error.get("type"));
        assertEquals(code, error.get("code"));
        assertNotNull(error.get("message"));
    }

    @Test
    void transientMapsTo502ServerError() {
        assertBody(OpenAiErrorWire.toErrorResponse(ErrorClassification.TRANSIENT, null,
                "upstream down", null), 502, "server_error", "upstream_transient_error");
    }

    @Test
    void nonTransientMapsTo400InvalidRequest() {
        assertBody(OpenAiErrorWire.toErrorResponse(ErrorClassification.NON_TRANSIENT, null,
                "bad request", null), 400, "invalid_request_error", "invalid_request");
    }

    @Test
    void rateLimitedMustMapTo429WithRetryAfter() {
        ApiResponse<?> response = OpenAiErrorWire.toErrorResponse(ErrorClassification.RATE_LIMITED,
                null, "slow down", 1500L);
        // RATE_LIMITED 默认可达（429 启发式），必须有正确 429 映射（WI3 硬要求）
        assertBody(response, 429, "rate_limit_error", "rate_limit_exceeded");
        assertEquals("2", response.getHeaders().get("Retry-After"));
    }

    @Test
    void quotaExceededMapsTo429InsufficientQuota() {
        assertBody(OpenAiErrorWire.toErrorResponse(ErrorClassification.QUOTA_EXCEEDED, null,
                "quota exhausted", null), 429, "insufficient_quota", "insufficient_quota");
    }

    @Test
    void authInvalidMapsTo401() {
        assertBody(OpenAiErrorWire.toErrorResponse(ErrorClassification.AUTH_INVALID, null,
                null, null), 401, "authentication_error", "invalid_api_key");
    }

    @Test
    void cacheStateLostMapsTo503() {
        assertBody(OpenAiErrorWire.toErrorResponse(ErrorClassification.CACHE_STATE_LOST, null,
                null, null), 503, "server_error", "cache_state_lost");
    }

    @Test
    void overloadedMapsTo503() {
        assertBody(OpenAiErrorWire.toErrorResponse(ErrorClassification.OVERLOADED, null,
                null, null), 503, "server_error", "overloaded_error");
    }

    @Test
    void upstreamStatusIsPreservedWhenPresent() {
        ApiResponse<?> response = OpenAiErrorWire.toErrorResponse(ErrorClassification.TRANSIENT,
                503, "upstream unavailable", null);
        assertEquals(503, response.getHttpStatus());
    }

    @Test
    void nullClassificationFailsLoud() {
        // 不静默产出空 error 体：null 分类显式异常（Minimum Rules #24；未知枚举值同通道）
        NopException e = assertThrows(NopException.class,
                () -> OpenAiErrorWire.errorBody(null, "any"));
        assertEquals("nop.err.ai.gateway.unknown-error-classification", e.getErrorCode());
    }

    @Test
    void chatResponseWithoutClassificationDerivesFromStatus() {
        ChatResponse chatError = ChatResponse.error(null, 401, "invalid_api_key", "bad key", null);
        ApiResponse<?> response = OpenAiErrorWire.toErrorResponse(chatError);
        assertBody(response, 401, "authentication_error", "invalid_api_key");
    }

    @Test
    void retryAfterSecondsRoundsUpWithMinOne() {
        assertEquals(1L, OpenAiErrorWire.retryAfterSeconds(1L));
        assertEquals(2L, OpenAiErrorWire.retryAfterSeconds(1500L));
        assertEquals(3L, OpenAiErrorWire.retryAfterSeconds(2001L));
    }

    @Test
    void classifyByStatusHeuristic() {
        assertEquals(ErrorClassification.AUTH_INVALID, OpenAiErrorWire.classifyByStatus(401));
        assertEquals(ErrorClassification.AUTH_INVALID, OpenAiErrorWire.classifyByStatus(403));
        assertEquals(ErrorClassification.RATE_LIMITED, OpenAiErrorWire.classifyByStatus(429));
        assertEquals(ErrorClassification.TRANSIENT, OpenAiErrorWire.classifyByStatus(502));
        assertEquals(ErrorClassification.NON_TRANSIENT, OpenAiErrorWire.classifyByStatus(418));
        assertEquals(ErrorClassification.NON_TRANSIENT, OpenAiErrorWire.classifyByStatus(null));
    }
}
