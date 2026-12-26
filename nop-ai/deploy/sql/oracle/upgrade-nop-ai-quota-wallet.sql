-- plan 2684 (Cost-Aware C3): 新表 nop_ai_quota_wallet（订阅钱包，唯一键 userId+periodType+periodStart）
-- 新表无存量数据；由部署侧人工执行；全量新建走重生成后的 _create_nop-ai.sql。
CREATE TABLE nop_ai_quota_wallet(
  ID VARCHAR2(36) NOT NULL,
  USER_ID VARCHAR2(64) NOT NULL,
  PERIOD_TYPE VARCHAR2(10) NOT NULL,
  PERIOD_START VARCHAR2(10) NOT NULL,
  CREDIT_LIMIT NUMBER(20) NULL,
  CREDIT_USED NUMBER(20) DEFAULT 0 NOT NULL,
  VERSION NUMBER(10) DEFAULT 1 NOT NULL,
  CREATED_BY VARCHAR2(50) NOT NULL,
  CREATE_TIME TIMESTAMP NOT NULL,
  UPDATED_BY VARCHAR2(50) NOT NULL,
  UPDATE_TIME TIMESTAMP NOT NULL,
  CONSTRAINT PK_nop_ai_quota_wallet PRIMARY KEY (ID)
);

create unique index uk_nop_ai_quota_wallet on nop_ai_quota_wallet (USER_ID, PERIOD_TYPE, PERIOD_START);
