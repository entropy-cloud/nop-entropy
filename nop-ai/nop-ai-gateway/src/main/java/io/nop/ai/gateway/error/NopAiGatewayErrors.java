package io.nop.ai.gateway.error;

import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

/**
 * OpenAI 兼容入口（plan 2671 WI3）专用错误码段：{@code nop.err.ai.gateway.*}。
 * 错误消息一律英文；经 {@code NopException} 携带（fail-loud 通道，Minimum Rules #24）。
 */
public interface NopAiGatewayErrors {
    String ARG_CLASSIFICATION = "classification";
    String ARG_MSG = "msg";
    String ARG_PATH = "path";

    /**
     * OpenAI error wire 出口收到未知/缺失的 {@link io.nop.ai.api.chat.ErrorClassification}：
     * fail-loud（不静默产出空 error 体，Minimum Rules #24）。
     */
    ErrorCode ERR_AI_GATEWAY_UNKNOWN_ERROR_CLASSIFICATION = define("nop.err.ai.gateway.unknown-error-classification",
            "OpenAI error wire requires a known ErrorClassification but got: {classification}", ARG_CLASSIFICATION);

    /**
     * /v1/models 聚合的 model-class 配置文件存在但加载结果不是 ModelClassConfig（路径配错，
     * 例如指向了非 model-class 模型）：解析失败路径显式失败（Minimum Rules #24）。
     */
    ErrorCode ERR_AI_GATEWAY_MODEL_CLASS_CONFIG_INVALID = define("nop.err.ai.gateway.model-class-config-invalid",
            "Model-class config path does not point to a model-class model: {path}", ARG_PATH);

    /**
     * plan 2672 WI4：虚拟 key / JWT 身份解析失败统一码（防枚举：不区分「token 不存在 /
     * 无效 / 停用 / 过期」，对外同形态同文案）。建议 httpStatus = 401，AiAuthGatewayInterceptor
     * 经 nopGatewayErrorResponseMapper_<routeId> 扩展点统一转 AUTH_INVALID error wire。
     */
    ErrorCode ERR_AI_GATEWAY_TOKEN_INVALID = define(401, "nop.err.ai.gateway.token-invalid",
            "API key is invalid or expired");

    /**
     * JWT 形态 token 校验失败（签名 / iss / aud / exp / claims 缺失）：
     * fail-closed 401（plan 2672 WI4 Phase 2，03-design §3.3）。
     */
    ErrorCode ERR_AI_GATEWAY_JWT_INVALID = define(401, "nop.err.ai.gateway.jwt-invalid",
            "API key is invalid or expired");

    /**
     * JWKS 端点不可达 / kid 持续未命中：fail-closed 401，不降级放行（plan 2672 WI4 Phase 2）。
     */
    ErrorCode ERR_AI_GATEWAY_JWKS_UNAVAILABLE = define(401, "nop.err.ai.gateway.jwks-unavailable",
            "API key is invalid or expired");

    /**
     * JWT resolver 部署配置缺失（issuer / jwks-uri 未配置）：fail-closed 401，
     * 绝不降级放行（plan 2672 WI4 Phase 2）。
     */
    ErrorCode ERR_AI_GATEWAY_JWT_CONFIG_MISSING = define(401, "nop.err.ai.gateway.jwt-config-missing",
            "API key is invalid or expired");
}
