# 单测 DB 快照收益化路线图（SCRIPT 产物瘦身 / 场景复测）

> Status: parked（plan 2721 闭审 follow-up；v1 特性已落地但缺省关闭，勿在当前 erp 规模开启）
> 依据: plan 2721（nop-entropy 3294595d3f，audit-2721 accepted）Execution B/D 负结果根因

## 背景

plan 2721 实现 opt-in schema 快照复用（语句级 RUNSCRIPT 恢复 + SHUTDOWN IMMEDIATELY 释放 + 三档清理），正确性/隔离/无泄漏全部实测达标；但 erp 宿主实测 **wall-time 不降反升**（assets 37.10→45.70s，contract 93.55→109.56s）：H2 CREATE TABLE 内联索引使原生建表不慢于 SCRIPT 产物重建，且每方法 destroy+重连开销为新增成本。

## WI 候选（立项前置条件：更大 schema（>500 表）或更慢介质（网络盘/容器 fsync 重）场景出现真实痛点时复测）

- [ ] WI-A SCRIPT 产物瘦身：`SCRIPT TO` 导出降级为纯 DDL（剔除 SEQUENCE/USER/逐条 CREATE INDEX 噪声，索引合入建表语句或改批量），并实测对重建耗时的影响（Owner: plan 2721 Execution B-5 根因节；deps: 复测触发）
- [ ] WI-B 平台 hook 门控 DDL：仅在「DDL 成本 > 恢复成本」可动态判定的场景启用快照（如按表数/索引数阈值），或 `initDatabaseSchema` 改为按快照旁路整体跳过（Owner: AutoTestCaseDataBaseInitializer；deps: WI-A 证明产物可更快）
- [ ] WI-C 会话级复用探索：同一 JVM 内同签名方法直接复用同一 mem 库 + 用例级数据回滚替代每方法重建（触碰隔离语义，须先过全局单例风险评估——plan 2721 Baseline 隔离约束在案）
- [ ] WI-D 文件复制模式（plan 2722；**parked 状态的例外主动测量试点**，为澄清「复制数据文件 vs SQL 重放」性能问题在当前 190 表 erp 规模立项，不受上方 >500 表/慢介质前置条件限制）：独立 builder 建库固化为 `<key>.mv.db`、每方法 `Files.copy` 随机副本 + 三层自动删除；替代 v1 SCRIPT/RUNSCRIPT SQL 重放。性能门禁为测量+如实披露（H2 file 首次打开 22-45ms vs mem DDL 9-27ms，不预设必然下降）

- [ ] WI-E 跨 fork 共享只读 `<key>.mv.db` 固化（plan 2722 闭审 follow-up）：冷快照时 4 个并行 surefire fork 各自重复完整 builder 建库（≈72s 墙钟）是 FILE_COPY 冷启动负收益的唯一根因；温快照实测 31.93s 与 OFF 34.5s 持平。方向 = pre-build 单 builder（测试套件启动前一次生成）+ 文件锁/原子发布供多 fork 只读共享，消除重复建库（Owner: plan 2722 Execution/Closure F2；deps: WI-D 完成）。另附 minor 后续：builder 临时目录纳入孤儿清扫（F4）、`nop.orm.init-database-schema` 门控对齐（F3）、冷/温分层对比记录（F1）。
