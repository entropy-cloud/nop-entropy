package io.nop.ai.gateway.error;

import io.nop.ai.api.chat.ErrorClassification;
import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.gateway.failover.OpenAiStreamFallbackErrorWire;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.error.IGatewayErrorResponseMapper;
import io.nop.gateway.impl.GatewayHandler;
import io.nop.gateway.model.GatewayRouteModel;

/**
 * OpenAI error wire 的网关错误出口映射器（plan 2671 WI3 Decision D3 第三类出口：auth 拒绝
 * 与路由阶段失败）。实现 nop-gateway 最小错误响应映射扩展点
 * {@link IGatewayErrorResponseMapper}；bean 命名约定
 * {@code nopGatewayErrorResponseMapper_<routeId>}（见 {@link GatewayHandler#ERROR_RESPONSE_MAPPER_BEAN_PREFIX}），
 * 仅挂接了对应 bean 的 AI 路由生效——未声明的路由保持平台错误 wire（零回归）。
 *
 * <p>映射规则：defaultResponse（auth 拒绝响应或 ErrorMessageManager 平台错误 wire）的
 * HTTP status → {@link OpenAiErrorWire#classifyByStatus} 分类 → OpenAI error JSON body，
 * status 保留（缺失时按分类缺省）。auth 拒绝不区分「key 不存在 / key 无效」（防枚举，
 * 03-multi-user-access-design.md §3.6——统一 401 wire + 统一文案）。</p>
 */
public class OpenAiGatewayErrorResponseMapper implements IGatewayErrorResponseMapper {

    @Override
    public ApiResponse<?> mapErrorResponse(GatewayRouteModel route, Throwable error,
                                           ApiResponse<?> defaultResponse, IGatewayContext context) {
        // 流式首字节前 fallback 出口（plan 2671 WI3 D3 第三 seam）：流式模式下经
        // GatewayHttpFilter fallback 出口到达的错误 = 首字节前失败 → 同非流式 wire 形态
        // （真实 status + error body + Retry-After）。缺省（GatewayHandler 错误出口、
        // 非流式路径）维持既有映射，字节不变。
        if (context != null && context.isStreamingMode()) {
            return OpenAiStreamFallbackErrorWire.mapPreFirstByteError(error, context);
        }
        // plan 2675 WI7 D2：配额预检专用码分支（不经 ErrorClassification/status 启发式，
        // 同 2673 预检形态）——429 + insufficient_quota/insufficient_quota 固定 wire。
        if (isInsufficientQuotaWire(error)) {
            return OpenAiErrorWire.toWireResponse(ErrorClassification.QUOTA_EXCEEDED,
                    io.nop.ai.gateway.failover.FailoverConstants.HTTP_TOO_MANY_REQUESTS,
                    quotaMessage(defaultResponse, error), null);
        }
        int status = defaultResponse != null ? defaultResponse.getHttpStatus() : 0;
        if (status <= 0) {
            status = extractHttpStatus(error);
        }
        ErrorClassification classification = OpenAiErrorWire.classifyByStatus(status > 0 ? status : null);
        String message = null;
        if (defaultResponse != null && defaultResponse.getMsg() != null) {
            message = defaultResponse.getMsg();
        } else if (error != null && error.getMessage() != null) {
            message = error.getMessage();
        }
        // 出口 wire 形态（biz ok + data=裸 error body + 真实 httpStatus）：mapper 输出
        // 直接进入 GatewayHttpFilter 写出路径（exceptionally 恢复后无 onResponse 阶段）。
        return OpenAiErrorWire.toWireResponse(classification, status > 0 ? status : null, message, null);
    }

    /**
     * plan 2675 WI7 D2：cause 链上是否携带配额预检专用错误码
     * {@code nop.err.ai.gateway.quota-exceeded}。public static：流式首字节前 fallback
     * 出口（OpenAiStreamFallbackErrorWire）复用同一判定。
     */
    public static boolean isQuotaExceeded(Throwable error) {
        return isInsufficientQuotaWire(error);
    }

    /**
     * plan 2685 C4：insufficient-quota wire 判定扩两码（语义命名裁定）——
     * {@code nop.err.ai.gateway.quota-exceeded}（token 配额闸，plan 2675）与
     * {@code nop.err.ai.gateway.credit-exceeded}（钱包信用闸，plan 2685）同出
     * {@code 429 + type/code=insufficient_quota} wire（设计 D4 同 wire 形态裁定）。
     * public static：流式首字节前 fallback 出口（OpenAiStreamFallbackErrorWire）复用
     * 同一判定（零额外改动）。
     */
    public static boolean isInsufficientQuotaWire(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof NopException) {
                String code = ((NopException) cause).getCode();
                if (NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode().equals(code)
                        || NopAiGatewayErrors.ERR_AI_GATEWAY_CREDIT_EXCEEDED.getErrorCode().equals(code)) {
                    return true;
                }
            }
            cause = cause.getCause() == cause ? null : cause.getCause();
        }
        return false;
    }

    private static String quotaMessage(ApiResponse<?> defaultResponse, Throwable error) {
        if (defaultResponse != null && defaultResponse.getMsg() != null) {
            return defaultResponse.getMsg();
        }
        if (error != null && error.getMessage() != null && !error.getMessage().isEmpty()) {
            return error.getMessage();
        }
        return null;
    }

    /**
     * 从异常 cause 链解包 {@code NopException} 的 {@code httpStatus} 参数（InvokeProcessor
     * 上游 429/5xx 异常通道携带原始状态码）。public：流式首字节前 fallback 出口映射
     * （failover 包 OpenAiStreamFallbackErrorWire）复用同一解包语义。
     */
    public static int extractHttpStatus(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof NopException) {
                NopException ex = (NopException) cause;
                if (ex.getStatus() > 0) {
                    // plan 2673 WI5：多用户 403 预检经 ErrorCode.define(403,...) 携带建议
                    // httpStatus（IException.getStatus()，03-design §3.2 跨层状态码契约）——
                    // 直出真实 status，不经 ErrorClassification。
                    return ex.getStatus();
                }
                Object status = ex.getParam(NopAiCoreErrors.ARG_HTTP_STATUS);
                if (status instanceof Number && ((Number) status).intValue() > 0) {
                    return ((Number) status).intValue();
                }
            }
            cause = cause.getCause() == cause ? null : cause.getCause();
        }
        return 0;
    }
}
