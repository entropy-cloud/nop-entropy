# 45 使用面分析：读写分离 / 标准面与业务面 / 配置变量关联

> Plan Status: active
> Last Reviewed: 2026-12-24
> Source: ai-dev/design/nop-code/usage-analysis-design.md
> Related: ai-dev/plans/nop-code/37-n10-1-code-semantics-dsl.md, ai-dev/plans/nop-code/44-n71-llm-semantic-production-wiring.md

## Purpose

把"界面上配置的参数后台从未使用"从人工 grep 结论变成 nop-code 的可计算能力：为符号使用事实建立**方向（读/写）× 通道（前端/后端）× 性质（标准/业务/测试/观测）× 细节（读档位/写原因）**四维模型，新增 `CONFIG_VAR` 符号种类与配置键关联规则，并把定义位置的静态/运行时双源对账接入索引。验收场景 = 对 nop-app-erp 索引跑出分桶报告，`erp_sys_config` 被正确归类为 `CRUD_ONLY`（业务未使用），且配置键关联能对上 actuator 快照。

## Current Baseline

- `code/reference_kind` 字典与 `CodeUsageKind` 枚举已含 `READ`/`WRITE`，但**无任何生产者**（docs-for-ai/03-modules/nop-code.md 明确记载）。
- `NopCodeUsage` 实体已有 `kind/fileId/enclosingSymbolId/line/column/provenance/metadata` 全套字段（nop-code/model/nop-code.orm.xml:583-662），缺 `channel`/`nature` 列。
- `code-semantics` XDSL 基座已落地（xdef `/nop/code/schema/code-semantics.xdef`，规则引擎 `io.nop.code.core.semantics.CodeSemanticsEngine`，基线模型 `nop-code-meta/.../nop-baseline.code-semantics.xml`，N10.1/N10.2 交付），现有四类规则族：propertyMapping / stringPropPath / classFold / refactorPolicy。
- 模型符号适配器（xmeta→XDSL_META+FIELD、orm.xml→ORM_ENTITY+ORM_FIELD、xbiz→BIZ_METHOD）已落地（WI4）；资源依赖边 `BIZ_REF`/`ORM_REF`/`EXPR_REF`/`DELTA_OVERRIDE` 已落地（WI3/WI5/WI6/WI18）；对 nop-app-erp 实测 29,669 条边。
- 死面对拍已有静态清单 `DeadSurfaceStaticInventory` + 运行时账本 `DeadSurfaceBizModel`（observability-analysis-fusion WI5），入边计数目前不区分业务/标准。
- 配置侧事实（已核对源码）：`IConfigReference`/`DefaultConfigReference` 带 `SourceLocation`（nop-kernel/nop-api-core）；`Configs` 类模式如 `WfConfigs.CFG_WF_TRANSFER_MAX_BATCH = AppConfig.varRef(s_loc, "nop.wf.transfer.max-batch", Integer.class, 200)`；`beans.xml` 注入 `value="@cfg:nop.auth.enable-action-auth|false"`；`DefaultConfigProvider`（nop-core-framework/nop-config，DefaultConfigProvider.java:207）有 `getConfigReferences()`/`getStaticConfigValues()` 与启动日志 `nop.config.vars=`（逐键前置 `# <SourceLocation>` 行，同文件 ~196 行拼接）；actuator `config` 端点（P0）返回 `name/type/location/dynamic/staticValue/value/default`（ActuatorConfigCollector）。
- nop-app-erp 证据：`erp_sys_config` 表 UI 可增改但除 CRUD 脚手架外零读取（人工审计已确认）；service 层 `AppConfig.var` 调用 421 处。

## Goals

- `NopCodeUsage` 新增 `channel`/`nature` 一等列；READ 生产者输出读档位（REFERENCE/VALUE/DECISION），WRITE 生产者输出写原因（封闭词表）。
- `code-semantics` 新增 `usagePolicies` 规则族（通道判定、生成物 glob、标准动作、观测/测试限定），平台基线模型补充 Nop 规则；核心不硬编码任何框架名。
- `CONFIG_VAR` 符号种类 + 配置键关联提取器（Configs varRef / AppConfig.var / @InjectValue / beans.xml @cfg: / XLang cfg. / 配置文件键）。
- actuator config 快照导入 + 静态/运行时定义位置 drift 报告。
- 分桶查询与报告（BUSINESS_USED / MANUAL_CRUD_USED / CRUD_ONLY / UNREFERENCED），死面入边计数改为只累计 BUSINESS。
- 端到端：CLI 对 nop-app-erp 索引产出含诚实信封的分桶报告，`erp_sys_config` 实体字段命中 `CRUD_ONLY`。

## Non-Goals

- 全量跨过程污点分析；`DECISION` 档位跨过程只在查询期推导，不持久化。
- 反射/XLang 字符串分发的完备覆盖（登记 unresolved + 运行时账本缓解）。
- 配置源优先级语义的定义或复制（以 nop-config 为准）。
- 日志 `nop.config.vars` 的机器解析（生产输入只走 actuator 快照）。
- 删除建议：`CRUD_ONLY` 不产生"可删除"结论，不做 API 消费方分析。
- nop-app-erp 仓本身的任何修改。

## Scope

### In Scope

- `nop-code-core`：usage 事实模型（channel/nature/readDegree/writeReason 值对象）、`code-semantics.xdef` 增 `usagePolicies` 规则族、规则引擎扩展。
- `nop-code-lang-java`：字段 READ/WRITE 提取（JavaParser SymbolSolver），读档位判定（过程内 def-use），配置键提取（varRef/var/@InjectValue 字面量）。
- `nop-code-service`：usage 列落地（model-first ORM 变更 + codegen）、分类器（文件定性 × 通道 × 性质）、分桶查询、actuator 快照导入、死面入边口径改造、`NopCodeResourceGraph` 报告动作。
- `nop-code-meta`：`symbol_kind` 字典加 `CONFIG_VAR`、`reference_kind` 字典补 READ/WRITE 生产语义 label、ORM 模型变更。
- `nop-code-cli`：`usage-report` 命令（分桶报告 + 信封）与 `config-snapshot-import` 命令。
- 文档：`docs-for-ai/03-modules/nop-code.md` 使用面摘要、`ai-dev/design/nop-code/README.md` 索引行。

### Out Of Scope

- 其他语言适配器（TS/Go/Rust/C#/Python）的 READ/WRITE 生产者（登记为 successor）。
- actuator 端点本身的任何行为变更。
- 运行时触达账本（WI3）的采集面变更，只消费既有 `dataSource=full` 账本。

## Execution Plan

### Phase 1 - 模型与 DSL：usage 列 + usagePolicies 规则族 + CONFIG_VAR

Status: completed
Targets: `nop-code/model/nop-code.orm.xml`、`nop-code/nop-code-meta`（字典）、`nop-code/nop-code-core`（`io.nop.code.core.model`、`io.nop.code.core.semantics`）、`nop-code/nop-code-core/src/main/resources/_vfs/nop/code/schema/code-semantics.xdef`

- Item Types: `Feature | Decision`

- [x] ORM model-first：`NopCodeUsage` 增 `channel`(VARCHAR 20)、`nature`(VARCHAR 20) 列并建索引 `(indexId, channel)`、`(indexId, nature)`；`metadata` 约定键 `usage:v1` 下承载 `readDegree`/`writeReason`/`valueSource`（`nop-code/model/nop-code.orm.xml`，codegen 后同步 dao 实体）
- [x] `symbol_kind` 字典加 `CONFIG_VAR`（值 112，label 配置变量）——**修改顺序固定**：(a) 改 `nop-code/model/nop-code.orm.xml` 内联 `<dict name="code/symbol_kind">`（唯一事实源），(b) 跑 codegen 同步生成 `nop-code-meta` 下 `symbol_kind.dict.yaml`（生成物，禁手改），(c) 枚举加值；`reference_kind` 字典 READ/WRITE 项 label 补充"含档位/原因于 metadata.usage:v1"口径说明（同顺序）
- [x] `code-semantics.xdef` 增 `usagePolicies` 包装集合：`usagePolicy(id, framework)`，子元素 `channels`（fileGlob→channel）、`generatedGlobs`（glob 列表）、`standardActions`（bizAction 名称模式列表，含基类继承匹配声明）、`observationExcludes`（fileGlob/call 模式→TEST/OBSERVABILITY 限定）、`readDegrees`（call 上下文→REFERENCE/VALUE/DECISION 映射）（偏差①：未加 framework 属性——规则 id 已承载命名空间，与 §4.2 命名空间隔离机制同源，免冗余；偏差②：observationExclude 唯一键定为 `id` 而非 `role`——xdef key-attr 唯一性约束下同 role 需多条规则声明，`id` 作键 + role 降为值域校验属性）
- [x] `CodeSemanticsParser`/`CodeSemanticsModel`/`CodeSemanticsEngine` 支持 usagePolicies 解析与应用（结构非法 fail-closed，沿用既有解析器纪律）（偏差③：本 Phase 交付解析与模型承载；"应用"经 `CodeSemanticsEngine.getModels()` 供 Phase 2/3 消费，引擎本体零改动）
- [x] `nop-baseline.code-semantics.xml` 补 Nop 基线 usagePolicy：`**/*.view.xml|**/*.page.yaml|**/*.xjs`→FRONTEND、`*.java|*.xpl|*.xlib`→BACKEND、生成物 glob `**/_gen/**` 与 `_` 前缀、观测排除（日志/actuator/诊断调用模式）
- [x] 单元测试：xdef 校验（非法结构抛错）、Delta 覆盖 usagePolicy、基线模型装载、CONFIG_VAR 枚举/字典一致性

Exit Criteria:

- [x] `NopCodeUsage` 实体经 codegen 生成含 `channel`/`nature` 列与两个新索引（nop-code-dao 无测试目录，不新增；实体装载验证落在 Phase 3 的 service 测试面）（codegen 经 nop-ib meta-precompile/meta-crud-api 任务执行，dao/api 实体与 `_NopCodeUsage.xmeta` 已再生）
- [x] 字典三源一致性断言：orm.xml 内联 dict、codegen 生成的 `symbol_kind.dict.yaml`、`CodeSymbolKind` 枚举三处均含 `CONFIG_VAR(112)`（focused test：`TestSymbolKindDictConsistency` PASS）
- [x] `usagePolicies` 规则可装载、可 Delta 覆盖、非法结构 fail-closed，focused tests 全绿（`TestUsagePolicyDslLoading` PASS；core 模块 226 tests 0 failed）
- [x] 基线模型对 Nop 约定的声明与 `usage-analysis-design.md` §3.4 逐条一致（人工核对记录进日志）（service 模块 470 tests 仅 2 个与本计划无关的既有失败，基线模型在全部测试装载成功）
- [x] **无静默跳过**：规则解析失败路径抛异常而非静默忽略（4 个 broken fixture 分别钉住 channel/role/degree 值域越界与 exclude 缺上下文，均断言 IllegalArgumentException）
- [x] owner doc：`ai-dev/design/nop-code/platform-semantics-design.md` §3.1 规则族清单增补 usagePolicies 一行
- [x] `ai-dev/logs/` 执行日（MM-DD.md）条目已更新

### Phase 2 - 生产者：Java 字段读写提取与读档位判定

Status: planned
Targets: `nop-code/nop-code-lang-java/src/main/java/io/nop/code/lang/java/analyzer/JavaFileAnalyzer.java`、新增 config 提取器（同模块）

- Item Types: `Feature`

- [ ] Java READ/WRITE 生产者：字段访问（`obj.field`）与 accessor 调用（经 propertyMapping 归一后的 PROPERTY 符号）产出 `CodeUsage(kind=READ|WRITE)`，enclosingSymbol/file/line/column齐备；声明处字段初始化产 WRITE(DECLARATION_DEFAULT)
- [ ] 读档位判定（过程内）：复用/扩展数据流阶段 1 的 def-use 事实——值到达 if/switch/比较/算术/断言→DECISION；被赋值/传参/返回/打印→VALUE；仅出现在注解/声明/导入→REFERENCE；metadata.usage:v1 写 `readDegree`
- [ ] 观测限定：日志调用（`LOG.*`）与诊断 API 参数中的读取标 `OBSERVABILITY` 限定词（值来源仍记录）
- [ ] 配置键提取器：`AppConfig.varRef(loc, "literal", ...)` → CONFIG_VAR DEFINE + WRITE(DECLARATION_DEFAULT)；`AppConfig.var("literal")` → READ(VALUE)；`@InjectValue("@cfg:key|default")` → READ(VALUE)+WRITE(INJECTION)；非字面量键 → NopCodeUnresolvedRef(reason=dynamic-config-key)
- [ ] 写原因标注：`assignConfigValue`/`updateConfigValue`/`reset` 调用点 → WRITE(PROGRAMMATIC，TEST_OVERRIDE 按文件定性)；生成器产物文件（usagePolicy.generatedGlobs 命中）→ WRITE(GENERATION)
- [ ] 同 site 聚合口径（写原因/档位合并规则）：同唯一键 `(indexId,symbolId,fileId,kind,line,column)` 的多条 usage 聚合为一行——readDegree 取最高档（REFERENCE<VALUE<DECISION），writeReason 合并为去重列表，provenance 按 `EdgeProvenance` 确定性强度取最强（AST_EXTRACTION/SYMBOL_SOLVER > FRAMEWORK_INFERENCE > HEURISTIC；MANUAL 仅由 Phase 3 分类器写入，聚合时保留不覆盖），flags 按 or 合并；聚合实现在 Phase 3 持久化项落地（`saveFileResultInSession` 前），本 Phase 生产者按聚合口径输出 metadata
- [ ] 单元测试：读档位三分档各至少 1 个正例 + 边界（日志读取=REFERENCE+OBSERVABILITY；条件分支=DECISION）；配置键四类关联源各 1 正例 + 非字面量键落 unresolved；生成文件 WRITE 归 GENERATION；同 site 多档位聚合（同方法同一行先 VALUE 后 DECISION → 单行 DECISION）

Exit Criteria:

- [ ] JavaFileAnalyzer 对含字段读写/配置键的 fixture 产出正确 usage 集（focused test 断言 kind/channel/nature/readDegree/writeReason 逐字段）
- [ ] 非字面量配置键 100% 落 `NopCodeUnresolvedRef`（测试断言），零静默丢弃
- [ ] `DECISION` 判定仅在单方法体内成立（跨方法 fixture 断言不产 DECISION）
- [ ] **接线验证**：usagePolicies 的 readDegrees 映射在分析器运行时确实被消费（测试内断言改变规则→档位变化）
- [ ] **无静默跳过**：无法判定档位的读取默认 REFERENCE 并在 metadata 标 `degreeIndeterminate=true`，不丢事件
- [ ] **无唯一键冲突（producer 级）**：同一 fixture 产生同 site 同 kind 多条事件时，生产者输出的 metadata 已按聚合口径合并（断言 metadata 中 readDegree 取最高、writeReason 去重）；落库级行数断言归 Phase 3 exit
- [ ] `~/nop-ib/bin/ib-run test --paths nop-code/nop-code-lang-java/<变更测试文件> --json` 通过（构建/测试一律走 nop-ib 服务）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 分类与查询：通道/性质落地、分桶报告、死面口径

Status: planned
Targets: `nop-code/nop-code-service/src/main/java/io/nop/code/service/`（`impl/CodeIndexService` 持久化路径、新增 `usage` 包）、`nop-code/nop-code-service/.../reconcile/DeadSurfaceStaticInventory.java`、`nop-code/nop-code-web`（BizModel 查询动作）

- Item Types: `Feature | Fix`

- [ ] 持久化：`saveFileResultInSession` 写入 usage 时按 usagePolicies 分类填充 channel/nature（文件定性：generatedGlobs 命中→flags.generated；观测/测试命中→nature 对应值；其余 BACKEND/FRONTEND + STANDARD/BUSINESS 按引用目标与动作匹配），并执行 Phase 2 定义的同 site 聚合口径
- [ ] MANUAL 口径落地：`provenance` 字典已有 MANUAL 值（`code/provenance` dict 与 `EdgeProvenance` 枚举均已含，无需新增字典项）；分类器规则——usage 产自**非生成物**文件且引用目标为标准面动作/部件（standardActions/generatedGlobs 判定）→ `nature=STANDARD` + `provenance=MANUAL`（手写 Delta 对标准面的定制）；产自生成物 → provenance 按提取器原值。MANUAL_CRUD_USED = 存在 MANUAL 使用且无 BUSINESS 使用
- [ ] 死面入边口径修复（Fix）：`DeadSurfaceStaticInventory` 入边计数只累计 `nature=BUSINESS` 的引用；STANDARD/TEST/OBSERVABILITY 单列计数不并入
- [ ] 查询动作：`NopCodeSymbol__getUsageSummary(indexId, targetSymbolId)`（按 direction/channel/nature/readDegree 聚合）与 `NopCodeResourceGraph__getUsageBuckets(indexId, kindFilter, limit)`（四桶清单 + 每桶计数 + 诚实信封 unresolvedCount/heuristicCount/provenComplete）；limit 包络沿用 `nop.code.resource-index.query-limit` 惯例（fail-fast，不截断）
- [ ] CONFIG_VAR 纳入死面三态对拍（touched/untouched/deadWithInbound）
- [ ] `nop-code-web` action-auth 资源为两个新查询动作补权限项
- [ ] 单元测试：分桶判定四桶各 1 正例（含 MANUAL_CRUD_USED 的手写标准面定制用例）；死面入边排除 STANDARD 引用（改造前后的行为差异用断言钉住）；信封 provenComplete=false 当 unresolved>0

Exit Criteria:

- [ ] 四桶判定与设计 §3.4 表格逐条一致（focused tests 断言）
- [ ] **无唯一键冲突（落库级）**：同一 fixture 同 site 同 kind 多条事件经聚合后落库成功，`uk_usage_unique` 无冲突且行数/合并结果符合聚合口径（focused test 断言，承接 Phase 2 producer 级断言）
- [ ] MANUAL 口径经落库验证：非生成物文件 × 标准面目标的使用落 `nature=STANDARD` + `provenance=MANUAL`（focused test）
- [ ] 死面入边计数只含 BUSINESS（Fix 有 before/after 对照测试）
- [ ] 两个查询动作经 GraphQL 可调（BizModel 测试），权限资源文件含对应条目
- [ ] **无静默跳过**：limit 非法/超限 fail-fast 抛错码，不静默截断
- [ ] `~/nop-ib/bin/ib-run test --paths nop-code/nop-code-service/<变更测试文件> --json` 通过
- [ ] owner doc：`docs-for-ai/03-modules/nop-code.md` 增使用面查询与分桶口径摘要（≤3 行级，链接 owner 设计）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - 运行时对账与 CLI：actuator 快照导入 + usage-report 命令

Status: planned
Targets: `nop-code/nop-code-service`（快照导入）、`nop-code/nop-code-cli`（命令族）

- Item Types: `Feature`

- [ ] `config-snapshot-import`：输入 actuator `config` 端点 JSON 快照（name/type/location/dynamic/staticValue），按 extractorId=`config-snapshot-v1` 写入 CONFIG_VAR 定义位置事实（复用外部 store 导入的原子替换/上限/fail-fast 惯例，上限沿用 `nop.code.resource-index.max-edges` 同族配置）
- [ ] drift 报告：`NopCodeResourceGraph__getConfigDrift(indexId)` 输出 STATIC_ONLY/RUNTIME_ONLY/LOCATION_MISMATCH/TYPE_MISMATCH 四类清单 + 计数（查询包络同 Phase 3 limit 惯例）
- [ ] CLI `usage-report --index-id <id> [--bucket <b>] [--out <path>]`：输出分桶报告 JSON（含诚实信封）；CLI 契约（stdout 单载荷/退出码 0/1/2）遵循 nop-code-cli-design.md
- [ ] 单元测试：快照导入幂等（二次导入原子替换）、drift 四类各 1 fixture、CLI stdout/退出码契约

Exit Criteria:

- [ ] 快照导入与 drift 报告 focused tests 全绿；非字面量/缺字段快照行 fail-fast 或显式登记，不静默丢弃
- [ ] CLI `usage-report` 对内存库 fixture 端到端产出含信封报告（**端到端验证**：索引→分析→分类→报告全链路一条命令跑通）
- [ ] **接线验证**：快照导入的定义位置事实确实参与 drift 判定（导入前后 drift 结果差异断言）
- [ ] `~/nop-ib/bin/ib-run test --paths nop-code/nop-code-cli/<变更> nop-code/nop-code-service/<变更> --json` 通过
- [ ] owner doc：`docs-for-ai/03-modules/nop-code.md` CLI 命令族表增补两命令
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - 验收：nop-app-erp 实测闭环

Status: planned
Targets: 只读消费 `/Volumes/data2/app/nop-app-erp`（索引对象），交付物在本仓（测试 fixture + 验收记录）

- Item Types: `Proof`

- [ ] 构造 nop-entropy 内自包含验收 fixture（仿 ERP 结构：配置实体 + UI 页面 + `Configs` 类 + beans.xml + 观测读取），不依赖外部仓即可回归
- [ ] 对 nop-app-erp 真实索引重跑（resource-deps + 全量 usage 分析），`usage-report` 产出并留档到执行日志：`erp_sys_config` 实体字段命中 `CRUD_ONLY`、`AppConfig.var` 调用点命中 READ(VALUE)+、`Configs` 键与 actuator 快照 drift 清单
- [ ] 与已有人工审计结论对拍：死参数判定一致（erp_sys_config 为死配置面），新增区分（CRUD_ONLY vs UNREFERENCED）不与人工结论矛盾
- [ ] 验收记录（含信封字段、drift 计数）写入执行日志；不一致项逐条解释或转为 follow-up

Exit Criteria:

- [ ] 自包含 fixture 经 focused tests 复现四桶判定与配置关联（**端到端验证**：`~/nop-ib/bin/ib-run test --paths <验收 fixture 测试文件> --json` 退出码 0）
- [ ] nop-app-erp 实测报告留档：`erp_sys_config` = CRUD_ONLY、信封字段如实（heuristic 边计数 >0 → provenComplete=false）
- [ ] 与人工审计对拍结论写入 `ai-dev/logs/`，无未解释矛盾
- [ ] No owner-doc update required（验收不改变契约；若实测暴露契约缺口则按 Fix 回流对应 Phase）

## Closure Gates

- [ ] 所有 in-scope confirmed live defects 已修复（含死面入边口径 Fix）
- [ ] 所有 in-scope confirmed contract drifts 已收敛
- [ ] 行为/契约结果已达成：READ/WRITE 生产者 + 四维分类 + 配置关联 + drift 报告 + 分桶报告全部落地
- [ ] 必要 focused verification 已完成（Phase 1-4 各自 focused tests + Phase 5 端到端）
- [ ] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [ ] 受影响 owner docs 已同步（platform-semantics-design.md 规则族清单、docs-for-ai/03-modules/nop-code.md、ai-dev/design/nop-code/README.md 索引）
- [ ] 独立子 agent closure-audit 已完成并记录证据
- [ ] **Anti-Hollow Check**：closure audit 已验证（a）usagePolicies 规则→分析器→持久化→查询→报告的调用链在运行时连通；（b）无空方法体/静默跳过/no-op
- [ ] `~/nop-ib/bin/ib-run check --paths <变更文件> --json` 通过（构建验证走 nop-ib 服务，AGENTS.md Commands 约定）
- [ ] focused tests：`~/nop-ib/bin/ib-run test --paths nop-code/nop-code-core/<变更> nop-code/nop-code-lang-java/<变更> nop-code/nop-code-service/<变更> nop-code/nop-code-cli/<变更> --json` 退出码 0
- [ ] checkstyle / 代码规范检查通过
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code-core --severity high`、`--module nop-code-lang-java ...`、`--module nop-code-service ...`、`--module nop-code-cli ...` 逐模块退出码 0（变更面覆盖四模块 + dao/meta 纯生成物）
- [ ] doc link checker：`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0

## Deferred But Adjudicated

### 其他语言适配器 READ/WRITE 生产者（TS/Go/Rust/C#/Python）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 验收场景（nop-app-erp 为 Java 后端 + XML/前端模型）不依赖非 Java 适配器；生产者模式已在 Phase 2 定型，扩展是机械后续
- Successor Required: `yes`
- Successor Path: 新 plan（nop-code 45 后续，编号顺延）

### 日志 `nop.config.vars` 机器解析

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: actuator 快照是生产输入契约，日志格式非契约；仅作人工诊断，导入面不受影响
- Successor Required: `no`
- Successor Path: 无

## Non-Blocking Follow-ups

- usage 摘要的 GraphQL 分页游标化（当前 limit fail-fast 包络已够验收场景）
- drift 报告接入图工作台前端视图（后端数据面已含于 Phase 4）

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:

Follow-up:
