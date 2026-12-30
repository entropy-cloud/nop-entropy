# 单测 DB 快照收益化路线图（SCRIPT 产物瘦身 / 场景复测）

> Status: parked（plan 2721 闭审 follow-up；v1 特性已落地但缺省关闭，勿在当前 erp 规模开启）
> 依据: plan 2721（nop-entropy 3294595d3f，audit-2721 accepted）Execution B/D 负结果根因

## 背景

plan 2721 实现 opt-in schema 快照复用（语句级 RUNSCRIPT 恢复 + SHUTDOWN IMMEDIATELY 释放 + 三档清理），正确性/隔离/无泄漏全部实测达标；但 erp 宿主实测 **wall-time 不降反升**（assets 37.10→45.70s，contract 93.55→109.56s）：H2 CREATE TABLE 内联索引使原生建表不慢于 SCRIPT 产物重建，且每方法 destroy+重连开销为新增成本。

## WI 候选（立项前置条件：更大 schema（>500 表）或更慢介质（网络盘/容器 fsync 重）场景出现真实痛点时复测）

- [ ] WI-A SCRIPT 产物瘦身：`SCRIPT TO` 导出降级为纯 DDL（剔除 SEQUENCE/USER/逐条 CREATE INDEX 噪声，索引合入建表语句或改批量），并实测对重建耗时的影响（Owner: plan 2721 Execution B-5 根因节；deps: 复测触发）
- [ ] WI-B 平台 hook 门控 DDL：仅在「DDL 成本 > 恢复成本」可动态判定的场景启用快照（如按表数/索引数阈值），或 `initDatabaseSchema` 改为按快照旁路整体跳过（Owner: AutoTestCaseDataBaseInitializer；deps: WI-A 证明产物可更快）
- [ ] WI-C 会话级复用探索：同一 JVM 内同签名方法直接复用同一 mem 库 + 用例级数据回滚替代每方法重建（触碰隔离语义，须先过全局单例风险评估——plan 2721 Baseline 隔离约束在案）
