package io.nop.ai.gateway.openai;

import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.core.dialect.ILlmDialect;
import io.nop.ai.core.dialect.LlmDialectFactory;
import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.core.model.LlmModel;
import io.nop.ai.core.service.LlmConfigHelper;
import io.nop.ai.gateway.error.OpenAiErrorWire;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.core.NopAiCoreErrors;
import io.nop.core.lang.json.JsonTool;
import io.nop.gateway.conversion.IBackendMessageConverter;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_CLIENT_ERROR_MIN;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_API_STYLE;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_PROVIDER;

/**
 * AI 路由专属的 OpenAI 兼容入口 converter（plan 2671 WI3 Decision D3 / Major-1 裁定：
 * 「converter 路由包一层 wrapper」落点）。bean 命名约定
 * {@code nopBackendMessageConverter_OPENAI_ENTRY}，经 route 属性
 * {@code backendMessageConverter="OPENAI_ENTRY"} 由 RouteExecutor 解析——作用域仅限
 * 声明该 converter 的路由，既有 {@code AI_DIALECT} 路由不受影响（零回归）。
 *
 * <p><b>error 路径裁定</b>：上游非 2xx 不再走 OBS-02「converter 路由非 2xx 归一化为
 * success 直通」路径——backend 非 2xx 响应经 {@code dialect.parseErrorResponse} 恢复
 * {@link ChatResponse} 错误信息（classification / retryAfterMs / httpStatus），由
 * {@link OpenAiErrorWire} 映射为 OpenAI error wire（真实 HTTP status + error JSON +
 * 可选 Retry-After）。该响应以非 ok 形态返回，天然进入 failover 的响应级分类 / 重试
 * 决策与网关错误出口。</p>
 *
 * <p>请求方向与流式 chunk 转换委托给注入的 {@code nopBackendMessageConverter_AI_DIALECT}
 * （同一转换链，B-8 无双重转换）；per-request 动态 dialect/config/stream 解析与
 * {@code AiDialectBackendMessageConverter} 同构（properties 通道，客户端不可注入）。</p>
 */
public class OpenAiEntryBackendMessageConverter implements IBackendMessageConverter {

    private IBackendMessageConverter delegate;
    private ApiStyle frontendLlm = ApiStyle.openai;
    private ApiStyle backendLlm = ApiStyle.openai;

    public void setDelegate(IBackendMessageConverter delegate) {
        this.delegate = delegate;
    }

    public void setFrontendLlm(ApiStyle frontendLlm) {
        this.frontendLlm = frontendLlm;
    }

    public void setBackendLlm(ApiStyle backendLlm) {
        this.backendLlm = backendLlm;
    }

    @Override
    public ApiRequest<?> toBackendRequest(ApiRequest<?> request) {
        return requireDelegate().toBackendRequest(request);
    }

    @Override
    @SuppressWarnings("unchecked")
    public ApiResponse<?> toFrontendResponse(ApiResponse<?> backendResponse, ApiRequest<?> request) {
        Map<String, Object> backendData = (Map<String, Object>) backendResponse.getData();
        ILlmDialect backendDialect = LlmDialectFactory.getDialect(resolveBackendStyle(request));
        LlmModel config = resolveConfig(request);
        int status = backendResponse.getHttpStatus();
        ChatResponse chatResponse;
        if (status >= HTTP_CLIENT_ERROR_MIN) {
            // 上游非 2xx：错误规范化路径（不吞入 success 直通，D3）
            chatResponse = backendDialect.parseErrorResponse(JsonTool.serialize(backendData, false),
                    status, stringHeaders(backendResponse), config);
        } else {
            chatResponse = backendDialect.parseResponse(JsonTool.serialize(backendData, false), config);
        }
        if (!chatResponse.isSuccess()) {
            return OpenAiErrorWire.toErrorResponse(chatResponse);
        }
        ILlmDialect frontendDialect = LlmDialectFactory.getDialect(frontendLlm);
        return ApiResponse.success(frontendDialect.buildResponse(chatResponse));
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> toFrontendStreamChunk(Map<String, Object> backendDelta, ApiRequest<?> request) {
        // 流式 chunk 反向转换维持 AI_DIALECT 既有链（per-attempt dialect 由 failover 拦截器
        // onStreamElement 消费注入 converter 时已处理）。
        return requireDelegate().toFrontendStreamChunk(backendDelta, request);
    }

    private IBackendMessageConverter requireDelegate() {
        if (delegate == null) {
            throw new NopException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG,
                            "OpenAiEntryBackendMessageConverter requires an injected delegate (nopBackendMessageConverter_AI_DIALECT)");
        }
        return delegate;
    }

    /**
     * per-request backend dialect：与 {@code AiDialectBackendMessageConverter.resolveBackendStyle}
     * 同构（properties apiStyle 优先 → provider 真实 config apiStyle → bean 属性；非法值
     * fail-loud）。
     */
    protected ApiStyle resolveBackendStyle(ApiRequest<?> request) {
        String style = request != null ? request.getStringProperty(PROP_API_STYLE) : null;
        if (style == null || style.isEmpty()) {
            LlmModel config = resolveConfig(request);
            if (config.getApiStyle() != null) {
                return config.getApiStyle();
            }
            return backendLlm;
        }
        try {
            return ApiStyle.valueOf(style);
        } catch (IllegalArgumentException e) {
            throw new NopException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG, "invalid apiStyle property: " + style);
        }
    }

    /**
     * per-request 真实 config：与 {@code AiDialectBackendMessageConverter.resolveConfig} 同构
     * （provider 配置缺失 fail-loud，不静默吞）。
     */
    protected LlmModel resolveConfig(ApiRequest<?> request) {
        String provider = request != null ? request.getStringProperty(PROP_PROVIDER) : null;
        if (provider == null || provider.isEmpty()) {
            return new LlmModel();
        }
        LlmModel config = LlmConfigHelper.loadConfig(provider);
        if (config == null) {
            throw new NopException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG, "no llm config for provider: " + provider);
        }
        return config;
    }

    private static Map<String, String> stringHeaders(ApiResponse<?> response) {
        Map<String, Object> headers = response.getHeaders();
        if (headers == null || headers.isEmpty()) {
            return null;
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : headers.entrySet()) {
            result.put(entry.getKey(), entry.getValue() != null ? entry.getValue().toString() : null);
        }
        return result;
    }
}
