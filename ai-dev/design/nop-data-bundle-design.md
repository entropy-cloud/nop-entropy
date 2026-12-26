# 业务数据包（nop-data-bundle）设计

**范围**：`nop-data-bundle`（新平台模块）及其与 `nop-batch`、`nop-task`、`nop-orm`、`nop-biz`、`nop-auth`、`nop-file`、`nop-sys`、`nop-job`、`nop-wf` 的协作契约；应用侧域注册表与场景计划。
**状态**：草案（目标架构，未落地）。

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **业务数据包是三平面中的第三平面**：物理备份/恢复、物理子集搬迁、业务数据包。三者目标不同，不互相替代。
2. **业务包 = 选择 + 有界闭包 + 分层 + 双身份 + 结构化历史声明 + 校验 + 账本**。不是「表级 dump + zip」。
3. **三层模型**：域实体注册表（结构知识）、场景计划/导入策略（意图）、nop-task + nop-batch（执行）。不新建第三种运行时。
4. **导出范围是选择 DSL，导入范围是包内容 + 策略 DSL**。导入策略永不描述行集。
5. **运行状态复用 `nop-task`/`nop-batch`；业务账本薄而长期；行级导入账本是导入结果、回滚与审计的权威**。不造第二套状态机。
6. **默认原始行导入，业务动作「激活」是独立阶段；派生数据由域负责重算与校验**。VERIFY 不过不得完成。
7. **封包只读，导入产物写独立工作区**。包一旦 seal 就是不可变输入。

---

## 二、背景与动机

企业系统经常需要把一个「业务上自洽」的数据子集从一个环境搬到另一个环境：为测试准备真实业务流、复现缺陷、把可疑单据连同历史导出做诊断、给客户支持一个自包含包、在脏测试库里对账、误删后选择性恢复、关闭年度后归档、把子公司数据拆分上线。

物理备份能恢复整库，却不能选择、不能脱敏、不能跨环境重映射、不能诊断；表级 ETL 能搬表，却不懂实体引用、主数据层次、身份与业务不变量。现有平台零件各自解决了一部分：`nop-batch` 提供分块读写、重试、幂等、断点与并发；`nop-task` 提供多阶段编排、依赖图、挂起、续跑；`nop-batch-exp` 提供表级导入导出；`nop-batch-biz` 提供单实体查询导出与字段权限；`nop-autotest` 的夹具包提供了分层导入的语义原型；`nop-orm-migration` 提供物理搬迁。

缺的是三者之间的业务层：闭包规划、分层、身份映射、导入账本、校验与治理。本设计定义这一层。

**非目标**：物理备份/灾难恢复、分片搬迁、外部系统协议适配、任意 SQL 表级导出、跨方言精确回放、完整管理后台产品。

---

## 三、核心设计

### 3.0 术语

| 术语 | 含义 |
|------|------|
| sealed bundle | 已封包、只读的业务数据包（zip 或其解包目录） |
| import workspace | 导入过程中产生的可变产物目录，与 sealed bundle 分离 |
| base / payload / history / file | 共享主数据层 / 业务数据层 / 历史层 / 附件层 |
| effective plan | 域注册表快照 + 场景计划的合并结果 |
| boundary entity | 闭包在此停止、按业务键处理的共享主数据实体 |
| identity mode | 身份处理：业务键对账 / 剥 PK 重映射 / 保留 ID |
| conflict mode | 目标已存在行时的处理：跳过 / 按键更新 / 按 ID upsert / 总是插入 / 失败 |
| attempt | 同一导入 job 的一次执行尝试，用于 taskKey 与 fencing |
| lineage | 一组逻辑上相关的导入；缺省由稳定输入派生 |

### 3.1 定位：三个数据平面

| 平面 | 手段 | 选择粒度 | 身份 | 一致性目标 |
|------|------|----------|------|------------|
| 物理备份/恢复 | `pg_dump`、xtrabackup、binlog | 全库 | 原样 | RPO/RTO |
| 物理子集搬迁 | `nop-orm-migration` | 表/分片 | 物理路由 | 搬迁前后一致 |
| **业务数据包** | 本设计 | 业务根 + 闭包 | 可对账、可重映射 | 业务上自洽、可验证 |

本设计只处理第三平面。物理平面由 `docs-for-ai/02-core-guides/data-migration.md` 与数据库运维承担。

### 3.2 模块边界与依赖方向

**唯一依赖清单**（其他章节、roadmap 与测试守卫都引用本节，不复制）。依赖写实际 artifact，不写 packaging=pom 的聚合器：

`nop-data-bundle` 编译期依赖：

- `nop-batch-core`、`nop-batch-orm`
- `nop-task-core`
- `nop-orm`、`nop-dao`
- `nop-biz`
- `nop-auth-api`
- `nop-file-dao`
- `nop-sys-dao`

必需的运行期依赖：`nop-batch-dsl`（`batch:Execute` 宏在模型加载期即需要该 xlib）。

可选运行期依赖：`nop-credential-api`（需要 KMS 时加 `nop-credential-kms-vault`；包加密/签名密钥托管；未引入时由部署密钥库提供）。

明确**不依赖**：

- `nop-job`：由部署侧 job 配置调用 bundle 的 bean。
- `nop-wf`：审批通过 `IBundleApprovalGate` SPI；缺省 task `suspend`，应用可提供 `nop-wf` 适配器。
- `nop-autotest`：仅测试作用域。
- `nop-batch-exp`、`nop-batch-biz`、`nop-batch-jdbc`。

规则：

- 上述任何模块**不得反向依赖** `nop-data-bundle`。
- 业务行写入一律经 ORM。`nop-batch-jdbc` 不得用于业务行；staging/临时表须显式声明并由依赖守卫固化。
- 域注册表、域级重算/校验实现属于应用层。
- `nop-batch-biz` 不承载 bundle 实现；`IBizEntityImporter` 若需要通用导入，只能由**应用层装配**的门面 bean 委托 bundle。
- `nop-data-bundle` 先以单 Maven 模块落地，出现真实分层需要时才拆子模块。

### 3.3 核心对象契约

接口名是架构契约，不是实现清单。

| 对象 | 职责 |
|------|------|
| `IBundlePlanLoader` | 加载并校验计划/策略，产出 effective plan |
| `IEntityBundleRuleRegistry` | 解析实体/关系角色、边界、业务键、历史 tier、文件列、归属表达式、派生/校验 bean、权限策略、可延迟约束 |
| `IClosurePlanner` | 从 root 集合展开有界闭包，产出工作清单与 provenance |
| `IBundleWorkList` | 实体 → 主键集合/行数/截断原因，落盘、可重放 |
| `IBundleWriter` | manifest、表条目、文件清单、校验和、zip 封包 |
| `IBundleReader` | 读 manifest、校验完整性、按加载序提供表条目 |
| `IIdentityResolver` | 三种身份模式与业务键解析 |
| `IIdMappingStore` | `oldId → newId` 持久化（账本权威、文件投影） |
| `IImportLedger` | 行级导入账本：来源、目标、操作、before-image、状态、attempt |
| `IBundleJobLedger` | 业务账本：方向、包摘要、环境、模式、状态、运行时引用、attempt |
| `IDomainRecalculator` | 按聚合根重算派生数据并报告包内值 vs 重算值 |
| `IBundleVerifier` | 结构/业务/抽样三级验证 |
| `IBundleEventRebuilder` | 可选：VERIFY 后重建事件/outbox，幂等 |
| `IBundleActivationPolicy` | 允许激活的实体与 action allowlist |
| `IBundleApprovalGate` | 审批 SPI；缺省 task suspend，可选 `nop-wf` 适配器 |

### 3.4 包格式、CSV 契约与导入工作区

**sealed bundle 是只读输入；导入产物写独立工作区。**

```text
<bundle>.zip
<bundle-dir>/                    # 解包后的 sealed bundle（只读）
  manifest.json5
  summary.md
  base/<entity>.csv
  snapshots/<name>/<entity>.csv  # payload 的逻辑分组；name 由计划声明，缺省 main
  history/<tier>/<entity>.csv
  files/records/<entity>.csv    # nop_file_record 行
  files/objects/<sha256>        # 文件二进制，按内容寻址

<bundle>.import/<jobId>/          # 导入工作区（可变，永不进入 sealed bundle）
  idmap/<entity>.csv
  errors/<entity>.csv
  report/summary.md
  activation/<entity>.csv
```

命名契约见 §5（唯一出处）。

#### 加载序

`manifest.loadOrder` 是**同一阶段（layer）内**的表加载序唯一来源。**阶段顺序由 layer 固定**（§3.9 canonical 阶段），不允许 manifest 用 loadOrder 把 history 排到 payload 之前。跨层依赖由阶段顺序保证。

#### CSV 规范（纳入 `formatVersion`）

- 编码 UTF-8（无 BOM），换行 `\n`，RFC 4180 引号；最小引号（字段含分隔符/引号/换行，**或字段是空字符串时必须写 `""`**）。
- 表头 = 目标实体列 `code`，顺序 = 目标实体模型列顺序。
- **NULL 与空串**：未加引号的空字段 = NULL；`""` = 空字符串。
- 行序：按主键升序（keyset 顺序），保证可重放。
- 布尔 `true/false`；日期 `yyyy-MM-dd`；时间戳统一 UTC `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`（源为 LocalDateTime 时按计划 `timeZone` 解释后转 UTC；`timeZone` 是显式计划字段，缺省 `UTC`（禁止取进程系统时区），并必须写入 manifest）；小数按列声明的 scale 固定（保留尾零）；二进制 base64 单行带 padding。
- 导入严格解析，类型转换失败即行级错误。时间戳列：`TIMESTAMP` 类目标列按瞬时值装载；`LocalDateTime` 类目标列按 manifest `timeZone` 做逆变换。
- `formatVersion` 变更才允许改变规范；读取器对旧版本有显式兼容表。

#### manifest 契约

必须记录：`formatVersion`、`bundleName`、`semanticBundleId`、`requires`、`appVersionRange`、`planHash`、`registryVersion`、`sourceEnv`、`exportedAt`、`exportedBy`、`consistency`、`closureBoundary`、`captureGaps`、`bundleDigest`、`requestedImportPolicy`（信息性）、`timeZone`。可选记录 `dialect`（仅诊断，永不作为拒绝条件）。

每张表记录：`entity`、`layer`、`snapshot`、`businessKeys`（base 必填）、`loadOrder`、`rowCount`、`csv`、`sha256`、`columnFingerprint`、`maskedColumns`、`logicalDeleteMode`、`tier`（每个 CSV 单值）、`declaredTiers`、`capturedRows`、`gaps`。

文件清单 `files[]`：每个 `files/objects` 与 `files/records` 条目记录 `path`、`size`、`sha256`；`summary.md` 等非表文件同样列入。**每个文件都有 hash**，这是包的完整性权威。

- `requestedImportPolicy` 是请求/默认值，**不是权威**；effective policy 由目标方 `*.bundle-policy.xml` 决定并写入导入报告。
- hash 是完整性校验，不是防篡改；证据链由包级签名承担。
- 未知 manifest 字段读取时按已知键过滤（前向兼容）；未知 `formatVersion` 显式拒绝。
- 包内不得含明文密钥；未声明的敏感列默认拒绝导出。

#### 可重放性

「可重放」指**行集与每个数据文件的 hash 可重放**：同一 effective plan、同一源数据快照下，表 CSV 与 `files/objects` 逐字节一致。允许变化的元数据字段显式列出：`exportedAt`、`exportedBy`、`consistency.watermark`、`captureGaps[].at`、`sourceEnv` 的运行时探测值；它们不参与 `bundleDigest`。

#### 包安全与解包限制

- zip 条目必须是规范化相对路径；拒绝绝对路径、`..`、符号链接、设备文件（zip-slip）。
- 限制条目数、单条目解压大小、总解压大小与压缩比（解压炸弹），超限拒绝。
- 签名覆盖 manifest 与 `files[]` 的全部条目；密钥归属、轮换与访问由部署密钥库或 `nop-credential` 承担。

### 3.5 计划模型、字段定义与单一 owner

| 模型 | 内容 |
|------|------|
| `*.bundle-plan.xml` | 导出选择：root、深度/上限覆盖、历史窗口、脱敏、输出、一致性策略、导出逻辑删除模式、附件选择、change-log 选择 |
| `*.bundle-policy.xml` | 导入策略：目标环境、冲突、身份覆盖、导入逻辑删除与 delVersion 处置、激活、校验、审批（仅非生产）、`allowDrift`、`allowDuplicateLineage`、事件策略、序列风险接受、`tolerantRegistry`、`dedupKey` |

**导入策略永不描述行集**：行集由 manifest 决定。**effective plan = registry snapshot + scenario plan**。

#### owner 表（每个旋钮只属于一处）

| owner | 旋钮 |
|------|------|
| 域注册表 | 角色、业务键、历史 tier 及每 tier 导入模式、文件列、`boundaryMaterialization`、`stableExternalKeys`、`deferrable`、派生/校验 bean、`authBypass`、敏感列、excluded 引用处置 |
| 场景计划 | root、深度/窗口/上限覆盖、脱敏规则 + `maskSalt`、输出、一致性策略、导出逻辑删除模式、附件选择、change-log 选择、`timeZone` |
| 导入策略 | 冲突模式、身份覆盖、导入逻辑删除模式 + delVersion 处置、激活 allowlist、校验级别、审批（仅非生产）、`allowDrift`、`allowDuplicateLineage`、事件策略、序列风险接受、`tolerantRegistry`、`dedupKey`、`failureAction`；`targetEnv` 只能收窄部署配置 |
| 账本 | 运行时状态、attempt、行级结果 |

`nop.bundle.import.allow-preserve-id` 是部署级上限；策略请求更宽时被收紧，策略更严时以策略为准。`unverified` 不是派生模式，而是 `missing` 在测试模式下的报告值。

#### 字段定义

| 字段 | 定义 |
|------|------|
| `bundleDigest` | 语义字段规范化 JSON 的 SHA-256：`semanticBundleId`、`planHash`、`registryVersion`、全部表 CSV 的 `sha256`、`files[]` 的 `(path,size,sha256)`。排除易变元数据与 `requestedImportPolicy` |
| `targetEnvId` | 部署显式配置 `nop.bundle.target-env-id`（稳定标识） |
| `targetEnvFingerprint` | `targetEnvId` + 数据库产品/版本 + schema 指纹的 SHA-256；只用于 preflight 与报告，不参与 lineage |
| `mode` | 导入方向：`IMPORT \| RESTORE \| ARCHIVE_REPLAY`；导出方向：`EXPORT` |
| `lineageId` | 缺省 `sha256(canonicalJson(targetEnvId, bundleDigest, direction, mode))`；`allowDuplicateLineage=true` 时追加随机后缀并记账 |
| `registryVersion` | 注册表**正确性关键段**（角色/业务键/tier/文件列/边界/派生/校验/可延迟）规范化内容的 SHA-256；权限与展示字段不参与 |
| `appVersionRange` | 半开区间 `[minVersion, maxVersion)`，SemVer |
| `requires` | 依赖的其它 bundle 名；目标侧必须可解析 |
| `sourceEnv` | 部署标识 + 可选环境指纹 |
| `planHash` | effective plan 规范化 JSON 的 SHA-256；`maskSalt` 是显式计划字段，不随机生成 |
| `semanticBundleId` | `sha256(canonicalJson(bundleName, registryVersion, planHash))` 的前 32 位十六进制；标识语义内容，跨导出稳定 |
| `columnFingerprint` | 导出时为**源实体**列 `code` 按模型顺序连接后的 SHA-256；导入时计算目标实体指纹并做方向化比较（见 §3.10），指纹本身不是相等门 |

`registryVersion` 在 preflight 必须比对：不一致默认拒绝；仅当差异被判定为「不影响角色/业务键/tier/文件列/边界/派生」且 `tolerantRegistry=true` 并经审批才继续，差异写入报告。角色、业务键、tier、文件列、边界模式、派生/校验声明、可延迟声明任何变化一律拒绝并要求重新导出。

#### 规范化

- `canonicalJson(obj)`：键按字典序、无空白、字符串转义固定、数字不用指数；嵌套对象递归。
- 所有 hash 的输入都是单个 `canonicalJson` 字符串（不是多参数拼接），避免边界歧义。
- `planHash` 的输入包含：root、深度/窗口/上限、mask 规则 + `maskSalt`、输出、一致性策略、导出逻辑删除模式、附件/change-log 选择、`timeZone`，以及 effective registry 的正确性关键段快照。

#### 计划与策略元素

计划：`root`、`closure`（仅深度/上限）、`history`（窗口；tier 由注册表）、`mask`、`output`、`consistency`、`logicalDelete`、`attachments`、`changeLog`、`timeZone`。
策略：`targetEnv`（收窄）、`conflict`、`identity`、`logicalDelete`、`delVersion`、`activation`、`verify`、`approval`、`allowDrift`、`allowDuplicateLineage`、`eventPolicy`、`sequenceRiskAcceptance`、`tolerantRegistry`、`dedupKey`、`failureAction`。

### 3.5.1 DSL 到执行的展开

- `bundle:Execute` 是 `customType` 扩展点；`bundle:Execute-generator` 在模型加载期把计划/策略展开为固定 task 骨架。
- **canonical 阶段名**（唯一一套，骨架与 §3.9 同名）：
  - 导出：`prepare → select → expand → classify → write → seal → approve → publish`
  - 导入：`preflight → plan → approve → load-base → load-files → load-payload → load-history → fixup → recalc → verify → [ATOMIC 提交点] → sequence → events → activate → finalize`
- 实体集合是运行时数据依赖的：阶段内部用 `loop itemsExpr` + 每实体一个 `batch:Execute`，不按实体静态生成 step。
- 工作清单必须**先物化**再进入 `loop`：`loop`/`fork` 的 items 不随 `saveState` 持久化，恢复时由 `itemsExpr` 重算；`itemsExpr` 必须是确定性纯函数。
- 计划模型可存放在 VFS 或数据库资源源，并由资源模型缓存失效机制热更新。

理由：计划是业务意图，task 是执行结构。把选择条件直接写进 task 步骤图会让每次业务选择变化都改流程定义，且无法独立校验、审批、预览。

### 3.6 域注册表与有界闭包

#### 角色（以 FK 为规范键）

每条 to-one 关系（FK）只有一个规范角色；逆向 to-many 视图的角色由同一 FK 派生，不能独立声明成矛盾值。注册表按 FK 声明，覆盖门同时检查两个视图一致。

| 角色 | 语义 | 导出动作 | 导入动作 |
|------|------|----------|----------|
| `owned` | 聚合内子表/行/日志 | 必带（随父） | 随包插入并重映射 |
| `reference` | 强引用 | `always-include` 或 `require-existing`（每关系显式） | 悬空即拒 |
| `shared-base` | 共享主数据 | 按 `boundaryMaterialization` | 按业务键对账，不覆盖 |
| `linked` | 关联业务单据 | 按场景深度（to-one 与 to-many 同一深度语义） | 按策略 |
| `history` | 日志/版本/快照 | 按 tier 与时间窗 | 按 tier 模式 |
| `excluded` | 系统表、缓存、临时表、会话 | 不导出 | 不导入 |

**没有名称启发式**：不得用 `*Log`/`*Version` 通配静默决定角色。覆盖门要求每个实体、每条关系、每个 `stdDomain="file"` 列都被显式分类（可用 `x:extends` 复用域默认，但 effective 结果必须可枚举、可审计）。未分类即 `nop.err.bundle.registry-missing-rule`。`shared-base`/`reference` 目标必须能解析业务键。

**系统层与文件层在注册表之外**：`nop_file_record` 与文件对象由 §3.11 的文件契约处理；`nop_sys_change_log` 是 change-log 证据层，只能显式导出到只读分析包，默认不导入。

#### 有界闭包

- `shared-base` 是边界：命中时批量加载目标行、解析业务键，记录 `(entity, sourcePk, businessKey)`。
- `boundaryMaterialization`（注册表）：`materialize`（完整行写 base）或 `reconcile-only`（只记键）。策略只能在注册表允许范围内选择。`reconcile-only` 且目标缺失时 preflight 以 `nop.err.bundle.dangling-ref` 失败（空目标库应选 `materialize`）。
- `linked` 有深度上限；`owned` 只沿聚合所有权，不沿反向集合。
- 达到上限即截断并记录原因。

#### 算法契约

```text
frontier = roots(entity -> pk set)
work     = disk-backed per-entity pk set
visited  = disk-backed per-entity pk set
level    = 当前 BFS 层（每跳递增，深度预算按层扣减）
while frontier not empty and limits not exceeded:
    nextFrontier = empty
    for (entity, ids) in frontier:                 # 只读本轮 ids
        newIds = ids.filter(pk => !visited.contains(entity, pk))
        if newIds.empty: continue
        for pk in newIds:
            visited.add(entity, pk)
            work.add(entity, pk)
        rows = orm.batchLoad(entity, newIds)        # 分批 IN；每个 (entity,pk) 只展开一次
        emit rows with provenance
        for row in rows:
            for rel in entity.toOneRelations:
                if role(rel) in {owned, reference}:
                    nextFrontier[rel.target] += row.refValue
                if role(rel) == linked and level < maxDepth(rel):
                    nextFrontier[rel.target] += row.refValue
                if role(rel) == shared-base:
                    boundaryRow = orm.batchLoad(rel.target, row.refValue)
                    boundary.append(entity, row.pk, businessKey(boundaryRow))
                    if materialize(rel.target):
                        baseRows.append(boundaryRow)
            for fileCol in entity.fileColumns:
                fileIds += row.fileValue(fileCol)
        for rel in entity.toManyRelations:
            if role(rel) == owned:
                nextFrontier[rel.child] += query(child where fk in newIds)
            if role(rel) == linked and level < maxDepth(rel):
                nextFrontier[rel.child] += query(child where fk in newIds)
    frontier = nextFrontier                         # 双缓冲；自引用边不会丢
    level += 1
```

- frontier 合并用外部排序/归并去重（分片文件或嵌入式键值库），不驻留无界集合。
- 每行 provenance（root/reference/owned/linked/history 及来源主键）可审计。
- 主键集合非空、排序键非空。
- 闭包结果、上限、截断原因、边界清单、`consistency` 写入 manifest。闭包读取不经过 GraphQL/BizModel 的数据权限层；`IClosureAuthFilterProvider` 必须为每实体提供与 data-auth 规则等价的行过滤。不可用时导出记 `authApplied=false`，生产导出需审批。

#### 历史展开

- 规则：`entity`、`tier`、`ownerKey`（join 列或业务键）、`timeColumn`、`window`、`importMode`。
- `ownerKey` 是 join 列：按 payload 主键集合分批查询。
- `ownerKey` 是业务键：先从 payload 行解析出键集合再查询；键非唯一时显式 `FAIL`，不猜测。
- 每个 `(entity, tier)` 记 `declared / captured / gaps`。
- 历史在 `load-history` 阶段导入（payload 与 files 之后），引用 payload 新 ID 的历史行经同一映射改写；历史行的文件列用已建立的 file 映射。
- `change-log` 由计划的 `changeLog` 元素显式选择（实体、列白名单、时间窗）；manifest 的 `layer=change-log` 条目只允许导入到只读分析目标，普通导入在 preflight 无条件拒绝。

#### 被排除目标的引用

payload 中指向 `excluded` 目标的 FK，每个目标声明其一：`preserve-stable-id`（目标行必须存在）、`nullify`（可空列）、`resolve-by-stable-key`。未声明即 preflight 失败。

### 3.7 身份、映射与序列

#### 身份模式（唯一定义处）

| 模式 | 语义 |
|------|------|
| `RECONCILE_KEY` | 按业务键查找；命中则复用，**缺省不覆盖**；缺失才插入。显式选择 `UPDATE_BY_KEY` 才更新。记录 `oldId → existingId` |
| `REMAP_ID` | 剥 PK 由目标序列生成；to-one FK 经映射改写；悬空拒绝 |
| `PRESERVE_ID` | 保留原 ID；目标已存在时由冲突模式决定 |

归属：注册表给每实体默认；策略可按表覆盖。冲突模式只描述「目标已存在时怎么做」。

#### identity × 命中类型（二维判定）

命中类型按优先级：`byId`（仅 PRESERVE/目标已有该 PK）→ `byBusinessKey`（声明了业务键）→ `byDedupKey`（策略声明）。

| 身份 | byId 命中 | byBusinessKey 命中 | byDedupKey 命中 |
|------|-----------|--------------------|-----------------|
| `RECONCILE_KEY` | 若键相等→复用；键不等→`FAIL`（PK 被他人占用） | `SKIP`（缺省）或 `UPDATE_BY_KEY`；都写 `oldId→existingId` | 不适用 |
| `REMAP_ID` | 不适用（PK 已剥） | 不查业务键；仅当 `dedupKey` 恰好是业务键时才 `SKIP` 并写映射 | `SKIP` + 写映射 |
| `PRESERVE_ID` | `SKIP` / `UPSERT_BY_ID` / `FAIL`；`UPDATE_BY_KEY` 仅当业务键相等 | 不同 PK → `FAIL`（或显式 `ABANDON_PRESERVE` 转为 `RECONCILE_KEY` 并写映射）；同 PK 且键相等 → `UPDATE_BY_KEY` | 不适用 |

- 任何 `SKIP` 都必须写 `oldId→existingId` 映射，否则后续 FK/file 改写会悬空。
- 业务键命中多行 → `FAIL`（业务键必须唯一）。
- 冲突模式枚举统一为 `SKIP | UPDATE_BY_KEY | UPSERT_BY_ID | INSERT_ALWAYS | FAIL`。
- 合法性：`RECONCILE_KEY` 不允许 `UPSERT_BY_ID`/`INSERT_ALWAYS`；`REMAP_ID` 不允许 `UPSERT_BY_ID`/`UPDATE_BY_KEY`；`PRESERVE_ID` 允许全部，但 `UPDATE_BY_KEY` 受上面的键相等约束。
- 任何会落到不同 PK 的非 `FAIL` 结果都必须写映射；做不到即 `FAIL`。
- 冲突模式非法组合在 preflight 拒绝。

#### 业务键

优先级：

1. 注册表显式声明。
2. `orm:bizKeyProp`。
3. ORM `<unique-key>`：排除含 `delVersion`、`version`、审计列的键；按列数升序、键名升序取第一个。
4. 失败。

多 UK 实体由注册表显式消歧。稳定外部标识标记 `stableExternalKeys`：永不重映射、永不脱敏，只能整体排除。

#### ID 映射

- **权威**：目标库账本表，与导入行同事务，唯一约束 `(jobId, entityName, oldId)`。
- **投影**：`idmap/<entity>.csv`。
- 条目：`oldId,newId,kind(business-key-hit | insert | preserve | file),targetEnv,planHash,runId`。
- 映射按 job 隔离；同一 lineage 的不同 job 不共享映射，除非显式声明复用并记录。

#### 序列

- `REMAP_ID`：序列自然推进。
- `PRESERVE_ID` 或目标已有更大 ID：`sequence` 阶段做栅栏（行锁抬到 `max(importedId,current)+1` 并失效缓存），在 `verify` 之后、`events` 之前。
- 缓存失效机制必须验证。未验证时 `PRESERVE_ID` 不得 `COMPLETED`：只允许 `sequenceStatus=RISK_ACCEPTED`（审批 + 账本）或报告模式。
- 栅栏在导入事务之外，产生序列空洞是可接受代价；失败即 `nop.err.bundle.sequence-align-failed`。

#### 悬空引用

不在包内映射、且目标库不存在的引用值 → `nop.err.bundle.dangling-ref` 拒绝。

### 3.8 账本、幂等与回滚

#### 状态归属与权威

- **运行真相**：`nop_task_instance`（已有 `bizKey/bizObjName/bizObjId/jobInstanceId`）与 `nop_batch_task`（`UK(taskName,taskKey)`，`nop-batch/model/nop-batch.orm.xml:131-134`）/`stateStore`/`historyStore`。
- **业务账本**：`bundle_job`（双向薄账本；两个方向的状态机见下。导出只记业务可见状态，细粒度进度仍以 task/batch 为准）。
- **行级账本（导入结果权威）**：`bundle_import_row`，唯一键 `(bundleJobId, layer, snapshot, tier, entityName, sourceRowKey)`，记录 `targetRowId/op/beforeImage/status/attempt`，与业务行同事务提交。`layer/snapshot/tier` 均 NOT NULL，用哨兵 `main`/`current`/`-` 表示不适用，避免 SQL UNIQUE 对 NULL 不去重。

冲突优先级：运行时状态决定「任务是否还在跑」；行账本决定「哪些行真的被写过」；业务账本决定「业务上是否完成」。不一致时以行账本核对数据，以业务账本对外报告，并记录不一致。

#### job 状态机（按 direction）

- IMPORT：`CREATED → IMPORTING → VERIFIED → COMPLETED`；`ROLLED_BACK`、`QUARANTINED`、`CANCELLED` 为终态；`FAILED` 仅用于未写入或未补偿且可重试的失败，可经新 attempt 回到 `IMPORTING`。
- EXPORT：`CREATED → EXPORTING → SEALED → PUBLISHED`；`FAILED`、`CANCELLED` 为终态。
- 失败终态唯一映射：`failureAction=ROLLBACK → ROLLED_BACK`；`failureAction=QUARANTINE → QUARANTINED`。`QUARANTINED` 不得经 `FAILED` 重入，只能由管理员显式解除隔离后新建 attempt。

- `COMPLETED` = 导入与校验通过、账本闭合；**不表示业务单据已激活**。
- 激活单列：`activationStatus = NONE | PARTIAL | COMPLETE | FAILED`。
- 审批拒绝/超时 → `FAILED`（reason 记录）；恢复必须显式 resume/重驱动，不自动。
- 两个方向共用 `bundle_job` 表，以 `direction` 区分；状态集按方向各自独立，不共享状态机。导出在 `SEALED` 之后才有 `bundleDigest`，在此之前不参与导入幂等键。

#### 行账本枚举

- `op`：`INSERT | UPDATE | SKIP | FAILED | ACTIVATE`
- `status`：`PENDING | APPLIED | ROLLED_BACK | FAILED`

#### 重入算法

- 同一 attempt 重跑：loader 跳过 `status=APPLIED` 的行，重试 `FAILED` 行。
- 新 attempt：由 `bundle_job` 条件更新（`attempt = attempt + 1`）分配；旧 attempt 的写入被 fencing 丢弃；新 attempt 可接管 `PENDING/FAILED` 行，`APPLIED` 行不重做。
- `FAILED → IMPORTING` 只经上述条件更新，不允许直接改状态。

#### 键与 fencing

- 幂等键：`lineageId`（§3.5）。重复提交默认拒绝；`allowDuplicateLineage=true` 时生成新 lineage。
- `sourceRowKey`：复合主键规范化编码（列序固定、类型标签、长度前缀）；超长时取 SHA-256 并记录原文位置。字段长度上限 200。
- `taskKey`：`<stage>:<bundleJobId>:<attempt>:<entity>`，其中 stage ∈ `base/files/payload/history/activation`；`taskName` 按 stage 命名（`bundle.import.base` 等）。`bundleJobId` 为 32 位；`taskKey` 超长时对 entity 段取短 hash。
- `historyStore` 的 recordKey 与 attempt 无关，但**不承担跨 attempt 幂等**：平台记录表按 `(batchTaskId, recordKey)` 存储，新 attempt 即新 `batchTaskId`；跨 attempt 去重以行账本唯一键为准。
- 所有账本写入用条件更新（`status`/`attempt`/`execCount`）；旧进程不能覆盖新进程。
- 不假设 task 能跨进程 resume：重入以账本重驱动为准。

#### 审批门

任何导入写入（`load-base` 之前）必须经过审批门或显式豁免。**生产目标永远不允许豁免**；策略 `approval` 豁免只对非生产生效，校验器对「生产 + 豁免」直接拒绝。

#### 事务模式

- `ATOMIC`（预估行数 ≤ `nop.bundle.atomicity.single-txn-max-rows`，缺省 10000）：
  - 覆盖 `load-base → load-files(DB 行) → load-payload → load-history → fixup → recalc → verify` 的单一事务，**提交点在 `verify` 之后**；失败整包回滚。`sequence/events/activate/finalize` 在提交之后，不属该事务。
  - **不覆盖**：文件二进制（外部存储，用 staging + 补偿删除）、序列栅栏（非事务，后置且接受空洞）、外部事件。
  - 行账本随业务事务回滚 → 失败行记录写独立审计事务与 `errors/*.csv`，不依赖行账本。
- `LEDGERED`（超过阈值）：按表/chunk 事务 + 行账本 + 可见性门；单表失败该表回滚、job 记 `FAILED`，可补偿回滚。
- 模式记录在 job；同一 job 不混用。

#### 回滚

- `ATOMIC`：数据库事务回滚；文件 staging 删除；序列空洞记录。
- `LEDGERED`：补偿式，按账本逆拓扑：`INSERT` 删除 `targetRowId`；`UPDATE` 还原 before-image；`SKIP` 不动；base 对账行不删除（可能被其他数据引用），只记录。
- 每步校验目标行仍等于导入后指纹；被改过则停下报告。
- 回滚步骤入账本，条件更新 + attempt fencing，可安全重试。
- 文件按内容 hash 引用计数。
- **激活之后不可按导入回滚**：只能业务补偿，账本标 `rollbackMode=business`。
- `LEDGERED` 失败终态由策略 `failureAction` 决定：`ROLLBACK`（自动补偿）或 `QUARANTINE`（保留已提交表、隔离目标库、人工处置）；缺省 `QUARANTINE`，因为自动删除可能破坏并发业务写入。`QUARANTINE` 落 `QUARANTINED` 状态。

#### before-image 与保留

- before-image 只存回滚必需列；敏感列加密或遮蔽存储。
- `nop.bundle.ledger.retention-days` 缺省 **0 = 不清理**；只有回滚窗关闭、幂等窗关闭、审计/法务保留期满才允许清理，清理前归档。
- 包/工作区文件独立 TTL。
- 账本是 bundle 操作的审计权威；`nop_sys_change_log`（缺省 90 天）不代替它。

### 3.9 执行模型：nop-task 编排 + nop-batch 数据面

| 层 | 负责 | 不负责 |
|----|------|--------|
| `nop-job` | 周期触发、集群分片、cancel/rerun、超时 | 闭包、数据读写 |
| `nop-task` | 阶段编排、图、循环、并行、审批挂起、失败分支、每步重试/超时/限流/断点 | 大表分页、chunk 事务、行级重试 |
| `nop-batch` | 单实体分页读、chunk 处理、文件/ORM 写、并发、重试/跳过、`historyStore`、分区派发 | 跨实体闭包、业务决策、审批、manifest 语义 |
| 业务服务 | root 查询、归属表达式、闭包规则、派生重算、状态机激活、域校验 | 分页/并发/文件格式 |

#### 导出阶段

`prepare`（计划、effective plan、权限、环境）→ `select`（root 查询，写 root 集合）→ `expand`（闭包、边界、文件 ID、provenance）→ `classify`（分层、全局加载序）→ `write`（每实体 batch；文件对象）→ `seal`（manifest、hash、summary、zip）→ `approve`（生产必选挂起）→ `publish`（受控下载、保留期）。

#### 导入阶段

`preflight`（manifest/签名/列集合/应用版本范围/注册表版本/权限/磁盘/目标环境/漂移门）→ `plan`（拓扑序、矩阵校验、预估、`ATOMIC`/`LEDGERED`）→ `approve`（写入前）→ `load-base` → `load-files` → `load-payload` → `load-history` → `fixup`（FK 环与 file 所有者）→ `recalc`（派生重算，入账本）→ `verify`（三级）→ [ATOMIC 提交点] → `sequence`（序列栅栏）→ `events`（仅重建）→ `activate`（可选）→ `finalize`。

`fixup`：可空 FK 环的二次更新、`nop_file_record.bizObjId` 统一改写；入账本、可重试，最后校验。

失败分支：`ATOMIC` 整包回滚；`LEDGERED` 表级 fail-fast → 记账 → `ROLLBACK` 或 `QUARANTINE`；不得把半成品标为 `COMPLETED`。

#### 导入副作用策略

导入会经过 ORM 拦截器（字段级变更日志、事件/outbox 等），不得假设「不触发」。策略在 manifest 与报告记录：

| 策略 | 变更日志 | 业务事件/outbox | 适用 |
|------|----------|-----------------|------|
| `SUPPRESS`（缺省） | 抑制 | 抑制 | 测试准备、诊断回放 |
| `AUDIT_ONLY` | 允许（同事务） | 抑制 | 需要审计的恢复 |
| `FULL` | 允许 | 允许 | 经审批的生产恢复 |

- 抑制必须由平台支持的会话级开关/上下文实现；没有该开关时 preflight 以 `nop.err.bundle.side-effect-unsupported` fail-closed，不得带副作用静默导入。
- `ATOMIC`：变更日志行与数据同事务，回滚一致。
- `LEDGERED`：补偿回滚按 `(entityName, entityId, 时间窗)` 删除变更日志行，或显式保留并声明。
- outbox/事件行必须在**写入时**抑制（同事务）；提交后不得再依赖清理。`events` 阶段只做 `eventPolicy=rebuild` 的重建（幂等、入账本）。`LEDGERED` 下若无抑制开关且包内含事件实体，导入被拒绝。
- 该能力可能需要 `nop-orm`/`nop-sys` 扩展（受保护区，plan-first）。

#### 每实体批任务

- 独立 `taskName` + `taskKey`（§3.8）。
- loader 从工作清单分页并跳过行账本已 `APPLIED` 的行；processor 投影/脱敏/归一化；consumer 写文件或数据库并回写行账本。
- 并发与限流：生产有界专用池；受 `nop.batch.max-concurrency-cap` 约束；导出对源库 `throttle`/`rate-limit`。
- 错误隔离：导出单表失败不回滚其它表；导入按 §3.8 的事务模式。
- 跳过策略显式；被跳过行计入报告，错误写 `errors/<entity>.csv`。
- 失败重跑：导出可从头重跑或按持久化 keyset 游标（不能依赖 batch `completedIndex`）；导入以行账本为准。

#### FK 环

- **可空 FK**：先插 NULL，全部表完成后 fix-up pass（入账本、可重试、最后校验）。
- **非空 FK**：同表按父行拓扑排序；跨表环要求目标库支持延迟约束且注册表声明 `deferrable`；否则 `nop.err.bundle.import-conflict` 显式失败。
- H2 的延迟约束能力在实施前验证；不支持则显式失败，不猜测。

### 3.10 行归一化与冲突策略

- 剥离目标模型不存在的列；未知源列容忍并记录。
- **insert**：`version = 0`；`delVersion` 按逻辑删除模式。
- **update**（`UPDATE_BY_KEY` / `UPSERT_BY_ID`）：加载目标行，不重置 `version`，按 ORM 乐观锁更新；`PRESERVE_ID` + `UPDATE_BY_KEY` 先校验业务键相等，否则 `FAIL`；`UPSERT_BY_ID` 以主键为准。
- 审计列按策略 `PRESERVE` 或 `RESET_TO_IMPORTER`；缺省保留业务时间并标记导入者。
- 仅租户列（模型 `useTenant` 时）由目标权威；`orgId` 是普通 to-one FK，按 §3.7 映射与冲突矩阵处理。不得从包内覆盖目标租户。
- CSV 值按列 `stdDataType` 转换。
- 列集合比较是方向化的：源多列容忍（剥离并记录），目标必需列缺失 → `nop.err.bundle.schema-drift`；列类型/精度/scale 变化 → 同一错误。
- 冲突矩阵见 §3.7；同 chunk 重复键消费前拒绝；UK 冲突映射为 `nop.err.bundle.import-conflict`。

### 3.11 历史、逻辑删除、附件

**tier（语义名）**：`current`、`owned`、`version`、`event`、`file`。每 tier 的导入模式是注册表字段（`importMode`），不是隐含缺省。

`nop_sys_change_log` 不在 tier 表：它是 change-log 证据层，只能由计划 `changeLog` 元素显式导出到只读分析包（列白名单、敏感列脱敏、审批），默认不导入。

- manifest 记录每个 `(entity, tier)` 的 `declared / captured / gaps`。
- `captureGaps` 结构化：`{entity, tier, reason, range, count, source, at}`；原因：`tier-not-declared`、`no-row-in-range`、`deleted-in-session`、`source-unsupported`、`permission-denied`、`truncated-limit`、`platform-sys-table`、`retention-expired`。

#### 逻辑删除：模式 × 目标行状态

| 导出模式 | 导出 |
|----------|------|
| `ACTIVE_ONLY` | 平台默认查询面 |
| `INCLUDE_DELETED` | `disableLogicalDelete`，manifest 记录 delVersion 统计 |
| `DELETED_ONLY` | 只导已删行 |

| 导入模式 | 目标无行 | 目标活动行 | 目标已删行（同键） | 多行 |
|----------|----------|------------|--------------------|------|
| `ACTIVE_ONLY` | 插入 | 按冲突模式 | 视为冲突：`FAIL` 或按 `delVersion` 处置 | `FAIL` |
| `INCLUDE_DELETED` + `AS_ACTIVE` | 插入活动行 | 按冲突模式 | 归零 delVersion 重建（审批） | `FAIL` |
| `INCLUDE_DELETED` + `AS_DELETED` | 以已删状态插入 | `FAIL`（不得把活动行静默置删；需显式 `MARK_DELETED` 动作） | 按 delVersion 处置更新 | `FAIL` |
| `DELETED_ONLY` | 以已删状态插入 | 拒绝 | 新 delVersion 更新 | `FAIL` |

`delVersion` 处置是策略字段：`KEEP | ZERO | NEW_VERSION`。处置只在「写入一条已删行」时生效：`AS_ACTIVE` 强制 `ZERO`；`AS_DELETED` 允许 `KEEP` 或 `NEW_VERSION`；`DELETED_ONLY` 只允许 `NEW_VERSION`。查找已删行必须显式 `disableLogicalDelete`；不得手工拼 `delVersion` 条件。base 对账查找同样必须 `disableLogicalDelete`：命中同键已删行时缺省 `FAIL`，仅 `REUSE_DELETED` + 审批可复用其 ID。

#### 附件（file 层）

- `stdDomain="file"` 列不是 ORM 关系；注册表必须声明 `fileColumns`，覆盖门必须枚举。
- 发现：导出行收集 file 列值 → fileId 集合；同时按 `nop_file_record` 的 `originFileId` 链去重（该列存在但未声明 ORM 自引用关系，按值查询）（同一内容多行引用只导一份）。
- 身份：`PRESERVE_ID`（诊断/恢复）或内容寻址生成新 fileId（测试）。映射 kind=`file`。
- 冲突：以 `FILE_ID` 为主键，`SKIP` 或 `UPDATE_BY_KEY`（按 `fileHash`）。
- 文件二进制写入目标 `nop-file` 存储，`filePath` 按目标存储重写；`fileHash` 必须是对象内容的 sha256 且在导入时逐文件校验；`originFileId` 按映射改写；`delFlag` 按逻辑删除模式处理。
- 导入顺序：`load-files` 建 file 映射 → `load-payload` 改写文件列 → `load-history` → fix-up pass 统一改写 `nop_file_record.bizObjId`（覆盖 base/payload/history 的所有者引用）。
- 一个文件可被多行引用而 `bizObjId` 只有一个：fix-up 记录全部引用者；不能表达时以 `nop_file_record` 的原始所有者为准并在报告中列出。
- 缺省只导 `referenced`；`all` 需审批。文件内容不可脱敏：敏感文件按注册表分类整体排除或隔离，不做部分脱敏。
- 不导附件时：文件列必须置空或整体排除，不能留悬空引用。

### 3.12 派生数据、激活与校验

- **派生声明**（注册表按聚合）：`none`（无派生，允许导入）、`recalc`（必须重算并对比）、`activation`（只能业务激活后一致）、`missing`（未登记 → 生产 fail-closed，测试报告为 `unverified`）。
- **缺省原始行导入**：快速、事务短；`SUPPRESS` 下不触发事件/通知/状态机。
- **激活**：只在 VERIFY 通过后，按 allowlist 逐单调用 BizModel action；独立事务；不可按导入回滚。协议 `claim(PENDING) → 调用 action → 标记 APPLIED`，幂等键 `(jobId, entity, targetRowId, action)`；action 必须接受幂等键或天然幂等。若 action 成功而记账失败，重试可能重复副作用：该单标 `activationStatus=FAILED` 并要求人工核对，不自动重试。
- **三级校验**：结构（行数、列集合、FK 闭包、UK、包完整性）；业务（域不变量）；抽样（包值 vs 目标值 diff CSV）。
- **COMPLETED 门**：结构 + 业务通过，抽样无未解释差异；`missing`/`unverified` 在生产模式不得 `COMPLETED`。
- 激活目标状态由 allowlist 声明；审批拒绝/超时 → `FAILED`，恢复需显式 resume。

### 3.13 一致性与隔离

**导出**：

- `snapshot`：单只读事务，要求 `REPEATABLE READ`/快照隔离；不支持则 preflight 拒绝该策略；调用方须显式改选 `watermark`，不静默回退。
- `watermark`（缺省）：记录全局水位与各表 `updateTime` 上界；导出后按表复核（行数 + 最大 `updateTime` + root 引用），覆盖 base/payload/history/file，漂移则增量重导或标记不一致。
- `replica`：从只读副本/时间点备份导出。
- 结果记录 `consistency` 与 `driftRows`。
- **导入门**：`driftRows > 0` 默认拒绝；`allowDrift=true` 需审批并写入报告。

**导入**：

- `ATOMIC`：DB 业务行单事务；文件与序列按 §3.8 的例外声明。
- `LEDGERED`：分块事务 + 账本 + 可见性门（维护窗/只读门/隔离目标库）；不得宣称更强。
- 导入期间业务写入由维护窗或隔离库隔离。使用 ORM 写门时必须全程续租并监控租约到期（写门租约到期会 fail-open），租约丢失即中止导入。

### 3.14 安全与治理

- **权限资源**：见 §5。
- **行级**：root 查询与闭包读取必须应用数据权限（闭包侧过滤点 = `IClosureAuthFilterProvider`，ORM 批读不经过 GraphQL 层）。平台 data-auth 管道有全局开关且可能缺省关闭；导出记录开关状态：生产导出要么要求启用，要么经审批显式声明「本次导出不应用行级权限」。逐实体 `authBypass`（仅系统/共享引用表）需审批。
- **字段级**：默认拒绝敏感列（密码、盐、密钥、令牌）；可导出字段沿用 `published + exportable` 与读权限；敏感列清单来自注册表；计划对注册表 `maskable=false` 的列声明 mask 即 preflight 失败（`nop.err.bundle.plan-invalid`）。
- **脱敏**：确定性（键控哈希 + 显式 `maskSalt`）；业务键、外键、`stableExternalKeys` 永不脱敏，只能整体排除。
- **日志与错误**：不得记录明文敏感列值；错误 CSV 只记列名、原因、行号。
- **审批**：生产导出、任何生产导入、恢复模式必须审批；导入审批在写入前；生产不允许豁免。
- **环境声明**：`targetEnvFingerprint` + `allowImport`；不匹配拒绝。
- **审计**：jobId、操作者、planHash、选择条件、每表行数、包 sha256、导入结果、回滚操作；账本为审计权威。
- **包安全**：静态加密 + 签名；hash 只作完整性；下载水印与授权。
- **保留**：账本与文件分开治理；法务保留与删除流程。

### 3.15 可观测性

- 运行状态以 task/batch 为准；`bundle_job` 只记录业务属性。
- 批处理 metrics 复用；bundle 新增少量业务计数（§5）。
- 错误明细 `errors/<entity>.csv`。
- 失败恢复：task 重驱动 + 行账本 + 业务账本；`nop-job` 提供 cancel/rerun。
- 不自建第二套进度状态机。

### 3.16 性能与容量

- keyset 分页，排序键非空；禁止大表 offset 翻页。
- CSV 流式；bundle 只用 CSV；Excel 只用于与外部工具交换，不进入 bundle（Excel reader 物化上限 20 万行）。
- ID 集合与映射落盘、分块查。
- `batchGetEntitiesByIds`（ORM batch load）；IN 分批；遵守参数上限。
- 索引：业务过滤列、FK 列、账本唯一键。
- 有界池；受平台上限；导出限流。
- 容量公式（量级估算，不是承诺）：

```text
bundleBytes ≈ Σ_tables rows × avgRowBytes + Σ_files fileBytes
idMapEntries ≈ payloadRows
importMemory ≈ batchSize × rowBytes + chunkOutputSet + workingIdSet
importTime ≈ rows / batchSize × perChunkTxnCost / tableConcurrency
```

### 3.17 失败语义

- **导出**：任何表失败 → 不封包、不发布；临时文件清理。
- **导入**：`ATOMIC` DB 行整包回滚；`LEDGERED` 表级 fail-fast → `ROLLBACK`（`ROLLED_BACK`）或 `QUARANTINE`（`QUARANTINED`）。
- **跳过**：不进成功集合，也不进 `historyStore`；汇总告警并写错误 CSV。无死信账本，这是已声明边界。
- **取消**：批任务 CANCELLED/KILLED；KILLED 重启需显式策略并由 fencing 承接。
- **进程崩溃**：任务行可能停留活动态（`nop_batch_task=RUNNING` / `nop_task_instance=ACTIVE`）；平台只观测不自动恢复。重入必须显式 resume 或账本重驱动，以行账本为准；stale 租约只用于判定。

---

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|------|----------|
| 全库 dump 当业务备份 | 不能选择、脱敏、跨环境、诊断 |
| 无界传递闭包 | 主数据汇点导致闭包爆炸 |
| 直接用 ORM 实体回灌（`orm-writer`） | 复制 version/delVersion/审计列；不返回新 ID；无法建映射 |
| 内存 ID 映射 | 十万行以上不可行 |
| 全局 `includeHistory` 开关 | 历史层级异质 |
| 按 `*Log` 名称推断历史层 | 物流域 `ErpLog*` 是业务实体，会误分类 |
| 全局单一 ID 模式 | 诊断/测试/恢复需求不同 |
| 只允许业务动作导入 | 慢、长事务、副作用、历史行不可导入 |
| 新建自有 task/batch 运行时 | 重造状态、并发、断点、观测 |
| 扩展 `nop-batch-biz` | 职责膨胀、依赖爆炸 |
| 生产依赖 `nop-autotest` | 测试域依赖不得进生产 |
| 信任包内派生值 | 旧环境值污染目标 |
| 导入策略描述行集 | 两个真相源 |
| 第二套 job 状态机 | 与 task/batch 重复 |
| 跨方言精确回放 | 以 ORM/EQL 为准 |
| 每实体静态生成模型 | 模型爆炸，闭包运行时才确定 |
| 导入产物写回 sealed bundle | 破坏不可变性与完整性边界 |
| 导入阶段处理事件/outbox | VERIFY 失败后事件不可回滚 |
| 依赖 batch `completedIndex` 做导入断点 | orm/jdbc reader 不推进它 |

---

## 五、使用契约与命名（唯一出处）

### 文件与扩展名

| 名称 | 形态 |
|------|------|
| 域注册表 | `*.bundle.xml`（根 `<entityBundle>`） |
| 场景计划 | `*.bundle-plan.xml`（根 `<bundlePlan>`） |
| 导入策略 | `*.bundle-policy.xml`（根 `<importPolicy>`） |
| 包清单 | `manifest.json5`（JSON5，由 `BundleManifest` 模型校验） |
| 任务模型 | `bundle-export.task.xml`、`bundle-import.task.xml` |

`bundle.xdef` 定义三个根：`<bundlePlan>`、`<importPolicy>`、`<entityBundle>`。

### 权限资源

`bundle-export`、`bundle-import`、`bundle-admin`、`bundle-archive`、`bundle-reconcile`（按域可细化 `bundle-export:<domain>`）。

### 任务名

`bundle.export`、`bundle.import`、`bundle.archive`、`bundle.reconcile`；导入子任务按 stage：`bundle.import.base`、`.files`、`.payload`、`.history`、`.activation`。

### 配置键

| 键 | 缺省 | 语义 |
|----|------|------|
| `nop.bundle.export.batch-size` | 500 | 单实体读批大小 |
| `nop.bundle.export.concurrency` | 1 | 导出 chunk 并发 |
| `nop.bundle.export.max-rows-per-table` | 1000000 | 单表导出行数上限 |
| `nop.bundle.export.max-depth` | 5 | 闭包最大深度 |
| `nop.bundle.export.time-window-days` | 365 | 历史/业务根缺省时间窗 |
| `nop.bundle.import.batch-size` | 500 | 导入批大小 |
| `nop.bundle.import.concurrency` | 1 | 导入并发 |
| `nop.bundle.import.allow-preserve-id` | false | 部署级上限 |
| `nop.bundle.atomicity.single-txn-max-rows` | 10000 | 超过走 `LEDGERED` |
| `nop.bundle.ledger.retention-days` | 0 | 账本保留期；`0` = 不清理 |
| `nop.bundle.package.max-size-bytes` | 2147483648 | 包大小上限；`0` = 不限制 |
| `nop.bundle.package.max-entries` | 100000 | zip 条目数上限 |
| `nop.bundle.package.max-entry-bytes` | 1073741824 | 单条目解压上限 |
| `nop.bundle.package.max-uncompressed-bytes` | 8589934592 | 解压总量上限 |
| `nop.bundle.package.max-compression-ratio` | 100 | 解压压缩比上限 |
| `nop.bundle.target-env-id` | 无 | 目标环境稳定标识 |
| `nop.bundle.allow-import` | false | 目标环境是否允许导入（策略只能收窄） |
| `nop.bundle.package.ttl-days` | 30 | 包文件保留期 |
| `nop.bundle.workspace.ttl-hours` | 72 | 导入工作区保留期 |

### 指标名

- `nop.bundle.export.rows`（counter；tags: `entity`, `layer`）
- `nop.bundle.export.duration`（timer；tags: `result`）
- `nop.bundle.import.rows`（counter；tags: `entity`, `result`）
- `nop.bundle.import.duration`（timer；tags: `result`）
- `nop.bundle.import.id-mapping.entries`（gauge；tags: `entity`）
- `nop.bundle.job.active`（gauge；tags: `direction`）

### 错误码前缀

`nop.err.bundle.*`：`plan-invalid`、`registry-missing-rule`、`dangling-ref`、`manifest-mismatch`、`schema-drift`、`import-conflict`、`verify-failed`、`environment-not-allowed`、`package-integrity`、`sequence-align-failed`、`preserve-id-forbidden`、`approval-required`、`drift-not-allowed`、`registry-version-mismatch`、`side-effect-unsupported`。

---

## 六、与已有设计的关系

| 文档 | 关系 |
|------|------|
| `docs-for-ai/03-modules/nop-batch.md` | 数据面契约 |
| `docs-for-ai/03-modules/nop-task.md` | 编排、挂起、事务、断点 |
| `docs-for-ai/02-core-guides/batch-dsl.md` | batch DSL 与事务档位 |
| `docs-for-ai/03-runbooks/fixture-bundle.md` | 测试夹具语义原型；生产不依赖 `nop-autotest` |
| `docs-for-ai/02-core-guides/logical-deletion.md` | 逻辑删除过滤与绕过 |
| `docs-for-ai/02-core-guides/data-migration.md` | 物理搬迁平面 |
| `docs-for-ai/03-modules/nop-auth.md` | 操作与数据权限 |
| `docs-for-ai/03-modules/nop-file.md` | 附件存储 |
| `docs-for-ai/03-modules/nop-job.md` | 调度与运行控制 |
| `ai-dev/design/nop-orm-data-migration-pipeline-design.md` | 物理迁移编排；不复制其状态机 |
