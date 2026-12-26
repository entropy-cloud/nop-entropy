-- plan 2683 (Cost-Aware C2): nop_ai_usage_aggregate 加列 cost_credit（credit 计量成本，null=未折算）
-- 存量行保持 NULL = 未折算；由部署侧人工执行。Oracle BIGINT 映射为 NUMBER(20)，与 _create_nop-ai.sql 中 BIGINT 列同型。
ALTER TABLE nop_ai_usage_aggregate ADD cost_credit NUMBER(20) NULL;
