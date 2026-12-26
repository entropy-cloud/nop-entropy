package io.nop.ai.gateway.failover;

import io.nop.ai.api.chat.ErrorClassification;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.beans.ApiResponse;
import io.nop.ai.gateway.error.OpenAiErrorWire;
import io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper;
import io.nop.gateway.core.context.IGatewayContext;

import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_TOO_MANY_REQUESTS;

/**
 * 流式「首字节前」失败的 OpenAI error wire 映射（plan 2671 WI3 Decision D3 流式语义二分
 * 的第三处最小 nop-gateway seam AI 侧实现，coordinator 裁定 lead 2026-12-24）。
 *
 * <p>流式路由在<b>任何元素转发下游之前</b>失败（connect-refuse 等，重试预算耗尽后经
 * {@link OpenAiErrorWireGatewayInterceptor} rethrow 传播到 GatewayHttpFilter 流式错误
 * fallback 出口）→ 与非流式出口同形态：真实 HTTP status + OpenAI error JSON body +
 * {@code Retry-After} 头（{@link OpenAiErrorWire#toWireResponse}）。首字节后失败不经本
 * 映射（status 已不可改，由终止性 SSE error chunk 承载）。</p>
 *
 * <p>分类复用 {@link ChatServiceFailoverAdapter#classifyStreamError}（候选来自请求
 * properties，与重执行回调同一 {@link GatewayStreamingRetryCallback#currentCandidate}）；
 * status 优先保留异常携带的上游真实状态码，缺失时按分类缺省；switchable（可重试）分类
 * 且上游未携带 Retry-After 时携带缺省退避建议 {@link #DEFAULT_RETRY_AFTER_MS}（1s 保守值），
 * 不可重试分类不携带该头。</p>
 */
public final class OpenAiStreamFallbackErrorWire {

    /**
     * 可重试分类缺省退避建议（毫秒）：connect-refuse 等传输级失败上游无 Retry-After 头，
     * 按秒粒度保守建议 1s（经 {@link OpenAiErrorWire#retryAfterSeconds} 归一）。
     */
    public static final long DEFAULT_RETRY_AFTER_MS = 1000L;

    private OpenAiStreamFallbackErrorWire() {
    }

    /**
     * @param error   首字节前流式失败异常（经缓冲层/重执行回调重试预算耗尽后的终态错误）
     * @param context 网关上下文（候选信息读自请求 properties）
     * @return 出口 wire 形态响应（biz ok + data=裸 error body + httpStatus + Retry-After）
     */
    public static ApiResponse<?> mapPreFirstByteError(Throwable error, IGatewayContext context) {
        // plan 2675 WI7 D2：配额预检专用码分支（不经 ErrorClassification 启发式，同 mapper
        // 非流式出口）——429 + insufficient_quota/insufficient_quota 固定 wire。
        if (OpenAiGatewayErrorResponseMapper.isInsufficientQuotaWire(error)) {
            return OpenAiErrorWire.toWireResponse(ErrorClassification.QUOTA_EXCEEDED,
                    HTTP_TOO_MANY_REQUESTS,
                    error != null && error.getMessage() != null && !error.getMessage().isEmpty()
                            ? error.getMessage() : null,
                    null);
        }
        io.nop.api.core.beans.ApiRequest<?> request =
                context != null ? context.getRequest() : null;
        ModelClassCandidate candidate = GatewayStreamingRetryCallback.currentCandidate(request);
        ErrorClassification classification =
                ChatServiceFailoverAdapter.classifyStreamError(error, candidate);
        int status = OpenAiGatewayErrorResponseMapper.extractHttpStatus(error);
        if (status <= 0) {
            status = OpenAiErrorWire.defaultHttpStatus(classification);
        }
        String message = error != null && error.getMessage() != null
                && !error.getMessage().isEmpty() ? error.getMessage() : null;
        Long retryAfterMs =
                ChatServiceFailoverAdapter.isSwitchable(classification) ? DEFAULT_RETRY_AFTER_MS : null;
        return OpenAiErrorWire.toWireResponse(classification, status, message, retryAfterMs);
    }
}
