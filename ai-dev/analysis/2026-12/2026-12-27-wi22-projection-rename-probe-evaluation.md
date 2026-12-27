# WI22 Phase 1 决策底账：完整时点投影 / rename pairing / 遗留探针评估与 D6 载体裁定

> Status: open
> Date: 2026-12-27
> Scope: nop-persistence/nop-db-migration（纯评估，零代码变更）；plan `ai-dev/plans/2684-wi22-hardening-closure.md` Phase 1
> Conclusion: 完整时点投影确认无引擎内消费方 → 按 D4 显式 Deferred（三判据草稿见 §一.4）；表级 rename pairing 维持不交付（D3，重启判据见 §二）；探针零残留核实归档（§三）；D6 载体裁定 = 3 篇 analysis（§四）；性能/安全骨架见 §五 与姊妹篇安全审计报告。

## Context

- plan 2684（WI22）Phase 1 要求在零代码面下完成四项评估（完整投影、rename pairing、探针残留、载体裁定）并落 `ai-dev/analysis/`（时效性证据，按 D6 分篇）。
- 所有 file:line 以 2026-12-27 HEAD worktree 为准；grep 范围为 `nop-persistence/**/src/`（排除 `target/` 构建产物）。

## Analysis

### 一、完整时点投影消费方评估（D4）

#### 1. 现有最小投影的实现面

- `core/ProjectionPreflight.java:63`（类定义）：javadoc :36-60 明示「minimal logical schema projection」形态——只做 (a) 时点判定：EQL 引用实体要么在 `entitiesCreated` 集合（同 run 更早迁移创建，:88-95），要么已在 querySpace 已应用；否则类型化失败 `ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED`（import :36）。
- 同迁移内「create earlier, reference later」窗口：`preflight` :88-96 局部累积 `created` 集合 + `collectCreated`；`existsTable` 判据在 `checkChange` 内（对已应用 querySpace 的表存在性探测）。
- 引擎内消费点共 3 处（grep `ProjectionPreflight.preflight|collectCreated`）：
  - `MigrationEngine.java:947`（migrate 主路径，`classifyEquivalence` 之后）
  - `MigrationEngine.java:1347`（`previewWithProjectionPreflight`，plan/preview 路径，:1275 调用）
  - `MigrationEngine.java:2982`（另一 prepare 路径）
- 域判定消费方：`MigrationEquivalenceClassifier.java:43`（classify/needsProjection），消费点 `MigrationEngine.java:941/1063-1087`；其自身测试 `TestMigrationEquivalenceClassifier.java`、`TestProjectionNeedDataPlane.java:100-110`。

#### 2. 「删除列窗口 / 临时 ORM 片段」的消费方盘点（grep 全仓）

- 全仓 grep `ProjectionPreflight` 与 `MigrationEquivalenceClassifier`：main 消费点仅上述 MigrationEngine 3 处；无任何第二模块、无 CLI、无 nop-orm / nop-dbtool 消费点命中。
- **临时 ORM 片段消费方**：迁移模型（`migration.xdef` / `DbMigrationModel` 域）无「迁移内声明临时 ORM 片段」的语法面——grep 无 `ormFragment`/临时模型声明命中；EQL 编译走命令级 ORM 模型（`IOrmTemplate.getOrmModel()`，`ProjectionPreflight.java:101`）。**引擎内不存在消费路径**。
- **删除列窗口消费方**：EQL 路径对「先读后删同列」的时点判定，当前由最小投影的 (a) 判据 + 渲染 seam 的 `ERR_DB_MIGRATION_INVALID_EQL`（实体/属性解析，`ProjectionPreflight.java:41-47`）兜底；「引用已在本迁移内被 drop 的列」不是 needsProjection 判据的一部分，也无任何测试或诉求引用该语义。
- 上游登记核对：WI18 plan `2680-wi18-eql-data-plane.md:109`（Deferred 明示「迁移内声明的临时 ORM 片段参与解析、读写后续变更将删除的列」不在 (a) 判据内、归 WI22）、:205（显式登记 Deferred）、:279（closure audit 确认 Deferred 诚实性 PASS）。WI19/21 plan 无投影消费诉求登记。

#### 3. 结论

- **D4 判据逐条核对（消费方存在性是 grep 事实）**：
  - 引擎内消费路径（临时 ORM 片段 / 删除列窗口）：**不存在**（上节 grep 证据）。
  - 真实资产诉求：WI18/WI19/WI21 plan 及本仓 issues 无登记。
  - 交付完整投影 = 无消费方、无验收场景 → **过度工程（hollow risk）**。
- **裁定：按 D4 显式 Deferred，本 WI 不实现 `ProjectionPreflight` 完整版。**

#### 4. D4 Deferred 段内容草稿（供 lead 收口时誊入 plan `Deferred But Adjudicated` 段 + 回写 design 01 §九；本执行者不改 design）

- Classification: `optimization candidate`（评估确认无消费方，落位 Deferred，不升级 Feature）
- Why Not Blocking Closure: 引擎内零消费路径（`ProjectionPreflight` 消费点仅 `MigrationEngine.java:947/1347/2982`，形态为最小投影；全仓无临时 ORM 片段语法面、无删除列窗口消费方、无资产诉求）；最小投影（entitiesCreated ∪ existsTable 窗口）+ 渲染 seam `ERR_DB_MIGRATION_INVALID_EQL` + 类型化 `ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED` 已覆盖 supported baseline。
- 重启判据（任一触发即立项新 plan）：
  - (a) 用户/资产实际写出「同一迁移内先删列、后经临时 ORM 片段引用该列」的迁移；
  - (b) `migration.xdef` 引入临时 ORM 片段声明语法（投影成为前置依赖）；
  - (c) dry-run 等价域报告需要更细粒度域判定（`MigrationEquivalenceClassifier` 消费方升级）。
- Successor Path: 触发判据的消费方诉求立项；design 01 §九边界注记由 lead 回写；不进 roadmap 状态块（D4 裁定）。

### 二、表级 rename pairing 评估（D3）

#### 1. 现状核实

- 判定路径：`diff/DefaultSchemaDiffProvider.java:180-183`（`detectTableRenames(removed, added)`，注释「D9: table rename evidence (same column structure, different name) fails typed before any drop+create is produced」）；实现 :216 起。错误契约 `DbMigrationErrors.java:1055`（`UNSUPPORTED_TABLE_RENAME`，携带新旧表名、提示手写 `renameTable`）；SPI 契约 `api/ISchemaDiffProvider.java:35`；负例测试 `TestDefaultSchemaDiffProvider.java:46`（「no drop+create」）。
- design 01 :333 契约：「表级 rename 不自动判定——类型化失败 `UNSUPPORTED_TABLE_RENAME`，永不产出 drop+create」——实现与契约一致（PASS，无漂移）。
- 列级 pairing：`ColumnRenamePairing` 证据启发式保留不变（`DefaultSchemaDiffProvider.java:68-69`、WI19 plan `2681:147`）；表级 pairing 归 successor 需数据面证据（WI19 plan `2681:148`、:274 Deferred 登记）。
- 诉求盘点：WI19 收口至今（2681 Deferred 登记 → 本日）零新诉求 issue/用户报告命中。

#### 2. 结论（D3）

- **不交付 pairing，维持 D3 建议**：响亮失败契约已存在且有类型化用户出路（手写 `renameTable`）；自动 pairing 需新启发式，误判直接作用于 DDL 语义；零消费诉求；与「收口 WI」目标冲突。
- **重启判据（lead 2026-12-27 修正口径）**：「出现真实表级重命名消费场景 + 数据面证据可得」——即 ≥1 个真实迁移资产诉求（issue/用户报告），且 rename 场景占该诉求主要工作量、且 diff 两侧可取得可靠的 pairing 证据（结构指纹/历史元数据）。
- WI19 既有 Deferred 登记保持不动（SSOT，不复制状态）。

### 三、遗留探针残留核实（Deferred #4）

- `grep -rn "TestSentinelGateProbe" --include=*.java nop-persistence/`（排除 `target/`）：**零命中**（exit 1）——源码、测试、main 全清。
- 仅存命中：`nop-persistence/nop-db-migration/target/surefire-reports/TEST-io.nop.db.migration.core.TestSentinelGateProbe.xml`（+ .txt）——陈旧本地构建产物，该目录不入 git，非源码残留。
- **裁定：Deferred #4 归档为「零残留、已核实」**，无需任何清理动作（target 产物不属仓库面）。

### 四、D6 载体裁定

- **裁定（按 D5 lead 结论执行）**：里程碑证据索引 = **roadmap 尾部加节「里程碑证据索引」**，只链接各 plan Closure 段与 audit 证据、不复制结论；由 lead 在收口时串行写入（本 plan 执行者不改 roadmap）。
- analysis 分篇（D6）：性能基线（Phase 4）、安全审计（本姊妹篇 + Phase 5 取数）、投影/pairing/探针收口评估（本篇）——共 3 篇，均 `Status: open` 起草。拒绝合为一篇巨型报告：安全审计可能被独立复审，分篇降低返工面。

### 五、性能测量方案骨架（Phase 4 取数前置，lead 已确认骨架）

- 账本写入基线：测试形态（H2），N 迁移 × M 变更，经 `MigrationLedgerStore` seam 计数每变更写入次数（预期 ≥2：RUNNING 意图 + SUCCEEDED 结果；`finishApply` 契约 `MigrationLedgerStore.java:300-307`）；取数点：`MigrationLedgerStore` 条件更新路径 + 引擎调用点（grep `finishApply`，main 13 处生产调用）。
- 长迁移基线：单迁移 500 变更放大，引擎事件/日志面取数（`MigrationEvent.durationMs`，`MigrationEvent.java` durationMs 字段）；有界性 = 命令正常完成；「单 change 无超时语义」记录为现状事实（design 04 §12 假设已覆盖）。
- 锁持有基线：`ResourceLockMigrationLock`（`core/`）+ `MigrationLeaseRenewer`（`MigrationLockSession.java:30` 引用）触发次数 vs 租期（`lock-lease-time` 缺省 60s，续期 1/3）。
- 全部耗时经平台时钟（`CoreMetrics.currentTimeMillis`，同 `MigrationEngine.java:2440` 形态），零 `System.currentTimeMillis()` 裸计时。

## Conclusion

- 完整投影：**D4 显式 Deferred**（草稿 §一.4，lead 誊入）；rename pairing：**不交付**（D3，重启判据已写入）；探针：**零残留归档**；D6：**3 篇 analysis + roadmap 尾部索引节（lead 写）**。
- 被否决方案：完整投影本 WI 交付（无消费方，hollow risk）；pairing 本 WI 交付（误判风险 + 零诉求 + 与收口冲突）。

## Open Questions

- [ ] 无（若 Phase 5 安全取数发现 live gap，按 D2 升级 Fix，另起记录）。

## References

- `ai-dev/plans/2684-wi22-hardening-closure.md`（D3/D4/D5/D6、Phase 1）
- `ai-dev/plans/2680-wi18-eql-data-plane.md:109,205,279`；`ai-dev/plans/2681-wi19-model-driven-loop.md:93,147-148,274`
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md`（:333 rename 契约、:371 escape hatch、§九模块边界）
- `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md`（§九、§十一、§12）
