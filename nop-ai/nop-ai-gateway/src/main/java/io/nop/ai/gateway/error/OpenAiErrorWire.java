package io.nop.ai.gateway.error;

import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.ErrorClassification;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_UNKNOWN_ERROR_CLASSIFICATION;
import static io.nop.ai.gateway.error.NopAiGatewayErrors.ARG_CLASSIFICATION;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_CLIENT_ERROR_MAX;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_CLIENT_ERROR_MIN;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_FORBIDDEN;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_SERVER_ERROR_MAX;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_SERVER_ERROR_MIN;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_TOO_MANY_REQUESTS;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_UNAUTHORIZED;

/**
 * OpenAI error wire 出口映射组件（plan 2671 WI3 Decision D3）。
 *
 * <p>把规范化的 {@link ErrorClassification}（{@code ChatResponse.errorClassification /
 * retryAfterMs / httpStatus}）映射为 OpenAI error JSON（{@code {"error":{"message","type","code"}}}）
 * + HTTP status + 可选 {@code Retry-After} 头。映射表覆盖 {@code ErrorClassification} 全部
 * 7 值（owner：03-multi-user-access-design.md §五 wire 边界延伸）：</p>
 *
 * <table border="1">
 *   <tr><th>classification</th><th>default HTTP</th><th>type</th><th>code</th></tr>
 *   <tr><td>TRANSIENT</td><td>502（保留上游 5xx）</td><td>server_error</td><td>upstream_transient_error</td></tr>
 *   <tr><td>NON_TRANSIENT</td><td>400（保留上游 4xx）</td><td>invalid_request_error</td><td>invalid_request</td></tr>
 *   <tr><td>RATE_LIMITED</td><td>429</td><td>rate_limit_error</td><td>rate_limit_exceeded</td></tr>
 *   <tr><td>QUOTA_EXCEEDED</td><td>429</td><td>insufficient_quota</td><td>insufficient_quota</td></tr>
 *   <tr><td>AUTH_INVALID</td><td>401</td><td>authentication_error</td><td>invalid_api_key</td></tr>
 *   <tr><td>CACHE_STATE_LOST</td><td>503</td><td>server_error</td><td>cache_state_lost</td></tr>
 *   <tr><td>OVERLOADED</td><td>503</td><td>server_error</td><td>overloaded_error</td></tr>
 * </table>
 *
 * <p><b>fail-loud</b>：null / 未知枚举值（未来新增值未同步映射表）显式抛
 * {@code ERR_AI_GATEWAY_UNKNOWN_ERROR_CLASSIFICATION}，不静默产出空 error 体（Minimum
 * Rules #24）。出口 wire 统一形态见 {@link #toErrorResponse(ErrorClassification, Integer, String, Long)}：
 * 返回 wrapper=true 的 {@link ApiResponse}（{@code msg} = error body map，
 * {@code httpStatus} = 目标状态码，{@code headers} 携带 Retry-After），由网关错误出口
 * 按 wrapper 语义序列化为裸 error JSON。</p>
 */
public final class OpenAiErrorWire {

    /** 终止性 SSE error chunk 的 msg 起始标记（StreamingProcessor 终止元素 unwrap 条件钉子）。 */
    public static final String ERROR_JSON_PREFIX = "{\"error\":";

    private OpenAiErrorWire() {
    }

    /**
     * 构造 OpenAI error JSON body：{@code {"error":{"message","type","code"}}}。
     *
     * @throws NopException classification 为 null 或未知枚举值（fail-loud）
     */
    public static Map<String, Object> errorBody(ErrorClassification classification, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message != null && !message.isEmpty() ? message : defaultMessage(classification));
        switch (requireKnown(classification)) {
            case TRANSIENT:
                error.put("type", "server_error");
                error.put("code", "upstream_transient_error");
                break;
            case NON_TRANSIENT:
                error.put("type", "invalid_request_error");
                error.put("code", "invalid_request");
                break;
            case RATE_LIMITED:
                error.put("type", "rate_limit_error");
                error.put("code", "rate_limit_exceeded");
                break;
            case QUOTA_EXCEEDED:
                error.put("type", "insufficient_quota");
                error.put("code", "insufficient_quota");
                break;
            case AUTH_INVALID:
                error.put("type", "authentication_error");
                error.put("code", "invalid_api_key");
                break;
            case CACHE_STATE_LOST:
                error.put("type", "server_error");
                error.put("code", "cache_state_lost");
                break;
            case OVERLOADED:
                error.put("type", "server_error");
                error.put("code", "overloaded_error");
                break;
            default:
                throw unknownClassification(classification);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", error);
        return body;
    }

    /**
     * classification 的缺省 HTTP status（上游未携带状态码时的兜底；有上游状态码时保留原值）。
     */
    public static int defaultHttpStatus(ErrorClassification classification) {
        switch (requireKnown(classification)) {
            case TRANSIENT:
                return 502;
            case NON_TRANSIENT:
                return 400;
            case RATE_LIMITED:
                return HTTP_TOO_MANY_REQUESTS;
            case QUOTA_EXCEEDED:
                return HTTP_TOO_MANY_REQUESTS;
            case AUTH_INVALID:
                return HTTP_UNAUTHORIZED;
            case CACHE_STATE_LOST:
                return 503;
            case OVERLOADED:
                return 503;
            default:
                throw unknownClassification(classification);
        }
    }

    /**
     * 构造「中间态」错误响应（converter 出口，failover 决策输入）：biz status 非 0
     * （isOk()=false → failover 响应级分类/重试决策可见）、httpStatus 保留上游真实状态码、
     * {@code data} 承载 OpenAI error body map、{@code code/msg} 携带 provider 错误信息。
     * 最终 wire 形态由 {@link #toWireResponse(ApiResponse)} 在响应出口转换。
     *
     * @param httpStatus 上游原始状态码；null 或 &le;0 时用 classification 缺省状态码
     * @param retryAfterMs Retry-After 归一毫秒值；null = 不携带该头
     */
    public static ApiResponse<Object> toErrorResponse(ErrorClassification classification, Integer httpStatus,
                                                      String message, Long retryAfterMs) {
        Map<String, Object> body = errorBody(classification, message);
        ApiResponse<Object> response = new ApiResponse<>();
        // biz status 非 0 = isOk()==false：failover 响应级分类与网关错误语义可见；
        // 真实 HTTP status 单独由 httpStatus 字段承载（ wire 出口转换，见 toWireResponse）。
        response.setStatus(1);
        response.setHttpStatus(httpStatus != null && httpStatus > 0
                ? httpStatus : defaultHttpStatus(classification));
        response.setData(body);
        response.setMsg(message != null && !message.isEmpty() ? message : null);
        if (retryAfterMs != null && retryAfterMs > 0) {
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds(retryAfterMs)));
        }
        return response;
    }

    /**
     * 构造「出口 wire 形态」错误响应（GatewayHandler 错误映射扩展点 / onResponse 出口）：
     * biz status=0（isOk()=true → GatewayHttpFilter.writeNormalResponse 路径，body =
     * serialize(data) = 裸 OpenAI error JSON）+ 真实 HTTP status（httpStatus 非 0 时按原值
     * 发送）+ 可选 Retry-After 头——路由 unwrapResponse=true 下客户端收到裸
     * {@code {"error":{...}}} + 正确 status。
     */
    public static ApiResponse<Object> toWireResponse(ErrorClassification classification, Integer httpStatus,
                                                     String message, Long retryAfterMs) {
        Map<String, Object> body = errorBody(classification, message);
        int status = httpStatus != null && httpStatus > 0
                ? httpStatus : defaultHttpStatus(classification);
        ApiResponse<Object> response = ApiResponse.success(body);
        response.setHttpStatus(status);
        if (retryAfterMs != null && retryAfterMs > 0) {
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds(retryAfterMs)));
        }
        return response;
    }

    /**
     * 中间态错误响应（{@link #toErrorResponse} 产物）→ 出口 wire 形态：识别条件 =
     * isOk()==false 且 data 为含 {@code error} 键的 map；其余响应原样返回（零回归）。
     */
    public static ApiResponse<?> toWireResponse(ApiResponse<?> errorResponse) {
        if (errorResponse == null || errorResponse.isOk() || !(errorResponse.getData() instanceof Map)) {
            return errorResponse;
        }
        Object data = errorResponse.getData();
        if (!((Map<?, ?>) data).containsKey("error")) {
            return errorResponse;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) data;
        ApiResponse<Object> wire = ApiResponse.success(body);
        wire.setHttpStatus(errorResponse.getHttpStatus());
        if (errorResponse.getHeaders() != null) {
            errorResponse.getHeaders().forEach(wire::setHeader);
        }
        return wire;
    }

    /**
     * 从 {@link ChatResponse}（dialect.parseErrorResponse 产物）构造错误响应：classification
     * 缺失时按 httpStatus 启发式推导（与网关响应级分类同构），不再 fail-loud——只有映射表
     * 本身收到未知值才 fail-loud（见 {@link #errorBody}）。
     */
    public static ApiResponse<Object> toErrorResponse(ChatResponse chatError) {
        ErrorClassification classification = chatError.getErrorClassification();
        if (classification == null) {
            classification = classifyByStatus(chatError.getHttpStatus());
        }
        return toErrorResponse(classification, chatError.getHttpStatus(),
                chatError.getError(), chatError.getRetryAfterMs());
    }

    /**
     * 状态码启发式（auth/路由阶段失败的映射入口，与 AiGatewayFailoverInterceptor 响应级
     * 分类同构）：401/403 → AUTH_INVALID、429 → RATE_LIMITED、5xx → TRANSIENT、其余 →
     * NON_TRANSIENT。
     */
    public static ErrorClassification classifyByStatus(Integer status) {
        if (status == null) {
            return ErrorClassification.NON_TRANSIENT;
        }
        if (status == HTTP_TOO_MANY_REQUESTS) {
            return ErrorClassification.RATE_LIMITED;
        }
        if (status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN) {
            return ErrorClassification.AUTH_INVALID;
        }
        if (status >= HTTP_SERVER_ERROR_MIN && status < HTTP_SERVER_ERROR_MAX) {
            return ErrorClassification.TRANSIENT;
        }
        if (status >= HTTP_CLIENT_ERROR_MIN && status < HTTP_CLIENT_ERROR_MAX) {
            return ErrorClassification.NON_TRANSIENT;
        }
        return ErrorClassification.NON_TRANSIENT;
    }

    /**
     * Retry-After 头值（秒，向上取整，最小 1）：OpenAI 客户端按秒解析该头。
     */
    public static long retryAfterSeconds(long retryAfterMs) {
        long seconds = (retryAfterMs + 999) / 1000;
        return Math.max(seconds, 1L);
    }

    private static ErrorClassification requireKnown(ErrorClassification classification) {
        if (classification == null) {
            throw unknownClassification(classification);
        }
        return classification;
    }

    private static NopException unknownClassification(ErrorClassification classification) {
        return new NopException(ERR_AI_GATEWAY_UNKNOWN_ERROR_CLASSIFICATION)
                .param(ARG_CLASSIFICATION, String.valueOf(classification));
    }

    private static String defaultMessage(ErrorClassification classification) {
        if (classification == null) {
            return "Request failed without a normalized error classification";
        }
        switch (classification) {
            case TRANSIENT:
                return "Upstream server error, please retry later";
            case NON_TRANSIENT:
                return "The request was rejected as invalid";
            case RATE_LIMITED:
                return "Rate limit exceeded, please retry later";
            case QUOTA_EXCEEDED:
                return "Insufficient quota for the requested account";
            case AUTH_INVALID:
                return "Authentication failed: invalid or missing API key";
            case CACHE_STATE_LOST:
                return "Upstream cache state lost, request replay required";
            case OVERLOADED:
                return "Upstream provider is overloaded, please retry later";
            default:
                return StringHelper.EMPTY_STRING;
        }
    }
}
