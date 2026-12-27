package io.nop.ai.gateway.error;

import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

/**
 * OpenAI 兼容入口（plan 2671 WI3）专用错误码段：{@code nop.err.ai.gateway.*}。
 * 错误消息一律英文；经 {@code NopException} 携带（fail-loud 通道，Minimum Rules #24）。
 */
public interface NopAiGatewayErrors {
    String ARG_CLASSIFICATION = "classification";
    String ARG_API_STYLE = "apiStyle";
    String ARG_MSG = "msg";
    String ARG_PATH = "path";
    String ARG_USER_ID = "userId";
    String ARG_MODEL_CLASS = "modelClass";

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

    /**
     * plan 2673 WI5：多用户模式下用户在 nop_ai_user_account 无任何绑定行 →
     * fail-closed 403 拒绝（03-design §3.1.1：多用户无绑定 = 撤销授权，不回退平台默认）。
     * 预检快路径抛出（attempt 循环前，non-switchable，不经 ErrorClassification），
     * 经 nopGatewayErrorResponseMapper_<routeId> 出口直出 OpenAI error wire。
     */
    ErrorCode ERR_AI_GATEWAY_USER_NO_BINDING = define(403, "nop.err.ai.gateway.user-no-binding",
            "No backend account binding for user: {userId}", ARG_USER_ID);

    /**
     * plan 2673 WI5：用户有绑定行但全部停用 → 一律拒绝不回退（03-design §3.2：
     * 回退会越权到未授权后端）。预检快路径 403，形态同 user-no-binding。
     */
    ErrorCode ERR_AI_GATEWAY_USER_BINDING_DISABLED = define(403, "nop.err.ai.gateway.user-binding-disabled",
            "All backend account bindings are disabled for user: {userId}", ARG_USER_ID);

    /**
     * plan 2673 WI5：entitlement 过滤后候选为空 → 403 拒绝不静默放行（03-design §3.2）。
     * 预检快路径抛出（attempt 循环前，non-switchable）。
     */
    ErrorCode ERR_AI_GATEWAY_ENTITLEMENT_EMPTY = define(403, "nop.err.ai.gateway.entitlement-empty",
            "No authorized backend candidates for user: {userId}, model class: {modelClass}",
            ARG_USER_ID, ARG_MODEL_CLASS);

    /**
     * plan 2673 WI5：外部发证接口适配器 fail-closed（超时 / 非 2xx / 坏 JSON /
     * 响应缺 accountKey）→ 拒绝，不降级放行（03-design §3.2）。
     */
    ErrorCode ERR_AI_GATEWAY_CREDENTIAL_SERVICE_FAILED = define(403, "nop.err.ai.gateway.credential-service-failed",
            "Credential service rejected or failed for user {userId}: {msg}", ARG_USER_ID, ARG_MSG);

    /**
     * plan 2675 WI7 D2：虚拟 key 配额超限（quotaLimit 非空且窗口累计用量 &ge; limit）→
     * 配额预检快路径拒绝（attempt 循环前，non-switchable，不经 ErrorClassification）。
     * 专用码钉死 429 wire：OpenAiGatewayErrorResponseMapper 为本码产出
     * {@code type=insufficient_quota, code=insufficient_quota}（E-2.7 补测断言即此形态）。
     */
    ErrorCode ERR_AI_GATEWAY_QUOTA_EXCEEDED = define(429, "nop.err.ai.gateway.quota-exceeded",
            "Insufficient quota for this API key: window usage reached the configured limit");

    /**
     * plan 2685 C4（D4 双闸）：钱包闸预检拒绝（creditUsed + 预估 credit &gt; creditLimit，
     * day/month 任一周期超限）→ 与 quota-exceeded 同款 429 wire
     * （{@code type/code=insufficient_quota}，mapper 两出口复用）。
     */
    ErrorCode ERR_AI_GATEWAY_CREDIT_EXCEEDED = define(429, "nop.err.ai.gateway.credit-exceeded",
            "Insufficient credit for this user: wallet usage would exceed the credit limit");

    /**
     * plan 2690 /v1/responses R1（design 05 D3）：Responses 入口仅承诺 backend
     * apiStyle=responses 近透传；backend 为其它 apiStyle 时 converter 显式 fail-loud
     * （不做静默降级转译——转译正确性未承诺前，静默转译即静默丢语义）。经
     * nopGatewayErrorResponseMapper_&lt;routeId&gt; 出口映射 400 error wire。
     */
    ErrorCode ERR_AI_GATEWAY_RESPONSES_BACKEND_UNSUPPORTED = define(400,
            "nop.err.ai.gateway.responses-backend-unsupported",
            "Responses entry requires backend apiStyle=responses (R1); got: {apiStyle}",
            ARG_API_STYLE);
}
