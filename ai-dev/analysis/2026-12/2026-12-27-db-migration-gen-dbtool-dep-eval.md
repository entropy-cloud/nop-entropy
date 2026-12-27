# nop-db-migration 对 nop-dbtool-core 依赖评估（WI21 D5）+ D7/D3/D4 Phase 1 事实复核

> Status: open
> Date: 2026-12-27
> Scope: nop-persistence/nop-db-migration（gen/diff 包）、nop-persistence/nop-dbtool/nop-dbtool-core（diff 包）、tools/mission-driver/src/roadmap-check.mjs、ai-dev/backlog/nop-db-migration-roadmap.md
> Conclusion: 现状依赖面比 plan 2683 Baseline #6 记载更宽（不止 gen 包，diff 默认实现也在内）；依赖方向无环，G-7(a) 文字边界未被实质突破但 §九图/文低估了面；建议保持现状（仅评估不实装，lead 2026-12-27 裁定），WI22 若浮现真实驱动再立项。

## Context

- 承载 plan `ai-dev/plans/2683-wi21-docs-migration-closure.md` Phase 1 的四项交付：D5 依赖评估、D7 design 01 §九核验、D3 roadmap-check 动态 import 实测、D4 14 fixtures 活引用复核。
- 核心决策点：`MigrationChangeGenerator` 对 `io.nop.dbtool.core.diff.*` 的 compile 依赖是否违反「核心不反向依赖 dbtool」（G-7(a)）意图，迁 nop-orm / 独立模块的可行性与成本。

## D5：gen 包 dbtool 依赖评估

### 现状（2026-12-27 实测，比 Baseline #6 更宽）

模块 `nop-db-migration` 对 `io.nop.dbtool` 的**全部** compile 依赖点（`grep -rn "import io.nop.dbtool" src/main/java`，8 行 / 2 类）：

| 类 | file:line | import 的 dbtool 类型 |
|---|---|---|
| `gen/MigrationChangeGenerator` | `src/main/java/io/nop/db/migration/gen/MigrationChangeGenerator.java:27-29` | `ColumnPairingResult` / `ColumnRenamePairing` / `RenamePair` |
| `diff/DefaultSchemaDiffProvider` | `src/main/java/io/nop/db/migration/diff/DefaultSchemaDiffProvider.java:30-33` | `ColumnPairingResult` / `ColumnRenamePairing` / `OrmModelDiffer` / `RenamePair` |

- pom 面：`nop-persistence/nop-db-migration/pom.xml:51`（compile scope `nop-dbtool-core`，缺省 scope）。
- `DefaultSchemaDiffProvider` 是 **WI19 实装的 SPI 默认实现**（`implements ISchemaDiffProvider`，:80），其语义 diff 主体经 `new OrmModelDiffer().diffTables(...)`（:95）由 dbtool 的结构化模型级 diff 中间层产出——即 **dbtool 依赖不止 gen 作者辅助包，diff 默认实现在 main 代码内同样依赖**。
- 消费方（模块外）：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliGenMigrationCommand.java:10,55`（`MigrationChangeGenerator`）；`CliDbMigrationGenerateCommand.java:16,19,108-112,128`（直接 `new DefaultSchemaDiffProvider()` 装配 SPI）。pom 面：`nop-runner/nop-cli-core/pom.xml:95-99`。
- 反向依赖：`nop-dbtool-core/pom.xml` compile 依赖仅 `nop-api-core` + `nop-orm`，**不依赖 nop-db-migration** → 无环。

### dbtool diff 包 5 个类型的自身依赖面

| 类型 | io.nop 依赖（grep import 实测） |
|---|---|
| `ColumnRenamePairing` | `nop-commons`（StdSqlType/StringHelper）+ `nop-orm-model`（IColumnModel） |
| `ColumnPairingResult` / `RenamePair` | 仅 `nop-orm-model`（IColumnModel） |
| `OrmModelDiffer` | `nop-api-core`/`nop-commons`/`nop-core` + `nop-dao`(IDialect，经 nop-orm 传递) + `nop-orm-model` + 同包 `DataBaseMeta` |
| `OrmDbDiffer`（渲染器，db-migration 未 import） | 同上 + `nop-orm`(DdlSqlCreator) + `nop-dao` |

即 4 个被 db-migration 消费的类型（pairing 三件套 + OrmModelDiffer）对 dbtool 包内其他面（渲染器 `OrmDbDiffer`、`DataBaseMeta` 除 OrmModelDiffer 一处外）耦合极低；dbtool-core 模块自身是薄工具模块（依赖面 ≈ api-core + orm）。

## Option A: 维持现状（依赖留在 nop-dbtool-core）

- 核心思路：不改 pom、不搬类；§九已规范性记载该边界。
- 优点：零回归风险；依赖方向无环、单向（db-migration → dbtool → orm）；dbtool-core 薄，不引入重传递依赖。
- 缺点：模块级 compile 依赖使「db-migration 不依赖工具层」的表述只对 core/executor/ledger/lock 四包成立（§九原文枚举恰好只列这四包，文字上未破，但图边低估）；`mvn dependency` 层面 gen+diff 均拉入 dbtool。
- 适用场景：无真实驱动时（lead 已裁定：仅评估不实装）。

## Option B: 搬 5 个 diff 类型至 nop-orm

- 核心思路：`io.nop.dbtool.core.diff` 的模型级 diff 类型上移 nop-orm（其依赖面 commons/orm-model/api-core 本就 ⊆ nop-orm 传递闭包）。
- 优点：依赖方向最干净（引擎与工具都向下依赖 orm）；一步消除 db-migration → dbtool compile 边。
- 缺点/成本：nop-orm 是框架核心（AGENTS.md Protected Area，plan-first）；dbtool 公共 API 变更（包名迁移 + 2 个模块测试面 `nop-autotest-dbtool` 3 个测试类 + dbtool 自测 2 个 + db-migration 2 类 import 改写）；`OrmModelDiffer` 需剥离对 `DataBaseMeta`（dbtool 包内类型）的一处耦合；回归面 = db-migration + dbtool + autotest-dbtool 三模块测试。属结构性重构，无功能驱动。
- 适用场景：WI22 加固阶段若出现真实驱动（如 dbtool 拆分/退役）。

## Option C: 搬至独立模块（如 nop-schema-diff）

- 核心思路：新建薄模块承载模型级 diff 中间层，db-migration 与 dbtool 都依赖它。
- 优点：不污染 nop-orm 核心；边界语义清晰（diff 中间层 ≠ 工具 ≠ 核心）。
- 缺点/成本：新增模块的全部成本（pom/reactor/docs-for-ai 模块页/构建事实刷新）；同一批 API 迁移 + 测试改写面同 Option B；为 5 个类建模块性价比低。
- 适用场景：diff 中间层后续显著长大时再评估。

## Comparison

| 维度 | A 维持现状 | B 搬 nop-orm | C 独立模块 |
|------|-----------|-------------|-----------|
| 回归风险 | 无 | 中（3 模块测试面 + API 包迁移） | 中（同 B + 新模块面） |
| 边界纯度 | 差（compile 边残留） | 优 | 优 |
| 成本 | 0 | ~1 个 WI | > B |
| 受保护区域 | 否 | 是（nop-orm plan-first） | 否（新模块） |

## Conclusion（D5）

- **建议：Option A 维持现状**（与 lead 2026-12-27 裁定「仅评估不实装」一致）。现状是否满足 G-7(a) 意图的回答：**实质满足**——引擎运行时四包（core/executor/ledger/lock）零 dbtool 依赖实测成立（grep 全模块仅 gen/diff 两类命中），且依赖单向无环；残余是表述/图示层的低估（见 D7）。
- 被否决方案：B/C 均否——无功能驱动、属受保护面重构、成本＞收益；若 WI22 浮现真实驱动再另立 plan（见 plan `Deferred But Adjudicated`）。
- **对 Baseline #6 的修正（本报告取代该行表述）**：依赖面 = gen 包（:27-29）**+ diff 默认实现**（`DefaultSchemaDiffProvider.java:30-33`），后者是 WI19 实装引入、plan 2683 Baseline 未记载的新事实。

## D7：design 01 §九图 vs WI19 实况核验

### 与 live 一致的部分（逐条证据）

| §九表述 | live 证据 | 结论 |
|---|---|---|
| SPI 接口与默认实现在 nop-db-migration | `api/ISchemaDiffProvider.java:53`、`api/ISchemaMetaProvider.java:39`、`diff/DefaultSchemaDiffProvider.java:80`（均在 nop-db-migration main） | 一致 |
| `DBM -. SPI .-> DIFFSPI` / `DBM -. 默认实现 .-> DIFFSPI` | 同上 | 一致 |
| `CLI -. 装配 .-> DIFFSPI` | `nop-cli-core` `CliDbMigrationGenerateCommand.java:108-112`（`diffProvider()` 默认 `new DefaultSchemaDiffProvider()`），CLI 只装配不承载 diff 逻辑 | 一致 |
| 「实现侧基于 nop-dbtool 的结构化模型级 diff 中间层投影语义变更，nop-dbtool 保持渲染器角色」 | `DefaultSchemaDiffProvider.java:95` `new OrmModelDiffer().diffTables(...)`；渲染器 `OrmDbDiffer` 未被 db-migration import（grep 实测） | 一致 |

### 偏差（1 处，需规范性原地更新，Phase 1 不改规范性文档）

- §九 mermaid 唯一 dbtool 边为 `DBM -. gen 作者辅助 .-> DBT`，「实际边界」段文字为「**但 `gen` 作者辅助包（迁移文件生成）当前编译依赖 `nop-dbtool-core`**」——两处均把模块级 dbtool 依赖**只**归给 gen 包。
- WI19 实装后 `DefaultSchemaDiffProvider`（SPI 默认实现，main 代码）同样 compile 依赖 dbtool（:30-33），故图边标签与「实际边界」段的「但…仅 gen」措辞**低估了依赖面**；紧邻文字「实现侧基于 nop-dbtool 的结构化模型级 diff 中间层」是准确的，偏差仅在边标签与依赖归因句。
- **建议 hunk（一处，待 lead 确认后在后续 Phase 或批准下执行，本 Phase 未改动 design）**：mermaid 边改为 `DBM -. gen 作者辅助与 diff 默认实现 .-> DBT`（或拆两条边）；「实际边界」段该句改为「`gen` 作者辅助包与 `diff` SPI 默认实现（`DefaultSchemaDiffProvider`）当前编译依赖 `nop-dbtool-core`」，其余不动。
- 严重度：watch-only（表述低估，非边界违规——依赖单向无环，四引擎包干净）。

## D3 前置实测：roadmap-check.mjs 动态 import（2026-12-27 实跑）

- 工具：`tools/mission-driver/src/roadmap-check.mjs`，无 CLI main；以 `node -e 'import(...)'` 动态 import 驱动，退出码 0，全程无异常抛出。
- 实测输入：v1 roadmap 改造副本 `_tmp/wi21-phase1/v1-copy.md`——`## Work Item Status` 块替换为单行无 token 行 `- 本路线图已由 nop-db-migration-v2-roadmap.md 接替（superseded）；历史状态以 git 历史为准。`（原文件未动）。
- **BULLET_RE 放行形态**：`BULLET_RE`（`roadmap-check.mjs:23`）要求行尾必须匹配状态 token `` `?(todo|ready|planned|done)`? `` 才识别为 work item；单行无 token 状态区**不被识别**（无报错、无告警，静默忽略）。
- **`parseRoadmapMarkdown` 0 items 语义**：返回 `{ phases: [], overallProgress: 0 }`（除零有 `items.length > 0` 守卫，:91）；`roadmapAllDone` 返回 `false`（`items.length > 0` 守卫，:103）——即 **0 items 不会抛错、不会被判 all-done**，D3 收口形态对该工具安全，无需发明 token 绕过。
- 对照组（原 v1 roadmap 未改造）：`phases: 21, overallProgress: 0, allDone: false`，解析正常。
- 结论：**D3 收口形态（Work Item Status 区整体替换单行无 token 指针）与 roadmap-check 兼容**，报 lead 无阻断。

## D4：14 个 fixture 活引用复核（逐目录级证明 + 逐文件结论）

- 消费点（与 plan 2683 Baseline #5 一致，实测复核）：
  - `TestMigrationV2Contract.java`（`src/test/java/io/nop/db/migration/core/`）：`:60` `MIGRATIONS_DIR = "/nop/db-migration/migrations"`；`:142` strict 档 `scanner.scan(MIGRATIONS_DIR)` 断言抛 `NopException`（类型化拒绝）；`:145-148` legacy 档 scan **`assertEquals(14, migrations.size())`**——目录全量扫描 + 数量断言，14 个文件逐一被解析消费。
  - `TestRollbackByVersion.java:107-109`：`migrations` 目录以 `MigrationParseMode.LEGACY` 参与跨 location 版本歧义负例（`ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS`）。
- **逐文件结论（14/14 = consumed）**：引用形态是目录级扫描 + 总数断言（14），无逐文件名单，故 14 个文件作为整体被两次消费证明；`V1.0.0__init_schema` 至 `V1.0.13__sql_migration` 全部为 **legacy 兼容档活行为 fixture**，零引用前提失效，处置按 lead 裁定「保留转性」。
- 活档用途登记（供 owner doc「从旧文档迁移」节引用）：
  - 路径 `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/migrations/`（`V1.0.0__init_schema.migration.xml` … `V1.0.13__sql_migration.migration.xml`，14 文件）；
  - 用途：legacy 解析档（`MigrationParseMode.LEGACY`，`MigrationParseMode.java:10`）的行为验证集 + strict 档类型化拒绝的负例集 + 跨 location 歧义负例。

## Conclusion

- D5：建议维持现状（Option A），lead 裁定仅评估不实装；Baseline #6 依赖面修正已记录（diff 默认实现也在内）。
- D7：SPI 结构/装配面与 live 一致；1 处表述偏差（gen-only 归因），建议 hunk 已列出，待 lead 批准后改 design 01 §九（规范性原地更新，一处 hunk）。
- D3：roadmap-check 实测通过，D3 收口形态安全（0 items → 不抛错、all-done=false）。
- D4：14/14 fixtures 为活引用（目录级消费 + 数量断言 14），保留转性成立。
- 后续工作：Phase 2 owner doc（消费 `_tmp/wi21-phase1/owner-doc-anchors.md` 锚点清单）；Phase 3 v1 roadmap 收口（D3 形态）；design 01 §九 hunk 待 lead 确认时机。

## Open Questions

- [ ] design 01 §九 hunk（D7 偏差修订）在哪个 Phase 执行——需 lead 裁定（Phase 1 出口明确不改规范性文档）。

## References

- `ai-dev/plans/2683-wi21-docs-migration-closure.md`（D3-D7）
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §九（:295-320）
- `nop-persistence/nop-db-migration/pom.xml:51`、`gen/MigrationChangeGenerator.java:27-29`、`diff/DefaultSchemaDiffProvider.java:30-33,80,95`
- `nop-persistence/nop-dbtool/nop-dbtool-core/pom.xml`、`nop-dbtool-core/src/main/java/io/nop/dbtool/core/diff/`（5 类型）
- `tools/mission-driver/src/roadmap-check.mjs:23,45,91,100-104`
- `_tmp/wi21-phase1/owner-doc-anchors.md`（owner doc 锚点素材）
