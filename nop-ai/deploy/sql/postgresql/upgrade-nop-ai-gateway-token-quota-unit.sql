-- plan 2688 (Cost-Aware C7): nop_ai_gateway_token 加列 quota_unit
-- （quotaUnit=credit 时 quotaLimit 语义 = credit 上限；null/缺省 = token；值域 token/credit）。
-- 存量行 NULL = 回退全局键 nop.ai.gateway.cost.quota-unit；由部署侧人工执行；
-- 全量新建走重生成后的 _create_nop-ai.sql。
ALTER TABLE nop_ai_gateway_token ADD COLUMN quota_unit VARCHAR(16) NULL;
