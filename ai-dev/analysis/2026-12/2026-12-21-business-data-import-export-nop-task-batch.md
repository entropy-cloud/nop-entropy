# 面向业务的细粒度数据导入导出：场景空间与 nop-task + nop-batch 落地方案分析

> Status: open
> Date: 2026-12-21
> Scope: nop-entropy 数据面（nop-task / nop-batch / nop-orm / nop-autotest fixture-bundle / nop-batch-exp / nop-batch-biz / nop-file / nop-job / nop-sys）+ nop-app-erp 业务模型
> Conclusion: 初步结论（待评审）——业务级导入导出应做成「业务数据包（Business Data Bundle）」：nop-task 负责多阶段编排、审批、续跑与失败分支，nop-batch 负责单实体分页读写、重试、幂等与断点；现有 `FixtureBundle*` 是语义原型、`ExportDbTool/ImportDbTool` 是数据面原型、`DefaultBizEntityExporter` 是权限/字段选择原型，但三者之间缺少「业务闭包规划 + 导入账本 + 校验」这一层。

书写约定：**事实** 表示已在仓库或 `nop-app-erp` 中核对并给出路径；**推断** 是本文基于事实的判断，可能被推翻；**建议** 是候选方案，不是既定裁定。

---

## 1. 背景与问题定义

### 1.1 需求

用户提出的诉求是「对数据库中的数据进行业务相关的备份还原」：

- 从 `~/app/nop-app-erp` 中**选择性**导出某个用户的数据；
- 可选择**包含某些历史数据**；
- 用途一是**测试准备**，二是从测试系统导出**可疑数据**做**技术诊断**；
- 设想用 **nop-task + nop-batch** 来处理，希望举一反三，先做场景与方案分析。

### 1.2 这不是数据库备份

必须先把三个平面区分开，否则方案会滑向「再做一个 pg_dump」：

| 平面 | 典型手段 | 目标 | 语义 |
|------|----------|------|------|
| 物理备份/恢复 | `pg_dump`、xtrabackup、binlog/WAL | 灾难恢复、RPO/RTO | 全库、字节级、不问业务 |
| 物理子集搬迁 | `nop-orm-migration`（分片扩容/机房迁移） | 把表/分片搬到新库 | 表级、按物理策略路由、不重映射业务身份 |
| **业务数据包**（本文） | 业务选择 + 闭包 + 重映射 + 校验 | 把一个**业务上自洽**的子集搬到另一个环境 | 实体级、按业务根选择、ID 可重映射、可诊断可测试 |

事实：平台的 `nop-orm-migration` 已覆盖第二平面，文档明确它是「分片扩容（N→M 片）与同构机房迁移的数据搬迁编排」，数据面走物理 JDBC 直读直写（`docs-for-ai/02-core-guides/data-migration.md`）。本文讨论的是第三平面。

### 1.3 为什么表级导出不够

事实：`nop-batch-exp` 的 `ExportDbTool` / `ImportDbTool`（`nop-batch/nop-batch-exp/src/main/java/io/nop/batch/exp/ExportDbTool.java:69`、`ImportDbTool.java:72`）已经能做「按表 + 字段 + filter + SQL」的文件导出/导入，也支持断点状态文件；但它们不理解：

- 实体之间的引用闭包（导出订单却漏掉它引用的客户、仓库、物料）；
- 主数据与业务数据的层次差异（主数据应「按业务键对账」而不是复制）；
- 主键身份（目标库不能沿用源库 ID，否则和既有数据冲突）；
- ORM 语义（逻辑删除、version、审计列、派生字段、状态机）；
- 导入后的业务不变量（余额、库存、过账标记）。

因此表级工具适合归档/整库搬迁，不适合「导出某用户的数据用于测试」或「导出可疑单据做诊断」。

---

## 2. 证据底账

> 先固定事实，再展开判断。ERP 统计来自对 19 个 `module-*/model/*.orm.xml` 的脚本静态统计（2026-12-21）；原始 XML 存在跨模块重复声明，**数字只作量级证据，运行时以合并后的 `IOrmModel` 为准**。

### 2.1 nop-app-erp 的模型事实

| # | 事实 | 证据 |
|---|------|------|
| E1 | 19 个域 ORM 文件、481 条 entity 声明、**368 个唯一实体名**；重复声明来自跨模块扩展（如 `ErpMdOrganization` 在 17 个文件中被再次声明） | 脚本统计；`module-*/model/*.orm.xml` |
| E2 | 关系图：**1096 条 to-one、112 条 to-many**（原始声明口径）。按唯一实体名去重后，仅 to-one（外键依赖）为 1030 条边、**4 个强连通分量、最大 3 个实体**；把 to-many 所有权边也计入 → 72 个、最大 8 个 | 脚本统计（Tarjan，两种口径） |
| E3 | 主数据是超级汇点（to-one 入度，按唯一源实体去重）：`ErpMdOrganization` **216**、`ErpMdMaterial` 72、`ErpMdCurrency` 74、`ErpMdPartner` 65、`ErpMdWarehouse` 40、`ErpMdUoM` 34；原始声明口径（含跨模块重复）对应为 232/76/75/66/46/36 | 脚本统计 |
| E4 | 368 个实体声明带 `versionProp`、367 个带 `useLogicalDelete`；**0 个 `useTenant`、0 个 `useRevision`** | 脚本统计 |
| E5 | 368 个实体声明含 `createdBy` 列、231 个含 `orgId` 列；`tagSet` 含 `audit` 的实体声明 **6 个**（均在 finance，且同时带 `audit-save`），其余未声明 | 脚本统计；`module-finance/model/app-erp-finance.orm.xml` |
| E6 | 历史面异质：368 个唯一实体中名称含 `Log` 的 19 个，但其中 7 个是物流域 `ErpLog*` 前缀实体（不是日志表）→ 真正日志类 **12 个**；另有 4 个 `*Version`、3 个 `*Snapshot`、1 个 `*Ledger` | 脚本统计 |
| E7 | 业务键基础较好：176 个唯一实体有 `code` 列，361 个有某种唯一键/索引声明 | 脚本统计 |
| E8 | 附件不走 BLOB：ORM 列面仅 1 处 BLOB/CLOB 声明，但有 **9 个 `stdDomain="file"` 列**（`attachmentFileId` 等），指向 `nop-file` 文件存储 | 脚本统计；`docs-for-ai/03-modules/nop-file.md` |

### 2.2 平台既有能力

| # | 事实 | 证据 |
|---|------|------|
| C1 | 物理表级导出/导入已存在，支持全表、表名模式、排除表、字段映射、filter/SQL、CSV/XLSX/SQL 等格式、线程与并发、状态文件续跑；入口是 CLI | `nop-batch-exp` 的 `ExportDbTool`/`ImportDbTool`；`nop-runner/nop-cli-core/.../CliExportDbCommand.java`、`CliImportDbCommand.java` |
| C2 | 实体级查询导出已存在：按 `filter/orderBy` 分页，经 GraphQL 选择集取字段，支持 CSV/XLSX、导出字段权限（`published + exportable + readAuth`）；`maxCount` 只有配置字段/getter，仓库内无消费者（死配置） | `nop-batch-biz/.../importexport/DefaultBizEntityExporter.java:36-61`；`BizExportHelper.java` |
| C3 | 通用实体导入仍是占位：`importFile` 直接抛 `UnsupportedOperationException` | `nop-batch-biz/.../importexport/DefaultBizEntityImporter.java:13-23` |
| C4 | 测试夹具包已实现「分层导入」语义：base 层按业务键对账不覆盖、payload 层剥 PK 重映射、to-one FK 改写、悬空引用拒绝、两趟事务、按 manifest 拓扑序装载、列指纹漂移校验、导出侧敏感列占位 | `nop-autotest/.../bundle/FixtureBundleImporter.java:80-183, 209-360`；`docs-for-ai/03-runbooks/fixture-bundle.md` |
| C5 | 夹具包导出是「构造会话观测」而非任意查询：导出会话收集被触及的行，再按 ID 重载全行；范围明确写着「never a full-table dump」 | `FixtureBundleExporter.java:40-60` |
| C6 | 夹具包导入是内存式、逐行保存：整张 CSV 读入、ID 映射放在 `LinkedHashMap`、逐行 `session.save`；没有走 nop-batch | `FixtureBundleImporter.java:146, 261, 306, 362-365` |
| C7 | nop-batch 具备数据面所需原语：chunk load/process/consume、keyset 分页、分区派发、重试/跳过、事务档位、记录级幂等 `historyStore`、文件/ORM/JDBC 读写、状态存储 | `docs-for-ai/03-modules/nop-batch.md`；`OrmQueryBatchLoaderProvider.java:143` |
| C8 | nop-task 具备编排所需原语：`graph/loop/loop-n/fork/fork-n/parallel/call-task/call-step/suspend`，每步 `retry/timeout/throttle/rate-limit/catch/finally/saveState`，并可通过 `batch:Execute` 宏直接内嵌批任务 | `docs-for-ai/03-modules/nop-task.md`；`nop-batch/nop-batch-dsl/src/main/resources/_vfs/nop/batch/xlib/batch.xlib:11-60` |

### 2.3 既有裁定与文档（本文不重复其内容）

- 测试夹具包契约：`docs-for-ai/03-runbooks/fixture-bundle.md`。
- ETL 平台补全 roadmap：`ai-dev/backlog/nop-etl-platform-completion-roadmap.md`（其中 WI6 = 通用导入实现、WI7 = exp 工具 Web/API 化）。
- 批处理与开源框架对比、平台与 ETL 工具链对比：`ai-dev/analysis/2026-10/2026-10-18-nop-batch-vs-oss-batch-frameworks.md`、`2026-10-18-nop-platform-vs-etl-toolchains.md`。
- 物理搬迁设计：`ai-dev/design/nop-orm-data-migration-pipeline-design.md`、`docs-for-ai/02-core-guides/data-migration.md`。

---

## 3. 场景空间：哪些业务需要细粒度导入导出

### 3.1 用一组统一维度描述一个场景

任何「业务数据包」场景都可以用同一组维度刻画；维度不同，实现策略就不同：

```
场景 = (Root 选择, Closure 闭包, History 历史深度,
        Direction 方向, Target 目标环境, Conflict 冲突策略,
        Sensitivity 敏感面, Scale 规模, Consistency 一致性要求)
```

- **Root**：按单据、按用户、按组织、按时间、按状态、按异常规则，还是按「数据主体」。
- **Closure**：只带 to-one 引用，还是带 to-many 子表，是否带关联单据（财务凭证、库存流水）。
- **History**：当前行、状态日志、版本快照、字段变更日志、附件、事件。
- **Direction**：只导出、只导入、双向往返。
- **Target**：全新空库、脏测试库、生产库、隔离分析库、归档库。
- **Conflict**：跳过、按业务键更新、总是插入、失败。
- **Sensitivity**：原文、脱敏、假名化、完全排除。
- **Scale**：百行、十万行、千万行。
- **Consistency**：可容忍漂移、需要时间点一致、需要事务级一致。

### 3.2 场景清单

优先级按「业务价值 × 现有基础 × 风险」给出（P0–P2 为**场景优先级**，与第 4 节的严重度、第 9 节的实施阶段不是同一标度）：

| # | 场景 | 典型触发 | Root 选择 | 闭包/历史 | 导入方向与策略 | 优先级 |
|---|------|----------|-----------|-----------|----------------|--------|
| S1 | **测试数据准备** | 开发/QA 要一组真实业务数据 | 某用户、某组织、某单据族 | to-one 主数据 + 子表 + 少量历史 | 导入空测试库；base 对账、payload 剥 PK | **P0** |
| S2 | **缺陷复现最小包** | 生产报错，需要最小可复现数据 | 出问题的单据/聚合 | 全量聚合 + 配置 + 日志 | 导入隔离库；保留 ID 便于对照 | **P0** |
| S3 | **可疑数据诊断/取证** | 金额异常、越权、数据错乱 | 可疑单据 + 相邻单据 + 操作者 | 当前行 + 日志 + 版本 + 事件 + 附件 | 只读导入分析库；保留 ID、签名、水印 | **P0** |
| S4 | **支持工单附件包** | 客户报障 | 客户、单据、会话 | 诊断所需最小集 | 导入厂商支持环境；强脱敏 | P1 |
| S5 | **脏环境对账导入** | 测试库已有 seed/他人数据 | 目标已存在的主数据 | base 对账 | 导入脏库；按业务键跳过、payload 新增 | P1 |
| S6 | **回归黄金数据** | 升级/重构前固定行为 | 一组业务剧本 | 剧本所需最小闭包 | 导入 CI 空库；确定性、可重复 | P1 |
| S7 | **演示/沙箱数据** | 售前、培训、PoC | 精选客户/组织 | 主数据 + 典型单据 | 导入演示库；脱敏、可重置 | P1 |
| S8 | **选择性恢复** | 误删、误改、坏数据扩散 | 某单据/某用户/某时间段 | 历史 + 关联凭证 | 导回生产或旁路库；冲突检测、审计 | P1 |
| S9 | **归档与按需回放** | 关闭年度、冷数据 | 已关闭期间/已归档组织 | 全量历史、只读 | 导出归档库；按需导回查询库 | P1 |
| S10 | **环境晋级** | 配置/主数据从测试到生产 | 配置、主数据、编码规则 | 少量 | 导入生产；对账、审批、不覆盖 | P1 |
| S11 | **数据修正回导** | Excel 修数后回灌 | 明确的行集合 | 无 | 导入原库；按主键/业务键 update、dry-run、审计 | P1 |
| S12 | **合规/主体数据导出** | GDPR 访问请求、审计、法务 | 数据主体（用户/客户/员工） | 全部相关实体 + 日志 | 导出机器可读包；强脱敏、访问审计 | P1 |
| S13 | **组织/租户拆分合并** | 集团重组、并购、子公司上线 | 组织/公司 | 业务数据 + 主数据 | 导入新组织；ID 重映射、主数据去重 | P2 |
| S14 | **压测/放大数据** | 性能验证 | 统计分布 | 按比例放大、脱敏 | 导入压测库；合成放大 | P2 |
| S15 | **双环境对账** | 迁移后核对 | 同一业务切片 | 无 | 两边导出后比对，不回导 | P2 |
| S16 | **培训环境** | 新人培训 | 精选剧本 | 少量 | 导入培训库；重置脚本 | P2 |
| S17 | **质量抽检** | 抽样审计 | 分层随机样本 | 无 | 导出审阅，修正后回导 | P2 |
| S18 | **离职/转岗交接** | 用户离开 | 用户名下数据 | 无 | 导出后改派或归档 | P2 |
| S19 | **升级前业务快照** | 大版本升级 | 未结单据 + 配置 | 当前 + 关键历史 | 失败时按业务恢复；不是物理备份替代 | P2 |
| S20 | **跨系统业务交换** | 银行流水、EDI、主数据对接 | 外部文件 | 无 | 标准格式导入；逐行错误报告 | 另域 |

> S20 与其余场景的边界：S20 是「与外部系统的业务单据交换」，格式和语义由外部契约决定，核心是映射与校验；S1–S19 是「同一应用模型在两个环境之间搬运子集」，核心是闭包与身份。两者可以共用 nop-batch 数据面，但不应共用同一个「bundle 计划」模型。

### 3.3 聚类：四族，风险完全不同

| 族 | 场景 | 方向 | 风险 | 关键能力 |
|----|------|------|------|----------|
| A 研发/测试 | S1、S2、S5、S6、S7、S14、S16、S17 | 导出为主，导入测试库 | 低（不碰生产） | 脱敏、确定性、小体积、可重复 |
| B 诊断/合规 | S3、S4、S12、S15 | 只读导出 | 中（隐私、证据完整性） | 全上下文、签名、脱敏、访问审计 |
| C 运维/恢复 | S8、S9、S10、S11、S13、S18、S19 | 导入为主 | **高（可破坏生产）** | 冲突策略、审批、幂等、回滚、校验 |
| D 业务交换 | S20 | 双向 | 中 | 外部契约、逐行错误、幂等 |

一个重要的资源分配判断：**A/B 两族是导出侧问题，可以在几周内做出高价值最小闭环；C 族是导入侧问题，必须先有账本、审批、回滚与校验，不能先做**。这与现有平台证据一致：导出侧已有两个可用原型（C1/C2），导入侧只有夹具包（C4）和占位实现（C3）。

### 3.4 展开：用户给定的两个场景

#### S1 测试准备——「导出某个用户的数据」

「某个用户的数据」本身有四种可能语义，必须在计划里显式选择，否则导出结果无法解释：

| 语义 | 选择表达式 | 在 ERP 中的证据 |
|------|------------|-----------------|
| 我创建的单据 | `createdBy = :userId`（可选 `updatedBy`） | 368 个实体声明含 `createdBy`（E5） |
| 我负责的客户/区域 | `salesRepId / ownerId / employeeId = :userId` | 域特定列，需按域登记 |
| 我所在组织可见的数据 | `orgId = :orgId` | 231 个实体声明含 `orgId`（E5） |
| 与我交互过的数据 | 审批记录、日志、会话 | 需查 `nop_wf`、域日志、`nop_sys_event` |

事实：ERP 没有租户列（E4），隔离主要靠 `orgId` 与业务归属列；因此「用户」不是一个统一外键，而是一组**按实体登记的归属表达式**。推断：需要一个 `ownership registry`（实体 → 归属列/表达式/是否 root 候选），这是本方案的核心元数据之一，不能靠通用 ORM 关系自动推出。

一个可用的导出配方：

1. 选 root：按时间窗 + 状态 + 归属表达式，在候选实体上分别查询，得到 root ID 集合（分批、keyset，不一次拉全量）。
2. 闭包：从 root 沿 to-one 展开；主数据在「边界实体表」处停止（客户、物料、币种、仓库等），改为 base 层按业务键对账。
3. 子表：按 to-many 关系且属于聚合所有权（订单行、日志行）展开；对「关联但非所有」的 to-many（如客户下的所有订单）不展开。
4. 历史：按表登记的历史层级（当前行 / 状态日志 / 版本 / 变更日志）与时间窗裁剪。
5. 脱敏：`maskedColumns` + 敏感列默认规则（密码、盐、银行账号、身份证、手机号、邮箱）。
6. 打包：manifest + base/payload/history + 附件文件 + 校验和 + 列指纹。
7. 导入：base 对账 → payload 拓扑序插入并重映射 → 校验 → 报告。
8. 复现：固定随机种子、固定导出顺序、记录 plan hash，保证同一计划可重放。

现有原型可以直接复用的部分：`FixtureBundleDemoSupport` 已经在 `nop-app-erp/app-erp-all` 里做了「共享 demo bundle + 全量主数据 baseline bundle」的实验（`app-erp-all/src/test/java/io/nop/app/all/it/FixtureBundleDemoSupport.java`），`FixtureBundleImportBatchProcessor` 也演示了把导入包装成 batch processor（同目录）。缺口是：它的导出对象是「构造会话触及的行」，不是「按用户查询出的业务集合」；它的导入是内存逐行，不是批处理。

#### S3 可疑数据诊断/取证导出

这个场景与 S1 的要求几乎相反：

| 维度 | S1 测试准备 | S3 诊断取证 |
|------|-------------|-------------|
| 体积 | 越小越好 | 完整优先 |
| 历史 | 可选、裁剪 | 必需：状态流转、日志、版本、事件、审批 |
| 身份 | 导入时重映射 | **保留原 ID**，保证证据可对照 |
| 脱敏 | 强脱敏 | 最小必要脱敏 + 保留责任链（操作者、时间） |
| 写入 | 导入测试库 | **只读**，导入隔离分析库 |
| 完整性 | 业务可用即可 | 校验和、签名、导出人、导出时间、水印 |
| 选择 | 按用户/时间 | 按可疑单据 + 邻域（前后续单据、同批次、同操作者） |

事实：ERP 的历史面是异质的（E6），字段级变更日志虽有平台能力，但 ERP 只有 6 个 finance 实体声明了 `audit`（E5）；因此诊断包不能假设「历史自动齐全」，必须按域登记历史来源，并在包中声明 capture gaps（夹具 manifest 的 `captureGaps` 字段就是先例，见 `docs-for-ai/03-runbooks/fixture-bundle.md`）。

---

## 4. 为什么难：业务级导入导出的十二个核心问题

### 4.1 业务闭包不是传递闭包

朴素做法「从 root 沿 to-one 递归到底」在 ERP 上不可行：主数据是超级汇点，`ErpMdOrganization` 的 to-one 入度 216（去重口径，E3），闭包会迅速扩散到几乎所有实体。

推断：闭包必须是**有边界的闭包**，边界由策略声明，而不是由图结构决定：

- **聚合所有权（owned）**：子表、行、日志，必须随父带走。
- **强引用（reference-required）**：to-one 外键，必须保证目标存在；可以选择「复制」或「要求目标环境已存在」。
- **共享主数据（shared/base）**：客户、物料、币种、仓库、科目、组织。默认**不复制**，按业务键对账；只有目标库缺失时才导入。
- **弱引用（soft）**：按 code/编号而非外键引用（如来源单号），允许悬空，但要在报告中列出。
- **关联业务单据（linked）**：财务凭证、库存流水、收货单等，是否带走由场景决定（诊断要，测试可选）。
- **历史（history）**：日志、版本、快照，按层级裁剪。
- **排除（excluded）**：系统表、序列表、缓存、临时表、session。

事实：夹具导入器已经体现了这个思想的雏形——base 层与 payload 层分离（C4），系统表在入口拒绝（`FixtureBundleImporter.java:100-106`；`isSysTable` 定义于 `:198-200`）。但它把「哪些表是 base」交给调用方配置，没有从业务模型推导。

实现要求：一个 `IEntityClosureRule` 注册表（entity → role + 边界 + 业务键 + 历史层级 + 归属表达式），按域维护，随模型演进审查。这是业务知识，不能完全自动生成。

### 4.2 身份与 ID 重映射

事实：ERP 主键列普遍声明 `tagSet="seq-default"`（例：`ErpSalOrder.id`，`module-sales/model/app-erp-sales.orm.xml`），由平台序列生成；夹具导入器对 payload 一律剥 PK、由目标平台重新生成，并用 `oldId→newId` 映射改写 to-one 外键（C4）。

难点：

- **双身份制**：base/主数据用业务键（`code`）对账；payload 用 PK 重映射。两者必须在一张映射里统一，否则跨层引用会断。
- **映射规模**：一次十万到千万行的导入，映射不能全放内存。夹具用 `LinkedHashMap`（C6），只适合测试规模；生产级需要落盘映射（CSV/SQLite/DuckDB）并分块查找。
- **外部标识**：银行账号、税号、统一社会信用代码、合同编号不能重映射，必须保持原值或按业务规则处理。
- **唯一键冲突**：`code` 规则、`UNIQUE(name, delVersion)` 在导入时可能冲突；需要一个明确的冲突策略，而不是让数据库抛裸异常。
- **序列对齐**：导入后目标库序列可能落后于新 ID；是否回写 `nop_sys_sequence` 是显式决策（夹具明确不做，只报告 `maxNewIds`，见 runbook）。
- **目标已存在**：引用值不在包内映射、但目标库存在，则保留原值；不存在则拒绝（夹具的 `dangling-ref` 就是这条兜底）。

### 4.3 历史、版本与逻辑删除

事实：ERP 368 个实体声明有 `versionProp`，367 个有 `useLogicalDelete`，0 个 `useRevision`（E4）。逻辑删除由平台在 EQL 编译期自动追加 `delVersion = 0` 过滤，业务代码不应手工过滤；需要绕过时用 `QueryBean.disableLogicalDelete=true`（`docs-for-ai/02-core-guides/logical-deletion.md:90-114, 145-167`）。

含义：

- 「包含历史数据」不是单一开关。至少四层：当前行、业务日志行、版本/快照行、字段级变更日志；ERP 只有前两层为主（E6），第四层只有声明了 `audit` 的实体才有（当前 6 个 finance 实体），其余实体需要先声明。
- 诊断/归档场景需要导出逻辑删除行（否则看不到「被删掉的可疑数据」），但测试/恢复场景通常不该重建已删行（夹具导入器直接拒绝 `includeLogicalDeleted=true` 的包，C4）。这是**场景策略**，不是全局策略。
- `version`/`delVersion` 绝不能从包里原样回灌：夹具导入器把它们强制置初值（C4）；`nop-batch` 的 `OrmBatchConsumer.assignEntity` 却会复制实体上所有模型列（`OrmBatchHelper.assignEntity`），因此导入前必须显式归一化，否则乐观锁和逻辑删除语义会被包里的旧值污染。

### 4.4 派生数据与业务不变量

ERP 大量字段是派生/汇总值：单据金额合计、已收/已开票金额、库存余额、库存流水、AR/AP 余额、凭证过账标记、预算占用。它们与明细行、过账动作、期间状态相互约束。

两条导入路径：

1. **业务动作导入**：逐单调用 `I*Biz` 的提交/过账/审核动作，天然维护不变量，但慢、依赖状态机、可能触发通知/事件、需要合法的起始状态。
2. **原始行导入 + 显式重算**：快速，但必须知道哪些聚合需要重算、按什么顺序重算、如何校验；否则数据库「看起来有数据」，业务报表却是错的。

建议：默认原始行导入，随后由域级 `recalculate` 步骤重建派生值并在导入报告中对比「包内值 vs 重算值」；只有需要「可继续流转」的测试数据才走业务动作「激活」。两种模式在 manifest 中显式声明，不能隐式混用。

### 4.5 状态机与导入路径

导入的单据可能处于任意状态（DRAFT/SUBMITTED/APPROVED/POSTED/CLOSED）。直接插行会绕过状态机守卫；走业务动作又可能被守卫拒绝。需要一张 `import state policy`：保留原状态（诊断/取证）、降级为草稿（测试可编辑）、或按动作重放（恢复）。这必须按域声明，且导入后要校验状态机的合法组合。

### 4.6 一致性与并发

导出期间业务仍在写：读到一半的订单可能已被修改，父行已导出而子行新增，外键指向刚被删除的主数据。三种策略：

- **单只读事务快照**：正确但长事务代价高（MVCC 膨胀、锁、超时），只适合小包。
- **水位 + 事后校验**（推荐 v1）：记录全局水位（如导出开始时间与各表 `updateTime` 上界），导出后复核 root 与引用是否漂移；漂移则增量重导或标记不一致。
- **从只读副本/时间点备份导出**：最稳，但依赖部署形态。

导入侧的一致性相反：需要「要么整包可见、要么不可见」。夹具的两趟事务只保证**逐趟原子性**（base 一趟、payload 一趟，各自提交；payload 失败不会回滚已提交的 base，见 `FixtureBundleImporter.java:150-181`），不等于整包原子；小包若要整包不可见需单事务，大包必须用导入账本 + 分块事务 + 最终校验，并由账本控制对外可见性（例如导入期间标记 bundle 为 IMPORTING，完成后 ACTIVE）。

### 4.7 规模与内存

事实：`nop-batch` 的 excel-reader 会把整张 sheet 物化到内存，缺省上限 20 万数据行，超出显式失败（`docs-for-ai/03-modules/nop-batch.md:267-269`）；`jdbc-reader` 不配 `fetchSize` 有全量缓冲风险；`orm-reader` 的 keyset 游标要求排序值非空。

推断的容量公式（量级估算，非实测）：

```
包行数 R = Σ_e rows(entity_e) + Σ_f files(f)
磁盘   ≈ R × avg_row_size(0.2–2 KB) + 附件大小
导入条目数 ≈ Σ_payload rows + Σ_base rows
内存下界 = batchSize × row_size + 当前 chunk 的输出集 + ID 映射工作集
ID 映射条目 ≈ payload rows（必须可落盘）
时间 ≈ R / batchSize × 单 chunk 事务耗时 × 表级串行度
```

对 S1 的量级直觉：一张销售订单聚合（头 + ~10 行 + 日志 + 主数据引用）约 50–200 行；一个用户一年 1000 张单据 → 5–20 万行；带历史可能 ×3；一个组织/租户则是百万到千万级。**Excel 不是大数据量的载体**，超过 20 万行必须走 CSV/压缩 CSV/JDBC。

### 4.8 权限、脱敏与合规

- 行级：复用 `nop-auth` 的数据权限过滤（`DefaultDataAuthChecker`，见 `docs-for-ai/03-modules/nop-auth.md`），root 查询必须在调用者权限内。
- 字段级：`nop-batch-biz` 已有「published + exportable + readAuth」的导出字段校验（C2），这是正确的基础；还需补「默认拒绝」的敏感列规则（密码、盐、密钥永远不可导出）。
- 脱敏：占位、哈希、部分保留、假名化、泛化；不同场景不同策略（测试强脱敏，取证最小脱敏）。
- 包安全：校验和只防手改/截断，不是防篡改（runbook 明说）；需要签名（HMAC/非对称）与加密（静态加密）。
- 治理：导出生产数据需要审批（`nop-wf` 或 task `suspend`）、导出水印、访问审计、保留期与删除、法务保留。

### 4.9 幂等、重入与回滚

- 导出：可重跑（覆盖同名产物），但必须有 plan hash 与产物校验，避免「重跑后包内容悄悄变了」。
- 导入：必须可重入。`nop-batch` 的记录级幂等依赖 `historyStore` 与稳定的 `taskKey`；账本保留期缺省 30 天即幂等窗口（`docs-for-ai/03-modules/nop-batch.md:279-295`）。夹具导入器只保证「同实例运行内」幂等，跨进程重复导入 payload 会产生重复行（runbook）。
- 回滚：按 `importBatchId` 记录每行来源，失败时逆序删除本次新插入行；对 update 模式需保存旧值。没有账本就没有回滚。

### 4.10 模式漂移与跨环境兼容

包必须在导入前校验：应用版本、ORM 列指纹、方言、实体是否还存在、字典值是否兼容。夹具的 `columnFingerprint` + `tolerantDrift` 是可复用先例（C4）。跨方言（H2 测试 vs MySQL 生产）要声明边界；夹具把跨方言回放列为 Non-Goal。

### 4.11 附件、事件与缓存

- 附件：9 个 `stdDomain="file"` 列（E8）指向 `nop-file`；包必须带文件对象并重映射 file id，否则导入后「附件字段有值、文件不存在」。
- 事件/outbox：直接插行可能留下旧事件或缺少新事件；导入需要「抑制事件 + 可选重建」策略。
- 缓存：全局实体缓存、字典缓存、计算聚合；导入后需要失效或重建。

### 4.12 问题清单汇总（P0–P2 = 严重度，不是实施阶段）

| 级别 | 问题 | 若不解决的后果 |
|------|------|----------------|
| P0 | 闭包边界 | 包导入即外键断裂，或无限扩散 |
| P0 | ID 重映射与映射落盘 | 目标库主键冲突 / 引用错乱 / 内存爆 |
| P0 | version/delVersion/审计列归一化 | 乐观锁失效、逻辑删除语义被污染 |
| P0 | 导入账本与幂等 | 重跑重复、失败无法回滚 |
| P0 | 派生数据重算或业务动作激活 | 数据「在」但报表/余额错 |
| P1 | 逻辑删除行的场景策略 | 诊断看不到已删数据，测试误建已删行 |
| P1 | 历史层级与 capture gaps | 「含历史」名不副实 |
| P1 | 附件文件搬运 | 附件字段悬空 |
| P1 | 冲突策略 | UK 冲突裸异常、脏库被覆盖 |
| P1 | 脱敏与权限 | 隐私泄露、越权导出 |
| P2 | 模式漂移/方言 | 跨环境导入失败或静默错列 |
| P2 | 事件/缓存 | 陈旧事件、读到旧缓存 |
| P2 | 进度与错误明细 | 长任务不可运维、坏行无法定位 |

---

## 5. 既有能力盘点与差距

### 5.1 物理层：`ExportDbTool` / `ImportDbTool`

- 能力：表/字段/filter/SQL 选择，CSV/XLSX/SQL 等格式，线程与每表并发，状态文件续跑，导入侧 keyFields/allowUpdate/transform（C1）。
- 适合：整库搬迁、归档、表级导出、外部数据落地。
- 不适合：业务闭包、身份重映射、ORM 不变量、审批与报告。
- 与本文关系：**数据面可复用**（reader/writer/格式/状态模式），**语义层不可复用**。

### 5.2 实体层：`DefaultBizEntityExporter` / `DefaultBizEntityImporter`

- 导出：单 bizObj、filter/orderBy、GraphQL 字段选择、CSV/XLSX、权限校验（C2；`maxCount` 字段存在但无消费者）。
- 导入：占位，调用即抛（C3）。
- 适合：单表/单实体的报表式导出、前端「导出当前查询结果」。
- 缺口：多实体、闭包、历史、manifest、导入。

### 5.3 测试夹具：`FixtureBundleExporter` / `FixtureBundleImporter`

这是**语义上最接近**的既有实现（C4–C6）：

可复用：manifest 与加载序、base/payload 分层、业务键对账、ID 重映射、FK 改写与悬空拒绝、两趟事务、列指纹、导出侧敏感列占位、逻辑删除声明、系统表拒绝、`maxNewIds` 报告。

不可直接复用：

- 导出对象是「录制会话触及的行」，不是「按业务查询选出的集合」；
- 导入是内存式逐行，不是 chunked；
- 仅测试作用域，不面向生产库；
- 无冲突策略（base 固定跳过、payload 固定插入）；
- 无历史/附件/派生重算/账本/审批；
- 跨进程 payload 幂等未解决。

推断：FixtureBundle 应被定位为「语义参考实现 + 测试场景的现成通道」，而不是直接被业务导入导出继承。正确的演进是抽出共享的 `BundleManifest`/`IdMapping`/`BusinessKeyReconciler`/`RowNormalizer`，再在 nop-batch 上重写执行面。

### 5.4 其他可复用件

| 组件 | 可复用点 | 边界 |
|------|----------|------|
| `nop-orm-migration` | 五状态机、VERIFY、写停止门、CDC 增量 | 物理表/分片，不是业务子集 |
| `nop-datav` 导出任务 | 异步任务状态、重启恢复、stuck 扫描与超时标记思路 | 面向看板文件，不是业务闭包 |
| `nop-job` | cron、分布式 worker、cancel/rerun、分片 | 只做调度与控制面 |
| `nop-wf` | 审批、会签、待办 | 只做导出/导入审批 |
| `nop-file` | 文件存储、下载、OSS | 只做产物存储 |
| `nop-sys` | 序列、编码规则、字段变更日志、事件 | 身份与历史来源 |
| `nop-excel` / `nop-report` | Excel 导入模型、导出 | 物化上限，不适合大数据量 |
| `nop-auth` | 数据权限、操作权限 | 行/字段权限基础 |

### 5.5 差距矩阵

| 能力 | 物理工具 | 实体导出 | 夹具包 | 本文目标 | 差距 |
|------|----------|----------|--------|----------|------|
| 表/字段选择 | ✅ | ✅ | ✅ | ✅ | 无 |
| 业务查询作为 root | 部分（filter/SQL） | ✅ 单实体 | ❌ | ✅ 多实体 | **有** |
| 关系闭包 | ❌ | ❌ | 手工配置表 | ✅ 策略化 | **有** |
| base/payload 分层 | ❌ | ❌ | ✅ | ✅ | 无（可复用） |
| 业务键对账 | ❌ | ❌ | ✅ | ✅ | 无（可复用） |
| ID 重映射 | ❌ | ❌ | ✅ 内存 | ✅ 落盘 | 扩展 |
| 历史/版本/日志 | 表级 | ❌ | 会话触及才有 | ✅ 分层 | **有** |
| 逻辑删除策略 | 表级 | 默认过滤 | 拒绝导入 | ✅ 场景化 | 扩展 |
| 附件文件 | 表级 | ❌ | ❌ | ✅ | **有** |
| 派生数据重算 | ❌ | ❌ | ❌ | ✅ | **有** |
| 冲突策略 | keyFields upsert | ❌ | 固定 | ✅ 多策略 | 扩展 |
| 导入账本/回滚 | 状态文件 | ❌ | ❌ | ✅ | **有** |
| 审批/治理 | ❌ | 权限 | ❌ | ✅ | **有** |
| 校验/报告 | 基础 | ❌ | 计数 | ✅ 不变量 | **有** |
| 大规模分块 | ✅ | ✅ | ❌ | ✅ | 无（用 batch） |

---

## 6. 为什么是 nop-task + nop-batch（以及各自不该做什么）

### 6.1 职责切分

| 层 | 负责 | 不负责 |
|----|------|--------|
| `nop-job` | 周期触发、集群分片、cancel/rerun、超时 | 业务闭包、数据读写 |
| `nop-task` | 多阶段编排、依赖图、循环、并行、审批挂起、失败分支、每步重试/超时/限流/断点续跑、可配置计划 | 大表分页、chunk 事务、行级重试/跳过 |
| `nop-batch` | 单实体分页读、chunk 处理、文件/ORM/JDBC 写、并发、重试/跳过、`historyStore` 幂等、分区派发、任务级状态 | 跨实体闭包、业务决策、审批、manifest 语义 |
| `nop-wf` | 导出/导入审批、会签 | 数据搬运 |
| `nop-file` | 包的存储、下载、OSS、保留 | 包内容语义 |
| `nop-sys` | 序列、编码规则、变更日志、事件 | 包的编排 |
| 业务服务 | 根查询、归属表达式、派生重算、状态机激活、域校验 | 分页/并发/文件格式 |

一句话：**task 决定「先做什么、是否继续、谁来批准」，batch 决定「每一批怎么安全地读写」，domain service 决定「什么是业务上正确的」。**

### 6.2 与其他实现的对比

| 方案 | 优点 | 缺点 | 适用 |
|------|------|------|------|
| 纯 `nop-batch` | 数据面成熟、分块/重试/幂等现成 | 无跨实体编排、无审批、无依赖图、无续跑阶段 | 单实体导入导出 |
| 纯 `nop-task` | 编排/挂起/续跑强 | 自己实现分页、chunk、文件 IO、行级错误，重复造轮子 | 小数据量、流程为主 |
| 纯 Java 服务 | 完全自由 | 重复实现状态、续跑、并发、观测、DSL；不可配置 | 一次性脚本 |
| **task + batch** | 语义分层清晰、两者都可续跑、计划可配置、可复用现有 DSL/工具 | 需要桥接层（参数、状态、错误、进度）与统一模型 | **推荐** |

### 6.3 推荐的全栈分工

```
nop-job（调度/取消）
  └─ nop-task（bundle-export / bundle-import 任务流）
       ├─ 业务服务步骤（root 查询、闭包规划、manifest、校验、账本）
       ├─ batch:Execute（每个实体一个批任务）
       │    └─ nop-batch（loader → processor → consumer）
       ├─ suspend（审批）/ catch（失败分支）/ call-task（子流程）
       └─ nop-file（产物）/ nop-sys（序列/日志）
```

---

## 7. 目标架构

### 7.1 分层

```
┌──────────────────────────────────────────────────────────────┐
│ 计划层  bundle-plan.xml（选择/闭包/历史/脱敏/导入策略）        │
├──────────────────────────────────────────────────────────────┤
│ 编排层  nop-task（export.task.xml / import.task.xml）          │
│         root → closure → per-entity batch → seal → approve    │
├──────────────────────────────────────────────────────────────┤
│ 数据面  nop-batch（每实体：read → normalize/mask → write）      │
│         historyStore（幂等）· stateStore（断点）· partition    │
├──────────────────────────────────────────────────────────────┤
│ 语义层  业务服务：ownership registry、closure rules、          │
│         business keys、history tiers、derived recalc、validate │
├──────────────────────────────────────────────────────────────┤
│ 基础设施 nop-job · nop-file · nop-wf · nop-sys · nop-auth      │
└──────────────────────────────────────────────────────────────┘
```

### 7.2 核心概念

| 概念 | 说明 |
|------|------|
| `BundlePlan` | 声明式计划：root、闭包规则、历史层级、脱敏、格式、限制、导入策略 |
| `BundleJob` | 一次导出/导入运行（业务账本行，关联 task/batch 实例） |
| `BundleManifest` | 包清单：版本、来源、计划摘要、表清单、校验和、文件、缺口声明 |
| `BundleTable` | 一张实体的包内条目：层、业务键、行数、CSV、sha256、列指纹、脱敏列 |
| `IdMapping` | oldId→newId（可落盘、分块查） |
| `ImportLedger` | 导入账本：importBatchId、目标行、来源行、操作、结果 |
| `ClosureRule` | 实体角色：owned / reference / shared-base / linked / history / excluded，含边界与业务键 |
| `OwnershipRule` | 实体 → 用户归属表达式（createdBy/owner/org/…） |

### 7.3 Bundle 格式

建议在夹具 manifest 的基础上扩展（保持 JSON5 + CSV 的朴素形态，便于人工诊断）：

```text
<bundle-dir>/
  manifest.json5          # 发现入口；表序唯一来源
  summary.md              # 人读摘要：来源、计划、行数、脱敏、缺口
  base/<entity>.csv       # 主数据：按业务键对账
  snapshots/<name>/<entity>.csv  # 业务数据：剥 PK 重映射
  history/<entity>.csv    # 历史层（可按 tier 分目录）
  files/<fileId>__<name>  # 附件对象（与 nop-file 对应）
  errors/<entity>.csv     # 导入错误明细（导入侧产物）
  idmap/<entity>.csv      # ID 映射（导入侧产物，可分包）
  signature.txt           # 包级签名/校验和
```

manifest 建议字段（在夹具既有字段上增加）：

```json5
{
  formatVersion: 2,
  bundleName: "sal-order-10086",
  requires: ["erp-master-baseline"],
  appVersion: "...",
  dialect: "mysql",
  exportedAt: "2026-12-21T10:00:00+08:00",
  exportedBy: "user:123",
  planPath: "...",
  planHash: "sha256:...",
  sourceEnv: "prod",
  consistency: { strategy: "watermark", watermark: "...", driftRows: 0 },
  closureBoundary: ["ErpMdOrganization", "ErpMdMaterial", "ErpMdCurrency"],
  baseTables: [ ... ],
  snapshots: [ { name: "main", tables: [ ... ] } ],
  historyTables: [ ... ],
  files: [ { fileId: "...", path: "files/...", size: 123, sha256: "..." } ],
  captureGaps: { "ErpSalOrderLog": "no rows in range" },
  importPolicy: { conflict: "skip-base-insert-payload", preserveIds: false }
}
```

### 7.4 导出流水线（nop-task 阶段）

```xml
<graph name="exportGraph" enterSteps="loadPlan" exitSteps="publish">
  <step name="loadPlan" .../>
  <step name="authorize" .../>
  <step name="resolveRoots" .../>
  <step name="expandClosure" .../>
  <step name="classifyTables" .../>
  <loop name="exportEntities" itemsExpr="entityNames" varName="entityName" waitSteps="classifyTables">
    <step name="exportEntity" customType="batch:Execute"
          xmlns:batch="/nop/batch/xlib/batch.xlib">
      <batch:task taskName="bundle.export.entity" batchSize="500" saveState="true">
        <taskKeyExpr>exportJobId + ':' + entityName</taskKeyExpr>
        <loader>
          <provider bean="bundleEntityBatchLoader"/>
        </loader>
        <processor name="project">
          <source><![CDATA[
            // 字段选择 + 脱敏 + 归一化（不写库）
            consume(maskAndProject(item, entityName));
          ]]></source>
        </processor>
        <consumer name="csv">
          <!-- 示意：layerOf/headersOf 由计划上下文提供 -->
          <file-writer filePath="${bundleDir}/${layerOf(entityName)}/${entityName}.csv">
            <headers>${headersOf(entityName)}</headers>
          </file-writer>
        </consumer>
      </batch:task>
    </step>
  </loop>
  <step name="exportFiles" .../>
  <step name="seal" .../>
  <suspend name="approval">
    <resume-when>approvalService.isApproved(exportJobId)</resume-when>
  </suspend>
  <step name="publish" .../>
</graph>
```

注意两个由证据支撑的约束：

1. `loop` 的 items 不随 `saveState` 持久化，恢复时由 `itemsExpr` 重算，因此 `itemsExpr` 必须是确定性纯函数（`docs-for-ai/03-modules/nop-task.md:73`）。**建议把闭包产出的实体工作清单先落盘为文件，`itemsExpr` 只读该文件**，避免恢复时因闭包漂移而重复/漏导。
2. `batch` 的 `saveState` 对 orm/jdbc reader 只保存任务级计数与终态，不推进 `completedIndex`，重启会全量重跑；正确性靠 at-least-once + `historyStore`（`docs-for-ai/03-modules/nop-batch.md:335`）。导出重跑可覆盖产物，导入重跑必须有 `historyStore` + 稳定 `taskKey`。

### 7.5 导入流水线（nop-task 阶段）

```xml
<graph name="importGraph" enterSteps="preflight" exitSteps="finalize">
  <step name="preflight" .../>      <!-- manifest/签名/指纹/权限/磁盘/目标环境 -->
  <step name="plan" .../>           <!-- 拓扑序、冲突策略、预估 -->
  <!-- 可选步骤用 if 分支表达；此处省略 if 包装以突出主干 -->
  <step name="dryRun" .../>
  <step name="reconcileBase" .../>  <!-- base 对账 + ID 映射 -->
  <step name="importPayload" .../>  <!-- 按拓扑序，逐表 batch -->
  <step name="importFiles" .../>    <!-- 附件 -->
  <step name="postProcess" .../>    <!-- 序列、缓存、派生重算、事件 -->
  <step name="verify" .../>
  <step name="activate" .../>
  <step name="finalize" .../>
  <!-- 失败分支：catch → rollback/报告/告警 -->
</graph>
```

导入的每个表同样是 `batch:Execute`，但 consumer 不能直接用 `orm-writer`：`OrmBatchConsumer` 只做 upsert，**不对外返回新生成的 ID**（`OrmBatchConsumer.java:consume` 内 `dao.saveEntity(newEntity)` 的结果未暴露），而 ID 映射是后续表的前提。推断：需要一个自建 consumer（或 processor 内保存并写映射文件），这是导入侧最关键的接线缺口。

### 7.6 闭包规划器

建议作为独立 Java 服务（`IClosurePlanner`），由 task 的 `invoke`/`simple` 步骤调用，而不是写在 XPL 里：

```
输入：root 集合（entity → PK set）、ClosureRule 注册表、深度/行数/时间窗上限
状态：frontier: entity → PK set（可落盘）
算法：
  repeat
    for each entity in frontier:
      rows = dao.batchGetEntitiesByIds(frontier[entity])
      emit rows
      for each to-one rel with role in (owned, reference-required, linked):
          frontier[target] += row.refValue
      for each to-many rel with role == owned:
          frontier[child] += child PKs where child.fk in frontier[entity]
      for each shared-base rel: record business key，不展开
      frontier[entity] = ∅
  until empty or limit reached
```

工程要求：ID 集合落盘（SQLite/DuckDB/分片文件）、按实体分批 IN 查询（`batchGetEntitiesByIds` 走 ORM batch load 队列）、每实体记录行数与截断原因、闭包结果可审计（为什么带进来这一行：root/引用/所有权）。

#### 7.6.1 一个具体例子：销售订单的闭包

以 `ErpSalOrder` 为例（关系取自 `module-sales/model/app-erp-sales.orm.xml`）：

| 来源 | 关系 | 目标 | 建议角色 | 导出动作 |
|------|------|------|----------|----------|
| `ErpSalOrder` | `lines`（to-many） | `ErpSalOrderLine` | owned | 必带 |
| `ErpSalOrder` | `customer` | `ErpMdPartner` | shared-base | 只记业务键；目标缺失才导入 |
| `ErpSalOrder` | `warehouse` / `currency` / `settlementMethod` / `org` | `ErpMdWarehouse` / `ErpMdCurrency` / `ErpMdSettlementMethod` / `ErpMdOrganization` | shared-base | 同上 |
| `ErpSalOrder` | `quotation` / `contract` | `ErpSalQuotation` / `ErpSalContract` | linked | 诊断带；测试可选 |
| `ErpSalOrderLine` | `order`（to-one） | `ErpSalOrder` | back-ref | 已访问，跳过（2-环） |
| `ErpSalOrderLine` | `material` / `sku` / `uoM` / `taxRateMd` / `warehouse` | 对应 md 实体 | shared-base | 同主数据策略 |
| `ErpSalOrderLine` | `project` | `ErpPrjProject` | linked | 可选 |
| `ErpSalOrderLine` | `ctContractLine` | `ErpCtContractLine` | linked | 可选；与合同链可能成环，靠 visited 集合终止 |

这个例子说明三件事：

1. 一张订单的「业务闭包」并不大：1 个头 + N 行 + 少量主数据引用；真正的膨胀来自共享主数据和可选关联。
2. 环是常态（`order ↔ lines`），算法必须按 `(entity, pk)` 去重，不能按关系去重。
3. 「带哪些 linked 实体」是场景策略，不是模型能回答的；诊断包和测试包的差别主要在这里。

### 7.7 冲突策略

| 模式 | 语义 | 适用 |
|------|------|------|
| `SKIP` | 目标存在（按业务键/主键）则跳过 | base 默认、脏测试库 |
| `UPDATE_BY_KEY` | 按业务键更新既有行 | 数据修正回导、环境晋级 |
| `INSERT_ALWAYS` | 总是剥 PK 新插入 | payload 默认、测试准备 |
| `PRESERVE_ID` | 保留原 ID 插入/覆盖 | 诊断包、恢复、同构环境 |
| `FAIL` | 冲突即失败并报告 | 需要绝对干净的目标库 |

每个表在 plan 中声明；导入报告按表统计 inserted/updated/skipped/failed。

### 7.8 一致性与校验

导出：水位 + 事后复核（v1），小包可选只读事务，大包可选只读副本。

导入后校验（建议分三级，全部写入报告）：

1. **结构级**：表行数 = manifest；所有 to-one 外键在目标可解析（闭包）；列指纹一致；包内引用无悬空。
2. **业务级**：每域一个 `IBundleVerifier`（如订单金额 = 行合计；库存余额 = 流水汇总；AR = 发票 - 收款；凭证借贷平衡；状态机合法组合）。
3. **抽样级**：随机抽样行，对比包内值与目标值（字段级），差异以 CSV 输出。

### 7.9 安全与治理

- 权限资源：`bundle-export`、`bundle-import`、`bundle-admin`；按实体/域授权。
- 行级：root 查询复用数据权限；不允许「绕过权限的全表导出」。
- 字段级：默认拒绝敏感列；`nop-batch-biz` 的可导出字段校验复用。
- 审批：生产导出、任何生产导入走 `nop-wf` 或 task `suspend`（证据：nop-task 的 suspend/resume-when 语义，`docs-for-ai/03-modules/nop-task.md:64-75`）。
- 审计：记录 jobId、操作者、计划 hash、选择条件、每表行数、包 sha256、导入结果；审计行本身不可被业务修改。
- 包安全：静态加密 + 签名；校验和只作完整性。
- 保留与删除：TTL、法务保留、下载水印。

### 7.10 可观测性与运维

- 复用 `nop-batch` 的 14 个 meter（task/chunk/load/item.*）与 `nop_batch_task` 统计，加上 bundle 级计数（每表行数、失败行数、映射条目、包大小）。
- `nop-task` 实例/步骤表作为编排状态真相源；`BundleJob` 只存业务属性。
- 错误明细写入 `errors/<entity>.csv`（行号、主键、列、原因、可重试标记）。
- 失败恢复：task resume + batch historyStore + ledger；`nop-job` 的 cancel/rerun 提供运维入口。
- 不要自建第二套运行状态：ETL roadmap 的 WI0 正是在裁定 batch 与 job 的状态 SSOT（`ai-dev/backlog/nop-etl-platform-completion-roadmap.md`）。

### 7.11 nop-batch 接线细节（基于证据的注意点）

| 注意点 | 证据 | 设计动作 |
|--------|------|----------|
| `orm-reader` 是 keyset 分页，排序值为 NULL 会确定性失败 | `OrmQueryBatchLoaderProvider.java:143`；`docs-for-ai/03-modules/nop-batch.md:336` | 排序键用 PK 或非空业务键 |
| 分区派发可自动加 `partitionIndex` 过滤 | `OrmQueryBatchLoaderProvider.java:128` | 大导出可按组织/分片分区 |
| 未配 `executor` 时 chunk 跑平台共享 cached 池 | `docs-for-ai/03-modules/nop-batch.md:14` | 生产导出用专用有界池 + `concurrency` 上限 |
| `saveState` 对 orm/jdbc reader 不推进 `completedIndex` | 同上 `:335` | 导入必须 `historyStore` + 稳定 taskKey |
| Excel reader 全表物化、20 万行上限 | 同上 `:267-269` | 大数据量只用 CSV/压缩 CSV |
| `transactionScope` 缺省 consume，配 history 自动提升 process | `docs-for-ai/02-core-guides/batch-dsl.md:121-140` | 导入按表裁定事务边界 |
| `orm-writer` 的 `assignEntity` 复制全部模型列、且不返回新 ID | `OrmBatchHelper.assignEntity`；`OrmBatchConsumer` | 归一化 processor + 自建 ID 捕获 consumer |
| `historyStore` 幂等窗口 = 账本保留期（缺省 30 天） | `docs-for-ai/03-modules/nop-batch.md:279-295` | 跨窗口的重入需要 bundle 级账本兜底 |

### 7.12 nop-task 接线细节

| 注意点 | 证据 | 设计动作 |
|--------|------|----------|
| `loop`/`fork` items 不持久化，恢复重算 | `docs-for-ai/03-modules/nop-task.md:73` | 工作清单落盘，`itemsExpr` 纯函数 |
| 默认复用外层事务，不自带事务边界 | 同上 `:118-126` | 长任务不要整包一个事务；按步/按表用 `TransactionTaskStepDecorator` |
| `suspend` 可在任意步骤挂起等人工 | 同上 `:64-75` | 审批门；恢复需 `getTaskRuntime` + execute |
| `graph` 错误边可表达补偿分支 | 同上 `:87-96` | 失败分支、部分回滚 |
| task 模型可存 VFS/DB 并热更新 | 同上 `:109-115` | bundle 计划与流程不绑死在 jar |
| `batch:Execute` 是宏标签，batch 模型在 task 作用域内编译 | `batch.xlib:11-60` | 可直接用 `${entityName}` 等 task 变量 |

---

## 8. 关键设计决策

| # | 决策 | 选项 | 建议 | 理由 |
|---|------|------|------|------|
| D1 | 包形态 | 目录+manifest / zip / JSONL / 数据库表 | **目录 + manifest（可 zip 分发）** | 可诊断、可 diff、与夹具契约同源 |
| D2 | 行格式 | CSV / Excel / JSON / Parquet | **CSV（大包可 gz）/ Excel 仅小包** | Excel 物化上限、CSV 流式 |
| D3 | ID 策略 | 剥 PK 重映射 / 保留 / 混合 | **base 业务键 + payload 重映射；诊断/恢复显式 PRESERVE_ID** | 兼容脏库与证据对照 |
| D4 | 导入路径 | 原始行 / 业务动作 / 混合 | **原始行 + 可选激活** | 速度与不变量分离，激活走业务动作 |
| D5 | 派生数据 | 信任包内 / 重算 / 不导入 | **重算并对比** | 包内值可能是旧环境的 |
| D6 | 历史深度 | 无 / 当前 / 日志 / 全量 | **按域声明 tier，manifest 记录** | 历史异质（E6） |
| D7 | 逻辑删除行 | 导出 / 不导出 / 可配置 | **诊断/归档导出，测试/恢复默认不导入** | 场景差异 |
| D8 | 闭包规则位置 | 全自动推导 / 代码注册表 / plan 声明 | **注册表（域维护）+ plan 覆盖** | 业务知识不能全靠推导 |
| D9 | 冲突策略 | 全局 / 每表 | **每表** | base 与 payload 不同 |
| D10 | 代码落位 | nop-batch-biz 扩展 / 新模块 / ERP 应用层 | **平台通用引擎（nop-batch-biz 或新 nop-data-exchange）+ 域注册表在应用层** | 通用能力与业务知识分离；模块变更需 plan-first |
| D11 | 运行账本 | 复用 task/batch 表 / 新建 BundleJob | **复用运行状态 + 薄业务账本** | 避免第三套状态机 |
| D12 | 审批 | 无 / wf / task suspend | **task suspend（单包）+ wf（策略化审批）** | 复用两者 |
| D13 | 附件 | 忽略 / 内嵌 / 引用 nop-file | **引用 + 包内文件 + 重映射** | 9 个 file 列（E8） |

---

## 9. 分阶段落地建议（P0–P3 = 实施阶段，与第 4 节严重度无关）

注：第 4 节的 P0 是「不解决就不可用」的严重度；本节的 P0 是「第一阶段」。例如派生数据重算是严重度 P0，但排在实施阶段 P3，因为它只在导入闭环成立后才需要。

### P0：只读业务导出（诊断 + 测试准备）

范围：plan 模型、ownership/closure 注册表（先 3–5 个域）、root 查询、to-one 闭包、base/payload 分层、字段选择与脱敏、manifest、CSV 输出、校验和、行数与缺口报告。

不做：导入、历史全量、附件、审批。

验收：

- 给定一个 `ErpSalOrder` 业务键，导出包包含订单头、行、to-one 引用（客户/币种/仓库/物料/组织），且所有 to-one 外键在包内或 base 层可解析。
- 给定一个用户 + 时间窗，导出不越权（行级权限生效）、敏感列被脱敏。
- 同一 plan 重跑两次，manifest 除时间戳外一致（确定性）。
- 10 万行级导出的内存有界（batchSize 与并发可配），Excel 路径不被用于大数据量。

### P1：导入闭环（空测试库）

范围：preflight、base 对账、payload 重映射、版本/逻辑删除归一化、ID 映射落盘、导入账本、结构级校验、错误明细、导入报告。

验收：

- 把 P0 的包导入空 H2/测试库，行数与 manifest 一致，外键闭包无悬空。
- 重复导入同一包：base 跳过、payload 不重复（同次 + 跨次，依赖账本）。
- 中途失败：按 `importBatchId` 可回滚新插入行。
- 脏库导入：既有主数据不被覆盖，payload 正常落地。

### P2：历史、附件、冲突策略、审批

范围：历史 tier、附件文件与 file id 重映射、SKIP/UPDATE/FAIL/PRESERVE_ID、dry-run、审批挂起、包加密签名、保留期。

### P3：生产级恢复、归档、组织拆分

范围：派生重算与业务校验器、状态机激活、选择性恢复、归档回放、组织/租户拆分、双环境对账、压测放大。

### 与既有 roadmap 的关系

`nop-etl-platform-completion-roadmap.md` 的 WI6（通用实体导入）与 WI7（exp Web/API 化）是本文 P1 的部分前置，但不等价：WI6 解决「通用实体导入」，本文额外要求「业务闭包 + 分层 + 重映射 + 账本 + 校验」。建议本文的 P1 与 WI6 合并评审，避免两套导入语义。

---

## 10. 风险与反模式

### 10.1 反模式

- **把全库 dump 当业务备份**：能恢复，但不能选择、不能脱敏、不能跨环境、不能诊断。
- **自动全闭包**：在主数据汇点处爆炸（Organization 的 to-one 入度 216）。
- **用 ORM 实体直接回灌**：`orm-writer` 会复制 version/delVersion/审计列，且不返回新 ID。
- **在导入事务里调用业务动作**：长事务 + 事件 + 通知 + 状态机，失败面巨大。
- **只导出不验证**：包能导入 ≠ 业务正确。
- **把 Excel 当大数据容器**：20 万行物化上限。
- **依赖内存 ID 映射**：十万行以上不可行。
- **无账本导入**：无法回滚、无法去重、无法审计。
- **跨进程重复导入 payload**：夹具 runbook 已明确会产生重复行。
- **导出生产数据无审批/无水印**：合规风险。

### 10.2 风险登记

| 风险 | 可能性 | 影响 | 缓解 |
|------|--------|------|------|
| 闭包规则不全导致悬空引用 | 高 | 中 | 导入前闭包校验 + dangling 拒绝 |
| 派生数据不一致 | 高 | 高 | 重算 + 域校验器 |
| 主键/唯一键冲突 | 中 | 高 | 业务键对账 + 冲突策略 + 明确报告 |
| 历史数据过大 | 中 | 中 | tier + 时间窗 + 行数上限 |
| 隐私泄露 | 中 | 高 | 默认拒绝 + 脱敏 + 审批 + 审计 |
| 导入污染生产 | 低 | 极高 | 目标环境白名单 + 审批 + dry-run + 账本回滚 |
| 模式漂移 | 中 | 中 | 列指纹 + 版本校验 + tolerant 模式 |
| 长任务运维困难 | 中 | 中 | task/batch 状态 + metrics + 错误明细 |
| 规则维护成本 | 高 | 中 | 注册表按域增量覆盖 + 由测试驱动的规则 |

---

## 11. 结论

1. 这个需求成立，而且比「备份还原」更准确的定位是**业务数据包**：选择、闭包、分层、重映射、校验、审计。
2. **nop-task + nop-batch 是合适的主干**，但职责必须切清：task 编排/审批/续跑，batch 单实体分块读写/幂等，业务服务承担闭包规则、身份、派生重算与域校验。
3. 平台已经具备大部分零件：物理导入导出（C1）、实体导出与字段权限（C2）、夹具包的分层导入语义（C4）、批处理引擎（C7）、任务编排（C8）。**缺的是三者之间的业务层**：闭包规划器、导入账本、ID 映射持久化、冲突策略、校验器、审批治理。
4. 最小有价值闭环是**只读导出**（P0）：风险低、场景多（测试准备、复现、诊断、工单），并能立刻验证闭包/脱敏/规模这三个最不确定的点。
5. **导入必须先有账本、回滚、校验和审批**，再谈生产恢复；否则「能导入」会变成「敢不敢导入」的问题。
6. 不建议新造一套「备份系统」；建议在现有 nop-batch/nop-task/ORM 语义上做**业务 bundle 层**，与 `nop-orm-migration`（物理搬迁）、`nop-batch-exp`（表级 ETL）、`FixtureBundle`（测试语义）保持清晰边界。

---

## 12. Open Questions

- [ ] 「某个用户的数据」在 ERP 中的权威归属表达式由谁维护？域文档、ORM 元数据，还是独立注册表？
- [ ] 主数据 base 层的「最小基线包」是否复用 `FixtureBundleDemoSupport.MD_ENTITIES`（25 个主数据实体）？还是按场景裁剪？
- [ ] 历史数据的 tier 定义由谁裁定？每域是否需要 `history registry`？
- [ ] 派生数据的重算入口是否统一为域级 `recalculate(ids)` 服务？没有该服务的域如何降级？
- [ ] 导入后的「激活」是否必须走业务动作？测试数据需要可继续流转到什么程度？
- [ ] 附件文件的保留与合规：包内文件是否允许长期保存？如何删除？
- [ ] 诊断包是否需要密码学签名与链式保管？签名密钥由谁持有？
- [ ] 跨方言（H2 测试 / MySQL 生产）是否必须支持？夹具当前是 Non-Goal。
- [ ] bundle 引擎落在 `nop-batch-biz`、新模块，还是应用层？这决定 plan-first 的范围。
- [ ] 与 ETL roadmap WI6/WI7 如何合并，避免两套导入语义？
- [ ] 序列回写是否允许？不回写时的 ID 冲突如何长期规避？
- [ ] 是否需要导入前的「目标环境声明」（如 `allowImport: true` + 环境指纹），防止误导入生产？

---

## 13. 后续设计裁定（2026-12-21 讨论 + 双独立评审）

> 本节记录初稿之后与用户讨论确定的约束，以及两个互相独立的架构评审（同一问题集、互不可见、各自以「十年后仍合理」为准）的结论汇总。P0/P1 仍为实施阶段标度；本节不改变第 4 节的严重度标度。

### 13.1 已固定的约束（用户裁定，取代本文相关建议）

1. **方言兼容不是设计目标**：系统必然有 Nop ORM 模型，业务读写以 ORM/EQL 为准。§4.10 的跨方言讨论降级为一条边界：导入不使用裸 `jdbc-writer` 拼接方言 SQL；不承诺 H2/MySQL 等跨方言回放。
2. **包格式收敛为 zip**：zip 内为文件清单 + 每文件 hash。清单同时承载最小语义元数据（层、加载序、业务键、列指纹、删除模式、capture gaps）——hash 只证明完整性，不能表达顺序与身份。§7.3 的目录形态视为 zip 解包后的视图。
3. **范围由 DSL 描述，执行动态展开为 nop-task + nop-batch**，不新建第三种运行时。

### 13.2 DSL 形态裁定

#### 两类「范围」不是一回事

- **导出范围 = 选择**：root（用户/组织/单据/时间/状态）+ 闭包规则 + 历史层级 + 脱敏。这是「数据抓取 DSL」。
- **导入范围 = 包内容（manifest 数据）+ 策略**：行集由包决定，DSL 只描述冲突、身份、激活、校验。
- 若让用户再写一个导入 DSL 描述行集，就会出现「包」与「DSL」两个真相源，必然漂移。**导入 DSL 不得描述行集。**

建议两个模型（可共用一个 `bundle.xdef` 命名空间）：

| 模型 | 作者 | 内容 | 生命周期 |
|------|------|------|----------|
| `bundle-plan.xml` | 导出方 / 业务 | root、闭包覆盖、历史窗、脱敏、输出限制 | 随场景 |
| `bundle-import-policy.xml` | 导入方 / 目标管理员 | 冲突模式、身份模式、激活、校验门、目标环境声明 | 随环境 |

#### 三层模型：结构知识 / 场景意图 / 执行模型

1. **实体注册表**（域模块，`*.bundle.xml`）：实体与关系的 role、边界、业务键、历史 tier、归属表达式、派生/校验 bean。这是长期演化的主体，按域维护。
2. **场景计划**（`bundle-plan.xml`）：只写本次场景的 root、深度、时间窗、行数上限、脱敏级别、冲突模式等；不得重定义结构事实。
3. **执行模型**（nop-task + nop-batch）：由宏展开和运行时参数化产生，不按场景手写。

`effectivePlan = registry snapshot + scenario plan`，两者共同计入 `planHash` 并写入 manifest。

#### 为什么需要新 DSL，但只应是一个薄层

现有 `task.xdef` / `batch.xdef` 不表达「闭包角色、业务键、历史 tier、脱敏、导入策略」；把这些直接写进 task 步骤图会让业务意图与执行结构混杂，无法复用、校验、审批、预览。但也不应另造运行时：`customType` 机制允许 `bundle:Execute` 在模型加载期展开为 task 节点（`TransformCustomStepHelper.transformCustomStep` 优先查找 `<TagName>-generator`，可返回任意 XNode），而 `batch:Execute` 已证明「宏标签把批任务编译进 task 作用域」的模式可行（`batch.xlib:11-60`）。

#### 动态展开的粒度

- **模型级（加载期）**：阶段骨架（prepare → closure → per-entity → seal → approval → publish）由 `bundle:Execute-generator` 展开为固定 task 结构。
- **条目级（运行期）**：实体工作清单是数据依赖的，用 `loop itemsExpr` + 每实体一个 `batch:Execute`，每个批任务有独立 `taskKey`、状态、错误与并发。
- **不建议**按实体静态生成 step：368 个实体 × 场景数会模型爆炸，且闭包结果运行时才知道。

#### 工作清单必须物化

`loop`/`fork` 的 items 不随 `saveState` 持久化，恢复时由 `itemsExpr` 重算（`docs-for-ai/03-modules/nop-task.md:73`）。因此闭包产出的「实体 → 主键集合/行数/截断原因」必须先落到文件或数据库表，`itemsExpr` 只读它；这同时是进度、审计与重放的基础。

#### 最小形态示意

```xml
<!-- bundle-plan.xml：场景意图（结构规则在域注册表，不在此重复） -->
<bundlePlan name="sal-order-10086" version="1">
  <export>
    <root entity="app.erp.sal.dao.entity.ErpSalOrder">
      <filter><eq name="code" value="${orderCode}"/></filter>
      <limit>1000</limit>
    </root>
    <closure depth="2">
      <override entity="app.erp.sal.dao.entity.ErpSalQuotation" role="linked"/>
    </closure>
    <history entity="app.erp.sal.dao.entity.ErpSalOrderLog" tier="status-log" sinceDays="90"/>
    <mask entity="app.erp.md.dao.entity.ErpMdPartner" column="bankAccount" rule="keep-last4"/>
    <output format="csv" zip="true" maxRowsPerTable="1000000"/>
  </export>
</bundlePlan>

<!-- import-policy.xml：环境策略，不描述行集 -->
<importPolicy name="to-test" targetEnv="test">
  <conflict default="SKIP">
    <table entity="app.erp.md.dao.entity.ErpMdPartner" mode="UPDATE_BY_KEY"/>
  </conflict>
  <identity mode="REMAP_ID"/>
  <activation mode="NONE"/>
  <verify level="BUSINESS"/>
</importPolicy>
```

#### 执行入口示意

```xml
<task x:schema="/nop/schema/task/task.xdef" xmlns:x="/nop/schema/xdsl.xdef"
      x:extends="/nop/task/lib/common.task.xml,/nop/task/lib/batch-common.task.xml"
      xmlns:bundle="/nop/bundle/xlib/bundle.xlib">
  <input name="planPath" mandatory="true"/>
  <input name="policyPath"/>
  <steps>
    <bundle:Execute mode="export" planPath="${planPath}" xpl:lib="/nop/bundle/xlib/bundle.xlib"/>
  </steps>
</task>
```

`bundle:Execute-generator` 展开为固定骨架；骨架内的实体循环调用 `batch:Execute`（示意见 §7.4）。

#### 方案对比

| 方案 | 优点 | 缺点 | 结论 |
|------|------|------|------|
| 直接写 nop-task XML 表达选择 | 零新 DSL | 意图与执行混杂；不可复用；无法独立校验/审批；场景一变就改流程 | 否 |
| 只用 nop-batch + 自定义 provider | 数据面直接 | 闭包逻辑藏进 provider；无多阶段/审批/续跑；无法声明历史与策略 | 否 |
| 每实体 codegen 成 batch XML | 可读 | 模型爆炸；闭包运行时才确定；生成物维护成本高 | 否 |
| 新 DSL + 自有运行时 | 完全自由 | 重造 task/batch 全部能力（状态、并发、断点、观测） | 否决 |
| **薄 DSL + 宏展开 + 稳定骨架 + 运行时条目循环** | 意图清晰；复用两引擎；可校验/审批；长期稳定 | 需要一个展开器与计划模型 | **推荐** |

### 13.3 六项长期决策：双独立评审共识

两个评审互不可见，以下条目**结论方向一致**（具体措辞与表格见各自报告）：

| 问题 | 共识裁定 | 一致度 |
|------|----------|--------|
| Q1 闭包/归属注册表 | 域模块内声明式 XML（`_vfs/erp/<domain>/bundle/*.bundle.xml`），xdef 约束；结构默认值可由 ORM 推导，例外显式声明；场景 plan 只覆盖场景维度；启动/CI 覆盖门对未分类实体 fail-closed | 强一致 |
| Q2 身份策略 | 三种模式按表显式：主数据业务键对账（不覆盖既有）、payload 剥 PK 重映射、诊断/恢复 PRESERVE_ID；ID 映射是持久产物；序列对齐必须显式并验证，绝不静默回写 | 强一致 |
| Q3 导入路径 | 原始行写入是唯一原语；业务动作「激活」是独立的后续阶段，必须在 VERIFY 之后；派生数据由域级 recalc 负责并对比包内值；三级校验（结构/业务/抽样）不过不得 ACTIVE | 强一致 |
| Q4 代码落位 | 新建平台模块 `nop-data-bundle`，不扩 `nop-batch-biz`；域注册表与域适配留应用层；生产代码不依赖 `nop-autotest`；WI6 作为 bundle 的单实体导入门面、WI7 只做物理 exp 的 Web/API | 强一致 |
| Q5 历史与逻辑删除 | 历史 tier 在域注册表声明；逻辑删除是包的维度（ACTIVE_ONLY / INCLUDE_DELETED / DELETED_ONLY），manifest 逐表记录；测试默认不导入已删行，恢复/归档模式显式处理；capture gaps 结构化而非单个计数 | 强一致（恢复语义措辞不同） |
| Q6 账本与幂等 | 运行状态复用 nop-task/nop-batch；另建永久薄业务账本 + 行级导入账本；不造第三套状态机；跨进程重入靠唯一约束、稳定 taskKey、fencing；大包整包原子性只能靠账本 + 可见性门 | 强一致 |

### 13.4 分歧与裁定

- **ID 映射的权威存储**：A 主张文件分片 + 索引，B 主张目标库账本表同事务。**裁定**：目标库行账本为权威（与数据行同事务、可回滚），文件导出（`idmap/*.csv`）只作可携带投影。两者不冲突，B 的存储位置 + A 的投影格式。
- **业务账本状态粒度**：A 给出较长的阶段链（CREATED→PLANNING→EXPORTING→…→ACTIVE），B 只保留业务可见边界（CREATED→IMPORTING→VERIFIED→ACTIVE）。**裁定**：采用 B 的最小集合；更细的阶段进度由 task/batch 实例状态提供，业务账本不复制。
- **序列处理**：两者都要求显式对齐；B 指出「序列 cacheSize 的缓存失效机制未在仓库核实」。**裁定**：保留为实施前验证项；未验证前只报告、不自动 apply，非生产环境可手动对齐。
- **注册表的默认推导**：A 强调「ORM 默认推导 + 例外」，B 强调「纯声明 + 覆盖测试」。**裁定**：默认推导是降低维护量的手段，但 effective plan 必须落成可审计的注册表快照；两者结合。
- **历史 tier 编号**：两份报告编号不同（T0–T4 / T0–T5）但语义一致。**裁定**：文档与代码用语义名（current / owned / version / change-log / event / file），编号只作排序。
- **恢复是否需要已删行**：A 写「默认永不重建，恢复模式显式 AS_DELETED/AS_ACTIVE」，B 写「恢复恰恰需要已删行，归为不导入是错的」。**裁定**：同一语义的两种表述——默认排除，恢复模式显式包含并审批；B 的措辞更准确，A 的保护更严格，合并为「默认排除 + 恢复显式 + 审批」。

### 13.5 更新后的下一步

两个评审独立给出的「只做一件事」排序一致：

1. **只读导出垂直切片**：注册表 v1（含覆盖门）+ 闭包 + manifest/结构化 gaps + 10 万行规模验证。
2. **身份映射落盘 + 导入账本**：空测试库导入闭环。
3. **域 verifier / recalc**：派生数据可信化。
4. **PRESERVE_ID 恢复 + 序列栅栏 + 审批**：生产级恢复。
5. **归档回放、组织拆分、双环境对账**。

## 14. References

### 平台文档

- `docs-for-ai/03-modules/nop-task.md` — task 引擎、batch 集成、事务、挂起/恢复、graph 错误边。
- `docs-for-ai/03-modules/nop-batch.md` — batch 引擎、读侧语义、幂等、账本保留、规模边界。
- `docs-for-ai/02-core-guides/batch-dsl.md` — batch DSL、事务档位、成功/失败语义。
- `docs-for-ai/03-runbooks/fixture-bundle.md` — 夹具包契约（manifest/分层/导入语义）。
- `docs-for-ai/02-core-guides/logical-deletion.md` — 逻辑删除自动过滤与绕过。
- `docs-for-ai/02-core-guides/data-migration.md` — 物理数据搬迁管道。
- `docs-for-ai/03-modules/nop-file.md`、`nop-job.md`、`nop-sys.md`、`nop-auth.md`。

### 代码锚点

- `nop-batch/nop-batch-exp/src/main/java/io/nop/batch/exp/ExportDbTool.java:69`、`ImportDbTool.java:72`。
- `nop-batch/nop-batch-biz/src/main/java/io/nop/batch/biz/importexport/DefaultBizEntityExporter.java:36-61`、`DefaultBizEntityImporter.java:13-23`、`BizExportHelper.java`。
- `nop-batch/nop-batch-orm/src/main/java/io/nop/batch/orm/loader/OrmQueryBatchLoaderProvider.java:121-165`。
- `nop-batch/nop-batch-orm/src/main/java/io/nop/batch/orm/consumer/OrmBatchConsumer.java`、`.../support/OrmBatchHelper.java`。
- `nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/bundle/FixtureBundleExporter.java`、`FixtureBundleImporter.java`。
- `nop-batch/nop-batch-dsl/src/main/resources/_vfs/nop/batch/xlib/batch.xlib:11-60`。
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/task/task.xdef`（loop/suspend/graph/invoke/batch）。
- `nop-persistence/nop-orm-model/src/main/java/io/nop/orm/model/IEntityModel.java`、`IEntityRelationModel.java`（关系元数据）。
- `nop-persistence/nop-dao/src/main/java/io/nop/dao/api/IEntityDao.java`（findNext/pageIterator/batchLoadProps）。

### nop-app-erp

- `module-*/model/*.orm.xml`（19 个域模型）。
- `app-erp-all/src/test/java/io/nop/app/all/it/FixtureBundleDemoSupport.java`、`FixtureBundleImportBatchProcessor.java`、`TestErpFixtureBundleDirtyImport.java`。
- `app-erp-test-data/src/main/resources/_vfs/test-data/tables/README.md`、`load-order.txt`。
- `docs/design/master-data/data-migration.md`、`docs/design/batch-operation-patterns.md`。

### 仓库内既有分析/计划

- `ai-dev/backlog/nop-etl-platform-completion-roadmap.md`。
- `ai-dev/analysis/2026-10/2026-10-18-nop-platform-vs-etl-toolchains.md`。
- `ai-dev/analysis/2026-10/2026-10-18-nop-batch-vs-oss-batch-frameworks.md`。
- `ai-dev/design/nop-orm-data-migration-pipeline-design.md`。
- `ai-dev/lessons/19-doc-ssot-and-evidence-first.md`（本文的证据底账写法）。
