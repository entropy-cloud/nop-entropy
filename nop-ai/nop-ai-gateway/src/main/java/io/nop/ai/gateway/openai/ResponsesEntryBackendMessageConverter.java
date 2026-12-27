package io.nop.ai.gateway.openai;

import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.exceptions.NopException;

import static io.nop.ai.gateway.failover.FailoverConstants.PROP_API_STYLE;

/**
 * /v1/responses OpenAI Responses API 入口 converter（plan 2690，design 05 D2/D3）。
 * bean 命名约定 {@code nopBackendMessageConverter_RESPONSES_ENTRY}，经 route 属性
 * {@code backendMessageConverter="RESPONSES_ENTRY"} 由 RouteExecutor 解析——
 * 扩展点为平台既有机制，零平台代码。
 *
 * <p><b>R1 组合裁定（design 05 D3）</b>：仅承诺 backend apiStyle=responses 近透传
 * （frontend parseRequestBody → ChatRequest → backend buildBody 均在
 * {@code AiDialectBackendMessageConverter} 既有链内，本 wrapper 仅承担上游非 2xx
 * 错误规范化出口，形态与 {@link OpenAiEntryBackendMessageConverter} 同构）。
 * backend 非 responses 时 {@code toBackendRequest} 显式抛
 * {@link NopAiGatewayErrors#ERR_AI_GATEWAY_RESPONSES_BACKEND_UNSUPPORTED}（400 error
 * wire 经既有 mapper 出口），不做静默降级转译——转译正确性未承诺前，静默转译即
 * 静默丢语义（typed items / reasoning / 事件形态）；fail-loud 不做成可配置开关
 * （未承诺能力不提供 opt-in 幻觉）。
 */
public class ResponsesEntryBackendMessageConverter extends OpenAiEntryBackendMessageConverter {

    public ResponsesEntryBackendMessageConverter() {
        setFrontendLlm(ApiStyle.responses);
    }

    @Override
    public ApiRequest<?> toBackendRequest(ApiRequest<?> request) {
        // per-request backend style 解析与父类同构（properties apiStyle 优先 → provider
        // 真实 config → bean 属性）；R1 组合守卫在委托转换前显式 fail-loud。
        ApiStyle backend = resolveBackendStyle(request);
        if (backend != ApiStyle.responses) {
            String style = request != null ? request.getStringProperty(PROP_API_STYLE) : null;
            throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_RESPONSES_BACKEND_UNSUPPORTED)
                    .param(NopAiGatewayErrors.ARG_API_STYLE,
                            style != null && !style.isEmpty() ? style : backend.name());
        }
        return super.toBackendRequest(request);
    }
}
