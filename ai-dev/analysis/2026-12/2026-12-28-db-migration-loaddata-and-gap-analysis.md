# db-migration：loadData 对标、系统性遗漏盘点与百万行迁移方案

- Status: superseded
- Date: 2026-12-28
- Superseded By: `ai-dev/backlog/nop-db-migration-v3-roadmap.md`（2026-12-28 源码复核后的当前裁决）
- Author: lead（nop-db-migration v2 路线图收口后的能力补全评估；用户提问驱动：loadData 对标、其他遗漏盘点、百万行迁移方案）
- 关联：plan 2685（`<script>` 变更）、plan 2686（`--from-db-url` 反向基线）、`ai-dev/analysis/2026-12/2026-12-27-wi22-security-threat-model-audit.md`（威胁模型 8+1 面）、`2026-12-27-wi23-perf-benchmark-vs-flyway-liquibase.md`（性能基准）

> **Superseded（2026-12-28 同日复核）**：本页是初稿，结论随之被 `ai-dev/backlog/nop-db-migration-v3-roadmap.md` 的“对标基线与反超判据”和 WI 验收取代。执行不得引用本页的旧方案表。已核实被推翻的点至少包括：Liquibase `LoadDataChange` 已有 prepared/batch 支持（不是“社区版无 JDBC batch、逐行执行”）；执行度量不写账本，终态事件只允许 WI20 契约的数值增量，chunk 进度不进事件（不能复用 CHANGE_* 载荷造不存在字段）；`batchJob` 仅配置指纹不足以构成作业身份，账本 exactly-once 也不等于数据效果 exactly-once，`stateFile` 不在 import-db config，后端也没有可直接复用的 dry-run 钩子；`splitSql` 目前没有存储过程块/自定义分隔符支持，不能先写“与 Liquibase 持平”；`stripComments` 当前没有执行消费者。当前事实、取舍和验收只以路线图为准。

## 结论先行（TL;DR）

1. **`<loadData>` 值得做**：对标 Liquibase `<loadData>`（外部 CSV → 批量插入），且可用「一变更=一文件、账本按文件指纹 exactly-once、JDBC batch 分块」做出**优于 Liquibase 逐行执行**的实现。建议立独立计划（量级 ≈ plan 2686）。
2. **系统性遗漏盘点**：对照 Liquibase/Flyway 全功能面，实测确认的缺口共 **5 项**：`<loadData>`/CSV、外部 SQL 文件引用（`<sqlFile>` 同族）、全局生命周期 callbacks（已有 Deferred 裁定）、`dropAll` 命令（建议**刻意不做**，见 §3.4）、DB→DB 双活库 diff（已 Deferred）。其余维度（REPEATABLE、baseline、validate/info/history、contexts 替代面、占位符注入面）均有对应实现或更优替代。
3. **百万行迁移**：推荐形态 = `<script kind="batch">` / `<batchJob>` 变更——同步持迁移锁执行 nop-batch 作业（数据迁移窗口本身就该持锁），账本按作业指纹 exactly-once，chunk 进度走事件，通常声明不可逆。**不建议**做异步轮询形态（破坏账本 exactly-once 的简单性）。

## 一、Liquibase `<loadData>` 精确对标

### 1.1 Liquibase 行为要点

- `<loadData file=... tableName=... charset separator quoteChar relativeToChangelogFile identityInsertEnabled>`：CSV → 逐行生成 INSERT 并**逐行执行**（社区版无 JDBC batch，大文件已知慢；bulk 加载是 Pro/DAP 功能）。
- 列映射：`<column name index header type>`（按位置或表头映射 + 类型转换）。
- `checksum`：changeSet checksum 含 CSV 内容——文件任何改动即触发校验失败（防漂移）。
- 变体 `<loadUpdateData>`：存在即更新（INSERT-or-UPDATE）。
- 无原生断点续跑：重跑 = checksum 冲突或清 checksums。

### 1.2 我们的对标设计（建议形态）

```xml
<loadData id="seed-dict" file="csv/dict-items.csv" tableName="sys_dict"
          charset="UTF-8" separator="," quoteChar="&quot;"
          header="true" relativeToMigrationFile="true"
          batchSize="1000">
  <column name="code" header="CODE" type="STRING"/>
  <column name="amount" header="AMOUNT" type="NUMERIC"/>
</loadData>
```

设计要点（每条都是对 Liquibase 的增强）：

| 设计点 | Liquibase 现状 | 我们的设计 |
|--------|---------------|-----------|
| 执行粒度 | 一变更=一 changeset，行逐条 INSERT | 一变更=一文件；行经 **JDBC batch / `IOrmTemplate.batchSaveOrUpdate`** 分块（`batchSize`）提交 |
| exactly-once | changeSet checksum（含 CSV 内容），冲突即失败 | 账本行记录**文件指纹**（checksum + 行数 + 字节数），重放 guard；指纹变化=类型化失败（不静默） |
| 可逆性 | 手写 `<rollback>`（delete by 范围） | 回滚三分类：声明可逆（按加载键范围生成 delete 补偿）或声明不可逆；二选一显式 |
| dry-run | 无专门语义 | 只校验文件存在 + checksum + 列映射 + 模板列类型，零插入 |
| 失败语义 | 逐行失败中断、已插入行不回退（无事务包裹时） | chunk 级事务；失败 → 既有 DIRTY/repair 证据规则挂钩（M4(b) 同构） |
| 事件/审计 | 无 | CHANGE_* 事件（changeType=loadData）+ 行数/字节数/耗时入事件载荷与账本 |

### 1.3 边界与威胁面（必须随计划登记）

- **规模上限声明**：设计目标 = 千~万行级的结构化参考数据；百万行走 §三的 batchJob。`batchSize` 分块保证内存有界，但迁移锁持有随行数线性增长——百万行会锁到分钟/小时级，是数据迁移窗口的固有代价。
- **威胁模型新面（第 10 面）**：文件路径解析（`relativeToMigrationFile` 必须钉在迁移资源空间内，防路径穿越）；CSV 注入（公式注入对 DB 无害，但导出时有害——导出面本计划不做，登记 watch）；大文件 DoS（checksum + 行数上限声明）。
- **字面量转义**：现有 `InsertDataHandler.escapeValue` 的类型化转义逻辑必须复用（CSV 值 → 类型化绑定或转义字面量），不得出现第二套转义实现。

## 二、系统性遗漏盘点（对照 Liquibase / Flyway 全功能面）

方法：以 Liquibase 官方 change 类型/命令清单与 Flyway 概念清单为底表，逐项对照 live 实现（`migration.xdef` 全元素清单、9 个 CLI 子命令、引擎面）。**状态**：✅ 有对应或更优替代 / 🟡 部分 / ❌ 缺失（含建议）。

### 2.1 变更类型面

| 能力 | Liquibase | Flyway | 我们 | 状态 |
|------|-----------|--------|------|------|
| 结构变更（table/column/index/...） | ✅ | ✅ | ✅ 18 类 xdef | ✅ |
| 数据变更（insert/update/delete） | ✅ | ✅(SQL) | ✅ insert/update/delete + **EQL 方言无关**（领先） | ✅ |
| 外部 CSV 加载 | ✅ loadData/loadUpdateData | ❌ | ❌ | ❌ → §一 loadData 计划 |
| 外部 SQL 文件 | ✅ sqlFile | ✅（V__ 文件即 SQL） | ❌（`sql` 仅 inline body） | ❌ → 同族计划（§2.3） |
| 可编程动作 | ✅ customChange(Java)/executeCommand | ✅ Java migration | ✅ `<script>`(xpl)+声明可逆+账本 guard（领先：声明可逆/dry-run 语义/exactly-once） | ✅ |
| 不可逆显式判定 | 🟡（无 rollback 即不可逆，无类型化） | ❌ | ✅ ROLLBACK_IMPOSSIBLE 证据规则 | ✅ 领先 |
| 存储/序列变更 | ✅ | ✅ | ❌ 迁移模型无 createSequence 等（xdef 18 类无此族） | 🟡 → WI15 Deferred 同族（successor 登记）；Demand 低（序列可经 `sql` 逃生舱） |
| 视图变更 | ✅ | ✅ | ✅ createView/dropView（EQL body 走 WI18 面） | ✅ |

### 2.2 命令/运维面

| 能力 | Liquibase | Flyway | 我们 | 状态 |
|------|-----------|--------|------|------|
| update/migrate | ✅ | ✅ | ✅（plan/validate/info 前置更全） | ✅ |
| rollback | ✅（手写） | ❌社区 | ✅（before-image 自动 + 声明可逆；领先） | ✅ |
| baseline | ✅ | ✅ | ✅ + 显式 confirm | ✅ |
| validate/checksums | ✅ | ✅ | ✅ validate 单一判定器 + ledger checksum + repair/heal（领先） | ✅ |
| status/history | ✅ | ✅ | ✅ info 十二状态推导 | ✅ |
| **dropAll** | ✅ | ✅ clean（缺省禁用） | ❌ 无此命令 | 🟡 → **建议刻意不做**（§3.4） |
| tag/tagDatabase | ✅ | ✅ | 🟡 baseline 版本键承担部分语义；独立 tag 无 | 🟡 watch |
| snapshot | ✅ | ❌ | 🟡 `--from-db-url` 反向基线（2686）+ ISchemaMetaProvider（强于 snapshot 的模型化形态） | ✅ |
| DB→DB diff | ✅ | ❌ | ❌ 已 Deferred（§一关联：`--from-db` + `--to-orm` 后即可 模型↔库 全组合，DB→DB 仍缺） | 🟡 Deferred 维持 |
| 集群/锁 | ✅（多模式） | ✅ | ✅ lock+lease+两进程测试（实测） | ✅ |

### 2.3 建议新增的两个同族小计划（与 loadData 合并或独立）

1. **`<sqlFile>`（外部 SQL 文件引用）**：`<sqlFile path="sql/xxx.sql" dbTypeFilter="..."/>`——解析自迁移资源空间、按 `splitStatements` 语义拆分执行、checksum 入账本指纹；与 `<loadData>` 共享「外部资源引用 + 指纹 exactly-once + 路径穿越防护」三件套，建议同一计划交付（同族机制一次建好）。
2. **dropAll**：建议**刻意不做**为默认能力。理由：(a) 破坏性无界（等价 `DROP DATABASE` 级操作），Flyway 的 clean 也缺省禁用且要求显式 `cleanDisabled=false`；(b) 引擎的可信定位是"演进不摧毁"，dropAll 是环境管理工具职责；(c) 若真要做，必须带三重护栏（显式 `--confirm=<环境指纹>`、缺省 `dropAllDisabled=true`、审计事件 + 哨兵）。当前状态：无此命令即无此风险面，建议保持并写入 owner doc 定位声明。

### 2.4 已有对应或更优替代（无缺口）的核对

- **REPEATABLE 迁移**：`R__` 前缀（`MigrationVersionComparator.isRepeatable:72`）——对标 Flyway repeatable / Liquibase runOnChange；账本 type 列 VERSIONED/REPEATABLE（WI20 指标 type 标签实测）。
- **contexts/labels（运行时环境过滤）**：我们 = preconditions 族（And/Or/Not/Dbms/RowCount/...）+ `DbTypeFilterChange`（dbTypes csv-set）——按变更粒度的条件执行已覆盖 Liquibase contexts 的主用例（环境差异化执行）；「按 label 批量启停一组变更」的形态无对应，watch。
- **占位符注入**：WI22 威胁模型已把"属性替换注入"列为已审计面（防护清单）——存在实现。
- **存储过程/函数**：两边都要靠 `sql`/`sqlFile` 手写——对标持平（无差距），`sqlFile` 计划落地后反而补齐 liquibase `sqlFile` 的创建存储过程主用例。
- **校验和修复**：repair/heal 决策表（领先）。
- **集群部署**：lock+lease（实测）+ startup 集成（领先于 Flyway 社区的简单锁）。

## 三、百万行迁移：nop-batch 作为 db-migration 的脚本调用

### 3.1 语义张力（为什么不能直接用现有 `<script>`）

现有 `<script>`（plan 2685）的契约：join 既有 change 事务、快（毫秒~秒级）、账本 exactly-once 按 change。批量数据作业的特征：**分钟~小时级、自带 chunk 事务、断点续跑、需要进度上报**。直接塞进现有 `<script>` 会破坏"join change 事务"的契约（作业自身的 chunk 提交与外层事务冲突）。

### 3.0 执行后端修正（2026-12-28 用户指正，lead 查证坐实）

百万行搬运的执行后端**平台已有**：nop-cli 的 **`export-db` / `import-db`** 命令对（`nop-runner/nop-cli-core/.../CliExportDbCommand.java`/`CliImportDbCommand.java`，底层 nop-batch-exp `ExportDbTool`/`ImportDbTool`）——CSV/CSV.GZ/SQL 格式、`streaming=true`、`threadCount` 并行、`concurrencyPerTable`、`batchSize`、`fetchSize`、字段重命名/值转换/数据过滤、**状态文件断点续跑**（`-s=<状态文件>`；docs/user-guide/etl.md）。此前"平台无此工具"的判断作废。

因此 §3.2 的 `<batchJob>` 设计执行后端改为：**引用既有 import-db/export-db 配置文件**（变更体=配置引用而非新造作业引擎），迁移引擎只做编排/账本/锁/校验。

### 3.2 推荐模型：`<batchJob>` 变更（独立变更类型，同步持锁执行，后端=import-db/export-db）

```xml
<batchJob id="migrate-orders-2024" jobModel="batch/orders-2024.job.xml"
          dryRun="skip">
  <!-- 无 compensate：数据搬运输入输出可核对但不可自动逆——声明不可逆（缺省）；
       若作业可逆（如源表保留的镜像写入），显式提供 compensateBody -->
</batchJob>
```

语义设计（每条复用既有机制）：

| 设计点 | 方案 |
|--------|------|
| 执行模型 | **同步持迁移锁执行**：数据迁移窗口本身就该持锁；变更体=**import-db/export-db 配置引用**，经既有工具流式+并行执行（threadCount/concurrencyPerTable/batchSize/状态文件断点续跑均为既有能力），迁移外层只做账本前置校验 + 持锁 + 后置账本结算 |
| exactly-once | 账本行按**作业指纹**（jobModel checksum + 输入行数声明）guard；断点续跑：nop-batch 自身持久化 + 账本 ROLLBACK/DIRTY 语义衔接（作业中断 → DIRTY 交 repair，与 M4(b) 规则同构） |
| 进度上报 | 复用 WI20 事件面：chunk 完成事件（changeType=batchJob 载荷 + chunkIndex/total），不新增事件类型 |
| dry-run | 作业校验模式（输入源可达 + 目标 schema 匹配 + 行数预检），不搬运；`isDryRun=true` 注入 |
| 可逆性 | 缺省不可逆（ROLLBACK_IMPOSSIBLE 证据面含 batchJob）；可逆作业显式 compensate |
| 锁持有 | 分钟~小时级——**固有代价**（数据迁移窗口）；`upgradeLedger`/repair 同为先例（登记类 = LONG_COMMAND） |
| 超时/中断 | 作业幂等设计（作者契约）+ 账本 DIRTY 语义 + repair 重入 |

### 3.3 与 `<loadData>` 的分工

| | `<loadData>` | `<batchJob>` |
|--|--------------|--------------|
| 量级 | 千~万行（结构化参考数据） | 百万行+（业务数据搬运/转换/导出；既有工具流式+状态文件断点续跑） |
| 来源 | CSV 文件（迁移资源空间） | **既有 import-db/export-db 配置**（DB→DB、文件→DB、DB→文件导出；字段重命名/值转换/过滤内建） |
| 事务 | chunk 级 batch 提交 | 作业自身 chunk 事务 |
| 导出 | ❌（loadData 不做导出） | ✅（**export-db 既有能力**，走同一变更类型承载编排） |

**回答"导出"**：大批量**导出**经由 `<batchJob>` 承载（源=库、汇=文件/下游库），迁移引擎只负责编排与账本；引擎本体依旧不做导出内核。

### 3.4 dropAll 的产品裁定建议

不加入。Flyway `clean` 缺省禁用的先例 + 本引擎"演进不摧毁"的定位 + `rollback`/repair 已覆盖合法的破坏性需求。若未来环境重置成为真实高频诉求，独立评估带三重护栏的形态（见 §2.3.2）。写入 owner doc 定位声明即可（一行："引擎不提供 dropAll/clean 类环境销毁命令——环境重置属部署编排职责"）。

## 四、建议落地分期

| 期 | 内容 | 量级 | 理由 |
|----|------|------|------|
| **P-a** | `<loadData>` + `<sqlFile>`（同族三件套：外部资源引用/指纹 exactly-once/路径防护） | ≈ plan 2686 | 补齐对标缺口最大两项；机制同族一次建好 |
| **P-b** | `<batchJob>`（nop-batch 脚本调用，百万行） | ≈ plan 2685×1.5 | 依赖 nop-batch 作业面调研（作业模型/持久化/校验模式）；设计已在本报告 §三 |
| **P-c** | owner doc 定位声明（dropAll 不做）+ Deferred 登记（DB→DB diff、标签批量启停 watch） | 文档级 | 随任一计划顺带 |

均需独立 plan（migration.xdef 在 Protected 区，plan-first）+ 独立评审 + 分阶段执行 + 独立 closure audit（同既有纪律）。

## Open Questions（需 lead/用户裁定）

1. `<loadData>` 的 reversible 缺省：缺省**声明不可逆**（更安全，回滚时 ROLLBACK_IMPOSSIBLE 提示手工清理）还是缺省**按加载键范围生成 delete 补偿**（更方便但依赖键唯一性）？建议：缺省不可逆、显式 `<compensate>` 或 `deleteKey="..."` 声明可逆。
2. `<batchJob>` 是否进第一批（P-b）还是等 `<loadData>` 落地后按真实诉求启动？建议后者。
3. dropAll「刻意不做」的定位声明是否接受？
