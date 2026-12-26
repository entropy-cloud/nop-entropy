-- plan 2684 (Cost-Aware C3): 新表 nop_ai_quota_wallet（订阅钱包，唯一键 userId+periodType+periodStart）
-- 新表无存量数据；由部署侧人工执行；全量新建走重生成后的 _create_nop-ai.sql。
CREATE TABLE nop_ai_quota_wallet(
  id VARCHAR(36) NOT NULL,
  user_id VARCHAR(64) NOT NULL,
  period_type VARCHAR(10) NOT NULL,
  period_start VARCHAR(10) NOT NULL,
  credit_limit BIGINT NULL,
  credit_used BIGINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 1,
  created_by VARCHAR(50) NOT NULL,
  create_time TIMESTAMP NOT NULL,
  updated_by VARCHAR(50) NOT NULL,
  update_time TIMESTAMP NOT NULL,
  CONSTRAINT PK_nop_ai_quota_wallet PRIMARY KEY (id)
);

create unique index uk_nop_ai_quota_wallet on nop_ai_quota_wallet (user_id, period_type, period_start);
