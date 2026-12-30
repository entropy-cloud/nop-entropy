# 单测 DB schema 快照复用：已证伪并移除（负方向归档）

> Status: closed-negative（plan 2721 / 2722 均 accepted-with-honest-negative，特性代码已 revert；保留本文件避免重复投入）
> 结论: 每方法建全 schema **不是当前测试耗时瓶颈**。v1（SCRIPT/RUNSCRIPT SQL 重放）与 v2（`<key>.mv.db` 文件复制）两轮实测均不带来 wall-time 收益，v2 冷快照甚至 +87.3%；温快照仅与原生持平（31.93s vs 34.5s）。真正大头是每方法容器 restart / IoC bean 装载 + 模型缓存重载，与 DB 建库路径无关。

## 实测依据（归档，不再立项）

| 方案 | erp assets wall time | DDL 数 | 结论 |
|---|---|---|---|
| 原生（现状） | 31.5s 中位 | 85,080 | 基线 |
| v1 SQL_REPLAY（plan 2721，H2 内联索引） | 45.70s（+23%） | 重放 1,250 条/方法 | 负收益，已移除 |
| v2 FILE_COPY 冷快照（plan 2722，4 fork 各建 builder） | 59s（+87.3%） | 13,080 | 负收益，已移除 |
| v2 FILE_COPY 温快照 | 31.93s | 13,080 | 仅持平，无收益 |

- 计划与闭审记录保留：`ai-dev/plans/2721-autotest-db-snapshot.md`、`ai-dev/plans/2722-autotest-db-snapshot-file-copy.md`（含评审实测推翻 URL INIT、活库 SHUTDOWN 炸 Hikari、`.mv.db.mv.db` 后缀等平台知识）。
- 功能代码撤销：`git revert` 两笔特性提交；`nop-autotest` 恢复原状；`ai-dev/logs/2026/12-30.md` 保留最终结论条目。

## 若未来另立优化方向

不要再优化 schema 建库；应先针对「每方法容器 restart / IoC bean 装载」做剖析，并在 Nop 全局单例约束下评估隔离边界，方可立项。
