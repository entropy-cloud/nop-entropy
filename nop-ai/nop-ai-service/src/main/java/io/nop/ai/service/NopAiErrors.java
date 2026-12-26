package io.nop.ai.service;

import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

public interface NopAiErrors {

    String ARG_SESSION_ID = "sessionId";
    String ARG_ENTITY_ID = "entityId";

    ErrorCode ERR_AI_SESSION_ID_REQUIRED =
            define("nop.err.ai.session-id-required", "Session ID must not be empty", ARG_SESSION_ID);

    /**
     * plan 2673 WI5（评审 Minor 契约）：nop_ai_user_account 可空 model 的类级绑定去重
     * 责任点 = BizModel 写入校验——同 (userId, provider, modelClass) 至多一行 model NULL
     * （标准 SQL 唯一索引对 NULL 不去重，DB uk 无法承担该约束）。
     */
    ErrorCode ERR_AI_USER_ACCOUNT_DUPLICATE_CLASS_BINDING =
            define("nop.err.ai.user-account.duplicate-class-binding",
                    "A class-level binding (model NULL) already exists for the same user/provider/modelClass",
                    ARG_ENTITY_ID);

    /**
     * plan 2675 WI7（rule #24 无静默跳过）：虚拟 key 生成要求非空归属用户——自助语义
     * 取当前服务上下文用户；上下文无身份（管理后台匿名形态等）显式拒绝，不返回空明文。
     */
    ErrorCode ERR_AI_TOKEN_GENERATE_USER_REQUIRED =
            define("nop.err.ai.token-generate.user-required",
                    "Token generation requires a non-empty owner user id");
}
