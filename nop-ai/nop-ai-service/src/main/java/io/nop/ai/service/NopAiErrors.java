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
}
