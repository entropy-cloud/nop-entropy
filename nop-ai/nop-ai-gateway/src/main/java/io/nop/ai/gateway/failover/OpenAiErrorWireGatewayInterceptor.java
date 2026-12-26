package io.nop.ai.gateway.failover;

import io.nop.ai.api.chat.ErrorClassification;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.error.OpenAiErrorWire;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import io.nop.gateway.model.GatewayRouteModel;

import static io.nop.ai.gateway.failover.FailoverConstants.PROP_ACTIVE;

/**
 * OpenAI error wire 的流式终止出口拦截器（plan 2671 WI3 Decision D3 流式语义二分的
 * AI 路由专属挂接机制，Major-1 裁定「failover 拦截器 onError 出口」路线）。
 *
 * <p><b>挂载契约</b>：必须在 gateway.xml 的 {@code <interceptors>} 中挂在
 * {@code nopAiAuthGatewayInterceptor} / {@code nopAiGatewayFailoverInterceptor} 之后
 * （proceedOnError 按逆序执行 → 本拦截器最先看到异常），match 限定 {@code /v1/**} AI
 * 路由；不挂载不生效（MOUNT CONTRACT）。</p>
 *
 * <p><b>语义二分（不改 AiGatewayFailoverInterceptor 既有语义）</b>：</p>
 * <ul>
 *   <li>非流式路径 / 未接管请求（failover 未置 PROP_ACTIVE）：纯观测 rethrow——错误继续
 *       传播到网关错误出口（GatewayHandler 错误映射扩展点 → OpenAI wire，真实 HTTP
 *       status），与既有 W6/W7 通道一致。</li>
 *   <li>流式路径（首字节已发出）：switchable（QUOTA/AUTH/RATE_LIMITED/TRANSIENT/OVERLOADED）
 *       与 CACHE_STATE_LOST 一律 rethrow——重试决策唯一归属缓冲层/重执行回调（B-17 契约
 *       同构）；仅 NON_TRANSIENT 族返回终止性 error chunk：wrapper=true 且 data=null 且
 *       msg = OpenAI error JSON + {@code [DONE]} 事件的复合 SSE 文本（StreamingProcessor
 *       终止元素 unwrap 语义将其作为裸 String 事件写出，后随独立 {@code data: [DONE]}，
 *       不携带 status/Retry-After——HTTP status 已不可改）。</li>
 * </ul>
 *
 * <p>分类复用 {@link ChatServiceFailoverAdapter#classifyStreamError} 与
 * {@link ChatServiceFailoverAdapter#isSwitchable}（同包访问），与 failover 拦截器 onError
 * 的二分判定完全同构；本拦截器不重复记账（metrics 归 failover 拦截器）。</p>
 */
public class OpenAiErrorWireGatewayInterceptor implements IGatewayInterceptor {

    @Override
    public ApiResponse<?> onError(Throwable exception, IGatewayContext svcCtx) {
        GatewayRouteModel route = svcCtx.getCurrentRoute();
        ApiRequest<?> request = svcCtx.getRequest();
        boolean streamingTerminal = route != null
                && route.getStreaming() != null
                && AiGatewayFailoverInterceptor.isStreamingEnabled(route, svcCtx)
                && svcCtx.isStreamingMode();
        if (!streamingTerminal || request == null || !isActive(request)) {
            // 非流式 / 未接管（auth 期失败、无路由组直通）：纯观测 rethrow（零回归）。
            throw NopException.adapt(exception);
        }
        ModelClassCandidate candidate = GatewayStreamingRetryCallback.currentCandidate(request);
        ErrorClassification classification = ChatServiceFailoverAdapter.classifyStreamError(exception, candidate);
        if (ChatServiceFailoverAdapter.isSwitchable(classification)
                || classification == ErrorClassification.CACHE_STATE_LOST) {
            // 可重试/原地重发族：决策唯一归属缓冲层/重执行回调，rethrow 保持既有重试语义。
            throw NopException.adapt(exception);
        }
        // NON_TRANSIENT 族：终止性 SSE error chunk（{"error":{...}} + [DONE] 正常收尾，
        // 不携带 status/Retry-After，D3 流式裁定）。
        String errorJson = JsonTool.serialize(
                OpenAiErrorWire.errorBody(classification, messageOf(exception)), false);
        ApiResponse<Object> terminal = new ApiResponse<>();
        terminal.setWrapper(true);
        terminal.setMsg(errorJson + "\n\ndata: [DONE]");
        return terminal;
    }

    @Override
    public ApiResponse<?> onResponse(ApiResponse<?> response, IGatewayContext svcCtx) {
        // 非流式出口 wire 转换：converter 产生的中间态错误响应（isOk=false，failover 决策
        // 已完成）→ 出口 wire 形态（biz ok + data=裸 error body + 真实 httpStatus）；成功
        // 与其他响应原样返回（零回归）。
        return OpenAiErrorWire.toWireResponse(response);
    }

    private static String messageOf(Throwable exception) {
        if (exception != null && exception.getMessage() != null && !exception.getMessage().isEmpty()) {
            return exception.getMessage();
        }
        return "Upstream stream failed";
    }

    private static boolean isActive(ApiRequest<?> request) {
        return Boolean.TRUE.equals(request.getBooleanProperty(PROP_ACTIVE));
    }
}
