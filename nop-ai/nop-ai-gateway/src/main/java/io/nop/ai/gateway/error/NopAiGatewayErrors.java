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
}
