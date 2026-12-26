# nop-data-bundle Roadmap — 业务数据包（选择 / 闭包 / 重映射 / 校验）

> Last updated: 2026-12-21
> 位置：`ai-dev/backlog/`
> 设计基线（规范文档，当前结论的唯一来源）：`ai-dev/design/nop-data-bundle-design.md`
> 相关契约：`docs-for-ai/03-runbooks/fixture-bundle.md`、`docs-for-ai/03-modules/nop-batch.md`、`docs-for-ai/03-modules/nop-task.md`
> 相邻 roadmap：`ai-dev/backlog/nop-etl-platform-completion-roadmap.md`（物理 ETL 面）

## Purpose

把「业务上自洽的数据子集」在环境之间安全搬运：按业务根选择、沿 ORM 关系闭包、区分主数据与业务数据、可重映射身份、可声明历史深度、可脱敏、可校验、可回滚、可审计。

本 roadmap 只编排工作项与里程碑，不写实现细节，也不复制设计结论。每个 WI 由独立执行计划承载（`ai-dev/plans/00-plan-authoring-and-execution-guide.md`）；设计决策见 `ai-dev/design/nop-data-bundle-design.md`。

## 范围硬边界

改动须先改本节。

**做：**

- 基于 Nop ORM 模型的业务子集导出/导入（EQL/QueryBean，不承诺跨方言回放）。
- 计划 DSL（导出选择 / 导入策略）及其到 nop-task + nop-batch 的展开。
- 闭包规划、分层、身份映射、导入账本、校验、审批、审计、包完整性。
- 域注册表（闭包角色、业务键、历史 tier、归属表达式、派生/校验 bean）。
- 测试准备、诊断取证、工单包、脏库对账、选择性恢复、归档回放、组织拆分等场景的通用底座。

**不做：**

- 物理备份/灾难恢复（`pg_dump`/xtrabackup/binlog 域）。
- 物理分片搬迁（`nop-orm-migration`，见 `docs-for-ai/02-core-guides/data-migration.md`）。
- 外部系统连接器/协议适配（银行流水、EDI 等属业务交换域，可复用数据面但不共用 bundle 计划模型）。
- 任意 SQL/JDBC 表级导出（`nop-batch-exp` 已覆盖）。
- 跨方言精确回放（H2 测试库之外不承诺；导入不得依赖裸方言 SQL）。
- 重建已逻辑删除行作为默认行为。
- 第二套运行状态机（复用 `nop_task_instance` / `nop_batch_task`）。
- 完整 BI/报表或管理后台产品（只做最小运维入口）。

## Evidence Ledger

每行为载荷事实，带 `file:line` 或可复核口径。量级统计来自对 `nop-app-erp/module-*/model/*.orm.xml` 的脚本静态统计；原始声明含跨模块重复，**运行时以合并后的 IOrmModel 为准**。

| # | 事实 | 证据 |
|---|------|------|
| 1 | `nop-batch-exp` 提供表级导出/导入工具，入口为 CLI；支持表/字段/filter/SQL 选择、多种格式、线程并发、状态文件续跑 | `nop-batch/nop-batch-exp/src/main/java/io/nop/batch/exp/ExportDbTool.java:69`、`ImportDbTool.java:72`；`nop-runner/nop-cli-core/.../CliExportDbCommand.java`、`CliImportDbCommand.java` |
| 2 | `nop-batch-biz` 提供单实体查询导出（filter/orderBy、GraphQL 选择集、CSV/XLSX、导出字段权限） | `nop-batch/nop-batch-biz/src/main/java/io/nop/batch/biz/importexport/DefaultBizEntityExporter.java:36-61`、`BizExportHelper.java` |
| 3 | `nop-batch-biz` 的通用实体导入是占位，调用即抛 | `DefaultBizEntityImporter.java:13-23` |
| 4 | `nop-batch-biz` 依赖 `nop-biz`、`nop-batch-orm`、`nop-report-core`、`nop-ooxml-xlsx` | `nop-batch/nop-batch-biz/pom.xml` |
| 5 | `nop-autotest-core` 是测试域依赖（nop-orm、nop-ioc、h2、junit 等），不应成为生产依赖 | `nop-autotest/nop-autotest-core/pom.xml` |
| 6 | 夹具包已实现分层导入语义（base 对账、payload 重映射、FK 改写、悬空拒绝、列指纹、系统表拒绝）；导入为内存逐行。已有 manifest/zip 之外的测试级 manifest.json5 契约 | `nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/bundle/FixtureBundleImporter.java:100-106,146,150-181,209-360`；`docs-for-ai/03-runbooks/fixture-bundle.md` |
| 7 | `nop-batch` 的 `orm-reader` 为 keyset 分页，并可自动追加分区过滤 | `nop-batch/nop-batch-orm/src/main/java/io/nop/batch/orm/loader/OrmQueryBatchLoaderProvider.java:128,143` |
| 8 | `orm-writer` 的赋值 helper 复制实体全部模型列；consumer 忽略 `saveEntity` 返回值，不对外回传新 ID | `nop-batch/nop-batch-orm/src/main/java/io/nop/batch/orm/support/OrmBatchHelper.java`、`nop-batch/nop-batch-orm/src/main/java/io/nop/batch/orm/consumer/OrmBatchConsumer.java` |
| 9 | batch 任务级 `saveState` 对 orm/jdbc reader 不推进 `completedIndex`；Excel reader 全表物化且缺省上限 20 万行 | `docs-for-ai/03-modules/nop-batch.md:267-269,335` |
| 10 | nop-task 的 `loop`/`fork` items 不持久化，恢复时由 `itemsExpr` 重算 | `docs-for-ai/03-modules/nop-task.md:73` |
| 11 | nop-task 可通过 `batch:Execute` 宏内嵌批任务；`customType` 支持 `<TagName>-generator` 在加载期展开节点 | `nop-batch/nop-batch-dsl/src/main/resources/_vfs/nop/batch/xlib/batch.xlib:11-60`；`nop-task/nop-task-core/src/main/java/io/nop/task/builder/TransformCustomStepHelper.java` |
| 12 | `nop_task_instance` 已有 `bizKey/bizObjName/bizObjId/jobInstanceId` 等业务关联列；`nop_batch_task` 有 `UK(taskName,taskKey)` | `nop-task/model/nop-task.orm.xml:181-216`；`nop-batch/model/nop-batch.orm.xml:131-134` |
| 13 | ORM 序列 ID 生成只在属性为空时发生，显式 ID 会被保留 | `nop-persistence/nop-orm/src/main/java/io/nop/orm/id/OrmEntityIdGenerator.java:89-104` |
| 14 | 字段级变更日志保留期缺省 90 天，可配置 | `nop-sys/nop-sys-dao/src/main/java/io/nop/sys/dao/NopSysDaoConfigs.java:46` |
| 15 | ERP 数据权限按域聚合，且运行期双层开关缺省关闭 | `nop-app-erp/app-erp-all/src/main/resources/_vfs/nop/main/auth/app.data-auth.xml:1-20`（`nop-app-erp` 为独立仓库根）；`docs-for-ai/03-modules/nop-auth.md` |
| 16 | ERP 模型量级：368 个唯一实体名、1096 to-one、112 to-many；主数据汇点 `ErpMdOrganization` 去重后 to-one 入度 216；367 逻辑删除、368 version、0 tenant、0 revision；9 个 `stdDomain="file"` 列；6 个 finance 实体声明 `audit`；名称含 Log 的 19 个中真正日志类 12 个；176 个实体有 `code`、361 个有唯一键/索引 | 脚本静态统计（2026-12-21），口径与方法见 `ai-dev/analysis/2026-12/2026-12-21-business-data-import-export-nop-task-batch.md` §2.1；运行时以合并模型为准 |
| 17 | `nop_file_record` 是带逻辑删除的 ORM 实体，附件引用落在业务表的 `stdDomain="file"` 列 | `nop-file/model/nop-file.orm.xml:27-29` |
| 18 | `ErpMdOrganization` 有自引用 `parentId`，导入存在 FK 环 | `nop-app-erp/module-master-data/model/app-erp-master-data.orm.xml:1094,1106` |

## Current Baseline

已存在：

- `nop-batch`：chunk 引擎、loader/processor/consumer、事务档位、重试/跳过、`historyStore`、分区派发、文件/ORM/JDBC 读写、任务状态与账本保留。
- `nop-task`：图/循环/并行/子任务/挂起/重试/超时/限流/断点续跑，`batch:Execute` 集成。
- `nop-job`：cron、分布式 worker、cancel/rerun、分片。
- `nop-wf`：审批；`nop-file`：文件存储；`nop-sys`：序列/编码/变更日志/事件；`nop-auth`：操作与数据权限。
- `nop-batch-exp`：表级导出/导入。
- `nop-batch-biz`：单实体导出；导入占位。
- `nop-autotest` fixture-bundle：分层、业务键对账、ID 重映射的语义原型（测试域）。
- `nop-orm-migration`：物理搬迁。

主要缺口：

- 无「业务根 → 关系闭包」规划器。
- 无生产级 ID 映射存储与行级导入账本。
- 无通用导入实现。
- 无生产级 bundle manifest/zip 契约与结构化缺口声明（测试夹具已有测试级 manifest）。
- 无域级派生重算/校验 SPI。
- 无业务数据包的审批、环境声明、包签名/加密。
- 夹具包语义困在 test scope，且为内存逐行。

## Work Item Status

> 本文件唯一动态状态块。勾选 = 独立 closure audit 通过；未勾选 = `todo`（无计划），起草 plan 并通过 draft review 后标注 `planned`。WI 编号全文件递增不重排；**deps 是唯一并行屏障**。每个 WI 以独立 plan 承载。设计结论一律链接 `ai-dev/design/nop-data-bundle-design.md`，不在 WI 正文复制。

### M0 — 契约与骨架

- [ ] WI0 计划/策略/清单契约 v1 + golden sample：`bundle.xdef` 三个根（plan、policy、entityBundle）、manifest 数据契约校验器与 canonical CSV 契约；golden zip 样例；前向兼容与 fail-fast 规则（设计 §3.4、§3.5）。（Deliverable: schema + validator + golden sample；deps: 无；Item Type: Contract）
- [ ] WI1 `nop-data-bundle` 模块骨架：Maven 子模块（先单模块）、包结构、依赖方向守卫（引用设计 §3.2 的唯一依赖清单，不复制清单）、beans 装配。（Deliverable: 可编译骨架 + 依赖守卫测试；deps: WI0；Item Type: Scaffold）
- [ ] WI2 域注册表 schema + 覆盖门 + 首批域：`*.bundle.xml` xdef；枚举全部实体、全部关系（to-one + to-many）与全部 `stdDomain="file"` 列的覆盖检查（未分类即失败）；master-data / sales / purchase / inventory 四域先落地（设计 §3.6）。（Deliverable: xdef + coverage test + 四域注册表；deps: WI0；Item Type: Feature）

### M1 — 只读导出垂直切片

- [ ] WI3 闭包规划器：root 展开、去重、落盘工作清单、上限与截断、provenance、边界实体解析（设计 §3.6）。（Deliverable: 规划器实现 + 单测；deps: WI2；Item Type: Feature）
- [ ] WI4 单实体批导出：自定义 loader 读工作清单、投影/脱敏 processor、流式 CSV consumer、每实体独立 taskKey 与错误隔离（设计 §3.9）。（Deliverable: batch 导出组件 + DSL 样例；deps: WI3；Item Type: Feature）
- [ ] WI5 manifest / zip / seal 与只读工作区：文件清单与 hash、结构化 gaps、summary、planHash/registryVersion、确定性排序、解包限制（设计 §3.4、§3.5）。（Deliverable: 包写入/校验实现 + zip 样例；deps: WI4；Item Type: Feature）
- [ ] WI6 `bundle:Execute` 展开器：plan DSL → 固定 task 骨架；工作清单物化；策略模型加载；task 模型热更新（设计 §3.5.1）。（Deliverable: `bundle.xlib` + generator + task 样例；deps: WI3、WI5；Item Type: Feature）
- [ ] WI7 只读诊断导出 E2E：按单据业务键、按用户+时间窗两条路径；10 万行规模；内存有界；越权与敏感列断言；产物可重放（设计 §3.13、§3.14）。（Deliverable: E2E 测试 + 规模基线；deps: WI6；Item Type: Proof）

### M2 — 导入基础（空库优先，脏库对账同验）

M2 的附件范围：file 列在 M2 置空或整体排除并在报告记录；file 层完整处理在 M5（WI21）。

- [ ] WI8 ID 映射存储 + 行级导入账本 + 工作区：目标库账本表、唯一约束、文件投影、与业务行同事务（设计 §3.8）。（Deliverable: 映射存储 + 行账本 + 工作区 + 测试；deps: WI1、WI5；Item Type: Feature）
- [ ] WI9 base 对账与 payload 重映射 consumer：base find-or-insert 不覆盖；payload 剥 PK/改写 FK/悬空拒绝；自建 consumer 回写新 ID（设计 §3.7、§3.9）。（Deliverable: 两个 batch consumer + 单测；deps: WI6、WI8；Item Type: Feature）
- [ ] WI10 行归一化与冲突模式：insert/update 的 version 与审计列语义、每表冲突模式（设计 §3.10）。（Deliverable: normalizer + 冲突策略 + 测试；deps: WI9；Item Type: Feature）
- [ ] WI11 历史层导入与 FK 环处理：按 tier 导入历史；可空 FK 两阶段/fix-up；不可空环显式失败（设计 §3.11、§3.9）。（Deliverable: history stage + fix-up pass + 测试；deps: WI9、WI10；Item Type: Feature）
- [ ] WI12 结构级校验、错误报告与回滚：行数/列指纹/FK 闭包/UK 冲突；错误 CSV；按账本逆拓扑回滚（设计 §3.8、§3.12）。（Deliverable: verifier + rollback + 错误报告；deps: WI10、WI11；Item Type: Feature）
- [ ] WI13 导入策略 DSL + 作业账本 + 审批门 + 重入：薄账本、稳定 taskKey/attempt、条件更新闸门、跨进程 fencing；副作用抑制开关验证（无开关则 `SUPPRESS` 不可用、含事件实体导入拒绝，并登记 nop-orm/nop-sys 的 plan-first 后继）（设计 §3.5、§3.8、§3.9）。（Deliverable: job ledger + policy DSL + 注册表版本比对 + 并发测试；deps: WI8、WI12；Item Type: Feature）

### M3 — 派生数据与域校验

- [ ] WI14 域级重算 SPI + 首批域：按聚合根拓扑序；sales/purchase/inventory；包内值与重算值差异报告（设计 §3.12）。（Deliverable: SPI + 三域实现 + 差异报告；deps: WI13；Item Type: Feature）
- [ ] WI15 验证器 SPI：结构/业务/抽样三级；VERIFY 失败不得进入 `COMPLETED`；域不变量清单（设计 §3.12）。（Deliverable: verifier SPI + 报告 + 三域实现；deps: WI14；Item Type: Feature）
- [ ] WI16 激活阶段：显式 allowlist 的 BizModel action；独立事务；激活账本与幂等，`activationStatus` 单列（设计 §3.12）。（Deliverable: activation step + allowlist + 激活账本 + 测试；deps: WI15；Item Type: Feature）

### M4 — 生产治理

- [ ] WI17 审批、环境声明与权限：权限资源、环境指纹与 `allowImport`、生产审批、导出水印与访问审计（设计 §3.14；生产目标不允许审批豁免）。（Deliverable: 权限 + 审批 + 环境门 + 审计；deps: WI13；Item Type: Feature）
- [ ] WI18 PRESERVE_ID 恢复 + 序列栅栏 + 写门：保留 ID、序列对齐（验证缓存失效机制后才自动 apply）、写停止门、恢复审批（设计 §3.7、§3.13；写门须全程续租，租约丢失即中止）。（Deliverable: preserve 模式 + 序列栅栏 + 写门 + 测试；deps: WI16、WI17；Item Type: Feature）
- [ ] WI19 包安全与保留：静态加密、签名、密钥托管、TTL/法务保留、下载授权（设计 §3.4、§3.14；含解包路径/大小/压缩比限制）。（Deliverable: 加密封装 + 签名 + 密钥托管 + 保留策略；deps: WI5；Item Type: Feature）
- [ ] WI20 调度与运维入口：`nop-job` 周期导出/归档、cancel/rerun、最小管理端入口（bundle 面）（设计 §3.15；重跑用持久化 keyset 游标或从头重跑，不依赖 completedIndex）。（Deliverable: job 配置 + 管理入口 + E2E；deps: WI17；Item Type: Feature）

### M5 — 场景扩展

- [ ] WI21 版本/快照/变更日志层与附件文件：`version`/`change-log` 证据层（change-log 只读导出）、`file` 层对象与 file id 重映射（设计 §3.11）。（Deliverable: history/file 层导入导出 + 测试；deps: WI15、WI19；Item Type: Feature）
- [ ] WI22 归档与按需回放：已关闭期间导出到归档库、按需导回、只读/保留已删状态模式（设计 §3.11、§3.13）。（Deliverable: archive profile + replay + 测试；deps: WI18；Item Type: Feature）
- [ ] WI23 组织拆分/合并：按组织选择、主数据去重、跨组织引用、目标组织重映射（设计 §3.6、§3.7）。（Deliverable: org split profile + 测试；deps: WI18；Item Type: Feature）
- [ ] WI24 双环境对账与放大数据：同一切片两环境导出比对；按分布放大并脱敏的压测数据（设计 §3.13）。（Deliverable: reconcile 工具 + 放大 profile + 测试；deps: WI15；Item Type: Feature）

### Cross-Cutting

- [ ] WI25 文档收口：nop-data-bundle 的 docs-for-ai 模块文档（待创建）、`INDEX.md` 路由、`source-anchors.md`、owner doc 与设计对齐。（Deliverable: 文档变更；deps: WI7、WI13、WI21、WI24；Item Type: Docs）
- [ ] WI26 性能与规模基线：10 万 / 100 万 / 1000 万行的导出导入时间、内存、磁盘、映射规模；回归门槛（设计 §3.16）。（Deliverable: benchmark + 基线表；deps: WI7、WI13、WI21、WI22；Item Type: Proof）
- [ ] WI27 安全审查：默认拒绝敏感列、行级权限应用状态、包加密签名、日志与错误不含明文敏感值、导入目标环境白名单（设计 §3.14）。（Deliverable: 审查报告 + 修复项；deps: WI17、WI18、WI19、WI21、WI22；Item Type: Audit）

- ★ **Milestone M0：契约与骨架就绪**（WI0–WI2 完成）
- ★ **Milestone M1：只读导出可用**（WI3–WI7 完成）
- ★ **Milestone M2：空测试库导入闭环**（WI8–WI13 完成）
- ★ **Milestone M3：派生与校验可信**（WI14–WI16 完成）
- ★ **Milestone M4：生产治理可用**（WI17–WI20 完成）
- ★ **Milestone M5：场景扩展完成**（WI21–WI24 完成）
- ★ **Milestone：文档、性能、安全收口**（WI25–WI27 完成）

## Milestone Exit Criteria

- **M0**：plan/policy/manifest 契约有校验器与 golden sample；模块可编译且依赖守卫通过；四域注册表覆盖门在 CI 中对未分类实体/关系 fail-closed。
- **M1**：给定一张销售订单的业务键，包内所有 to-one 引用可解析；给定用户+时间窗，行级权限状态被记录、敏感列被脱敏；同 plan 重跑产物可重放；10 万行内存有界。
- **M2**：包导入空 H2 测试库，行数与 manifest 一致、无悬空引用；**同一 bundleJob/lineage** 重复导入不产生重复行；中途失败可按账本回滚；脏库中既有主数据不被覆盖。
- **M3**：至少三域的业务不变量可验证；派生值差异以报告呈现；VERIFY 失败无法进入 `COMPLETED`。
- **M4**：生产导入受审批与环境声明约束且审批在写入之前；PRESERVE_ID 恢复在序列缓存失效机制已验证后才允许 `COMPLETED`（否则 `sequenceStatus=RISK_ACCEPTED` 的显式风险接受）；包加密签名可验证；周期任务可取消/重跑。
- **M5**：归档回放、组织拆分、双环境对账、历史/附件各有一条 E2E 用例。
- **收口里程碑**：WI25–WI27 的文档、性能基线、安全审查全部覆盖 M1–M5 的交付物；`check-doc-links --strict` 对本 roadmap 与设计 0 issue；性能基线与安全审查报告归档。

## Cross-Cutting Rules

- **Protected Areas**：ORM 模型结构（`model/*.orm.xml`）、跨模块公共 API（`nop-*-api`）、权限模型（`nop-auth`）、生成管线（`_gen/`、`_*.xml`）、框架核心引擎（`nop-core`/`nop-xlang`/`nop-xdef`）、`nop-api-core` 全部 plan-first 或 ask-first（见 `AGENTS.md`）。
- **单一事实源**：设计决策只在 `ai-dev/design/nop-data-bundle-design.md` 写一次；本 roadmap 只写状态与工作项。
- **不新建第二套运行时**：执行面只允许 nop-task + nop-batch。
- **生产不依赖测试域**：`nop-data-bundle` 不得依赖 `nop-autotest`。
- **方言边界**：业务读写走 ORM/EQL；导入不使用裸 `jdbc-writer` 拼方言 SQL；不承诺跨方言回放。
- **测试**：每个 WI 必须有 JUnit 5 测试；跨模块能力优先 Nop AutoTest；E2E 用 H2。
- **文档**：代码变更后更新 `docs-for-ai/` owner doc 与当日 `ai-dev/logs/`。

## Risks

| 风险 | 可能性 | 影响 | 缓解 |
|------|--------|------|------|
| 闭包规则不全 → 悬空引用 | 高 | 中 | 覆盖门 fail-closed；导入前 FK 闭包校验 |
| 派生数据不一致 | 高 | 高 | 域 recalc + verifier；VERIFY 门 |
| 主键/唯一键冲突 | 中 | 高 | 业务键对账 + 冲突策略 + 报告 |
| 导入污染生产 | 低 | 极高 | 环境声明 + 审批 + dry-run + 账本回滚 + 写门 |
| 隐私泄露 | 中 | 高 | 默认拒绝 + 脱敏 + 审批 + 审计 |
| 历史数据过大 | 中 | 中 | tier + 时间窗 + 行数上限 |
| 规则维护成本 | 高 | 中 | 默认推导 + 域例外 + 覆盖率测试 |
| 大包整包原子性不可达 | 中 | 中 | 账本 + 可见性门；如实声明 |
| 与 ETL roadmap 语义重叠 | 中 | 中 | 单一导入语义：bundle 为业务导入实现，`IBizEntityImporter` 只作门面 |

## Residual Follow-ups（终审 APPROVE 的 Major 登记）

> 终审两位独立审查者均判 `APPROVE`（无 Blocker）。以下 Major 不阻塞首个垂直切片，进入对应 WI 的设计细化时必须逐条裁定；在裁定前不得声称已解决。

| # | 残留问题 | 承载 WI |
|---|----------|---------|
| R1 | 提交点之后的失败（`sequence`/`events`/`activate`）与 `ROLLED_BACK`/`QUARANTINED` 的映射需按阶段限定；`QUARANTINED` 的解除隔离转移需显式定义 | WI18、WI16 |
| R2 | `registryVersion` 已哈希正确性关键段，使 `tolerantRegistry` 的放行条件不可满足；包内无注册表快照可做结构化 diff | WI13 |
| R3 | 身份×命中×冲突的完整合法组合表；`dedupKey` 是否仅限 `REMAP_ID`；`INSERT_ALWAYS` 在命中时的行为 | WI9、WI10 |
| R4 | `ACTIVE_ONLY` 命中同键已删行时应收敛为一律 `FAIL`；复活只允许 `AS_ACTIVE` + 审批 | WI10 |
| R5 | file 映射在 `load-files` 才建立，而 `load-base` 可能已写 base 的文件列；需要前移映射或补 base/payload/history 文件列 fix-up | WI9、WI21 |
| R6 | `shared-base` 边界行只物化自身、不展开其 to-one 引用；空库导入可能出现必填 FK 缺失。需要独立 `baseFrontier` 递归或 preflight 强制引用存在 | WI3 |
| R7 | `LEDGERED` 中途取消（`CANCELLED`）可能留下已提交分块；需要按 `failureAction` 收口或限定只能写入前取消 | WI12、WI13 |
| R8 | `manifest.requires` 声明目标侧必须可解析，但 `preflight` 清单没有依赖解析步骤 | WI8、WI13 |

## Open Questions

- [ ] 主数据基线是否复用 `FixtureBundleDemoSupport.MD_ENTITIES`（25 个实体）？
- [ ] 附件文件与包的保留期、法务保留与删除流程？
- [ ] 与 ETL roadmap WI6/WI7 的合并评审排期？
