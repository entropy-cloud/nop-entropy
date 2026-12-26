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

    String ARG_FIELD_NAME = "fieldName";

    /**
     * plan 2688 R1①：钱包手工建行只允许 periodType=fixed——day/month 行由网关
     * 记账 UPSERT 自动生成（periodStart 与系统折算对齐），手工建的 day/month 行
     * 会与记账键错位导致记账/闸永久失配 → 显式拒绝。
     */
    ErrorCode ERR_AI_WALLET_MANUAL_PERIOD_ROW_REJECTED =
            define("nop.err.ai.wallet.manual-period-row-rejected",
                    "Only periodType=fixed rows may be created manually; day/month rows are "
                            + "generated automatically by gateway credit recording",
                    ARG_FIELD_NAME);

    /**
     * plan 2688 R1②：periodStart / periodType 一经创建不可变更——变更 = 唯一键
     * (userId,periodType,periodStart) 漂移 + 历史账错位 → 显式拒绝。
     */
    ErrorCode ERR_AI_WALLET_PERIOD_IMMUTABLE =
            define("nop.err.ai.wallet.period-immutable",
                    "Wallet row periodStart/periodType cannot be changed after creation",
                    ARG_FIELD_NAME);

    /**
     * plan 2688 R1③：fixed 行 periodStart 必须 yyyy-MM-dd 可解析（与网关
     * PERIOD_FORMAT / ISO_LOCAL_DATE 同口径）→ 非法显式拒绝。
     */
    ErrorCode ERR_AI_WALLET_PERIOD_START_INVALID =
            define("nop.err.ai.wallet.period-start-invalid",
                    "Wallet row periodStart must be a parsable yyyy-MM-dd date",
                    ARG_FIELD_NAME);

    /**
     * plan 2688 R1④：periodType 值域 day/month/fixed → 非法值显式拒绝。
     */
    ErrorCode ERR_AI_WALLET_PERIOD_TYPE_INVALID =
            define("nop.err.ai.wallet.period-type-invalid",
                    "Wallet row periodType must be one of day/month/fixed",
                    ARG_FIELD_NAME);

    /**
     * plan 2688 R1⑤：creditUsed 不可经管理面直写——记账唯一出口 = 网关 recordCredit，
     * 直写会造成内存计数与 DB 分叉 → 显式拒绝并提示走运维路径。
     */
    ErrorCode ERR_AI_WALLET_CREDIT_USED_NOT_WRITABLE =
            define("nop.err.ai.wallet.credit-used-not-writable",
                    "Wallet creditUsed cannot be written through the admin plane; "
                            + "it is only accumulated by gateway credit recording",
                    ARG_FIELD_NAME);
}
