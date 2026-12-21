# nop-code 符号身份设计

**范围**：`nop-code` 的符号（symbol）、文件（file）、派生实体（call/usage/inheritance/annotation/flow）与图数据库导出的稳定身份规则。
**状态**：目标架构。

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **身份是自然键，不是存储 id。** 符号的主身份是带版本的自然键 `symbolKey`；任何数据库自增 id、随机 UUID、图数据库 `elementId()` 都不承担身份。
2. **自然键可版本化。** `symbolKey` 以 `v1|` 开头，字段按固定顺序、固定转义拼接。键结构变化时升版本并保留旧键到新键的映射，不原地改变旧键语义。
3. **确定性 hash 只做初始 ID。** `symbolId = sha256(indexId + ":" + symbolKey)` 取前 36 位十六进制，满足既有 `codeId` 列宽；唯一性由 `UNIQUE(indexId, symbolKey)` 保证，不由 hash 保证。
4. **`indexId` 是逻辑项目作用域，不是运行 id。** 它由规范化项目路径确定性派生；同一项目重建时不变。禁止用时间戳、随机数或每次重建的序号作为 `indexId`。
5. **重命名/移动靠 alias registry，不靠 hash。** registry 记录 `(indexId, oldSymbolKey) -> newSymbolKey`；查询先查 registry，未命中才按新键分配。**未命中不得静默回退到“按 hash 新建”**，否则同一实体会得到两个身份。
6. **删除用 tombstone。** 符号被删除时保留 `symbolKey`、`symbolId`、删除时间与原因；`symbolId` 永不复用。复活策略按保留窗口显式裁决。
7. **派生实体从符号键派生，不从符号 UUID 派生。** call/usage/inheritance/annotation/flow 的 id 输入必须是 `symbolKey`（或稳定的边键），不得嵌入随机符号 id。
8. **图数据库只认业务键或 surrogate。** Neo4j 等图库中持久化的属性是 `(scopeId, symbolKey)` 或 registry 分配的 surrogate；`elementId()`/`id()` 只用于单事务句柄、日志和调试。
9. **CLI 与服务共享同一套身份规则。** `nop-code-cli` 与 Quarkus/GraphQL 服务调用同一 `ICodeIndexService`/`ICodeIndexExporter`，不得各自生成 id。
10. **迁移是破坏性 ID 变更，必须版本化。** 旧 UUID 全部写入 alias，外部持久引用通过 old→new 映射一次性 remap；迁移窗口内新旧 id 并存。

## 二、问题与约束

- Java 符号 id 当前是随机 UUID，每次重建全变；下游无法跨重建关联。
- 文件 id 与模型符号 id 已是确定性 sha256，但部分派生 id 的输入含符号 UUID，因此整体仍漂移。
- `NopCodeSymbol` 没有业务唯一键，`qualifiedName` 不唯一；Java 方法的 qualifiedName 不含参数类型，重载会撞键。
- `codeId` 域精度为 36 字符，且该列宽遍布外键列；身份方案必须在不扩宽列的前提下可表达。
- 同一全限定名可能出现在多个模块/classpath 条目；作用域必须能区分。
- 匿名类、局部类、lambda 和同擦除重载天然缺少稳定名字，需要显式的位置消歧并标注其不稳定性。

## 三、身份模型

### 3.1 自然键 `symbolKey`

`v1|language|kind|declaringTypeFqn|memberName|erasedParamTypes|occurrenceOrdinal`

- `declaringTypeFqn`：包名 + 外层类型链的二进制名（如 `com.foo.Bar$Inner`），不含绝对文件路径。
- `memberName`：方法/字段名；构造器 `<init>`，静态初始化 `<clinit>`，lambda `<lambda>`。
- `erasedParamTypes`：仅方法/构造器，JVM 擦除后的参数描述符序列；不含返回类型（返回类型不是 Java 重载依据）。
- `occurrenceOrdinal`：只对匿名类、局部类、lambda、同擦除重载按源码顺序编号；这是唯一保留的位置依赖，必须显式标注。
- 字段不拼入行号、列号、绝对路径、文件修改时间。
- 各字段用长度前缀或 canonical JSON 拼接，避免分隔符歧义。

### 3.2 ID 与唯一约束

- `symbolId = sha256(indexId + ":" + symbolKey)[:36]`。
- `UNIQUE(indexId, symbolKey)` 是权威约束；hash 碰撞由该约束兜底并报错，不静默覆盖。
- `qualifiedName` 保留为展示/查询列，不作为主键。
- `indexId` 由规范化项目路径确定性派生；同一目录的所有写法必须得到同一 `indexId`。

### 3.3 alias registry

- 表：`(indexId, oldSymbolKey, newSymbolKey, reason, createdAt, validFrom, validTo)`。
- 表：`NopCodeSymbolAlias(indexId, oldKey, newKey, reason, status, oldSymbolId, newSymbolId, createdAt, validFrom, validTo, deletedAt, deleteReason)`。
- `reason ∈ RENAME/MOVE/MERGE/SPLIT/DELETE/REVIVE/MIGRATION`；`status ∈ ACTIVE/PENDING/CONFLICT/REVIVED/INVALID`。`oldKey` 对迁移前的行是旧 UUID，对迁移后的行是旧 `symbolKey`。
- 写入时机：增量索引观察到同一实体的旧键与新键时（改名、换包、移动模块、合并），以及迁移快照对账时。
- 解析顺序：精确 `symbolKey` → alias 传递闭包（仅 `ACTIVE`/`REVIVED` 且未过 `validTo`）→ 指纹/结构上下文的人工队列 → 新建。
- 匹配置信度：正文指纹、签名、qualifiedName 为高置信（自动写 `ACTIVE`）；仅 kind+name 相同为低置信，只写 `PENDING` 提案，绝不自动生效。
- alias 只做转发，不是第二主键；必须可审计、可失效、可回滚。
- 冲突（一个旧键指向两个新键，或成环）必须 fail-loud，交人工裁决；冲突行以 `CONFLICT` 保留。

### 3.4 tombstone、合并与拆分

- 删除写 tombstone：alias 行 `reason=DELETE`、`newKey=null`、`status=ACTIVE`、`deletedAt`、`deleteReason`；该行的 `oldSymbolId` 保留被删符号的 id，`symbolId` 在窗口内不复用。
- 合并：`reason=MERGE`，源符号的 alias 指向并入目标。
- 拆分：`reason=SPLIT`，一个旧键指向多个新键，全部以 `CONFLICT` 保留给人工裁决。
- 复活：默认保留窗口 30 天（`SymbolIdentityRegistry.DEFAULT_REVIVAL_WINDOW_DAYS`，可注入）。窗口内同键复活复用原 id 并把 tombstone 置 `REVIVED`；窗口外提升 `occurrenceOrdinal` 得到新键新 id，并写 `reason=REVIVE` 的 alias 保留谱系。

## 四、边与派生实体

- 边身份：`edgeKey = v1|edgeKind|fromSymbolKey|toSymbolKey|occurrenceOrdinal`；`edgeId = sha256(indexId + ":" + edgeKey)[:36]`。
- call/usage/inheritance/annotation/flow 等派生实体必须以 `symbolKey` 为输入；禁止把随机符号 id 嵌入其 hash 输入。
- 落地：`SymbolIdentityNormalizer` 在唯一持久化入口 `saveFileResultInSession` 统一改写 call/usage/inheritance/annotation/flow/unresolved/semantic edge 的 id；端点取 `symbolKey`（模型/外部符号回退到其确定性 id），未解析目标用 qualifiedName，平行边用源序 ordinal 区分。
- flow 的变量/位置字段属于内容指纹，可用于版本比较，但不能单独作为身份。
- 同一对符号之间的多条边用 `occurrenceOrdinal` 或语义角色区分。

## 五、多语言与模型符号

- 所有语言分析器（Java/Python/Go/TS/Rust/C#/…)共用同一 key 构造函数，语言差异通过 `language` 与语言特定的 `kind` 表达；indexId 经 `CodeAnalysisContext` 传入。
- 模型符号（xmeta/xbiz/orm 等）沿用同一身份模型的方向，当前仍按 `sha256(indexId:filePath:qualifiedName)[:36]` 派生 id，尚未写 `symbolKey`。
- 文件实体：`fileId = sha256(indexId:规范化文件路径)[:36]`，路径相对于模块根或源码根，不含绝对前缀、工作目录、符号链接解析后的机器相关部分。
- 未迁移的符号（模型/外部导入）没有 `symbolKey` 时，派生边键回退到其确定性 id；唯一约束对 NULL 不生效，迁移清单以 `legacyId` 为准。

## 六、图数据库落地

- 节点唯一键：`(scopeId, symbolKey)` 或 `(scopeId, surrogateId)`；以约束保证，不以 `MERGE` 单独保证。
- `MERGE (s:Symbol {scopeId: $scope, symbolKey: $key}) SET s += $props`；并发导入依赖唯一约束重试。
- alias 可建为 `(:SymbolKey {scopeId, key})-[:IDENTIFIES]->(:Symbol)`，独立唯一约束。
- 永不持久化 `elementId()`/`id()`；永不以其做 `MERGE` 键。
- hash 与 name 只做索引属性，用于匹配与调试。

## 七、CLI 与服务一致性

- `nop-code-cli` 与 GraphQL 服务共享 `symbolKey`/`symbolId` 规则与导出格式。
- CLI 是离线/CI 的第一等入口；服务模式是实时查询入口；两者不得产生不同的 id。
- 导出契约包含 `keyVersion`、`indexId`、`symbolKey`、`symbolId`；消费者按字段读取，不解析 id 内部结构。

## 八、迁移与兼容

1. 已落地：`symbolKey`/`symbolKeyVersion`/`legacyId` 列、普通索引与 `UNIQUE(indexId, symbolKey)`；旧 UUID 保留为 `legacyId`。
2. 已落地：同一 indexId 的全量重建两次、增量后与全量后，7 类实体 id 集合一致（`TestDerivedEntityIdDeterminism`、`TestIncrementalVsFullIdentity`）。
3. 已落地：`SymbolIdentityMigration export|conflicts|reconcile` 导出旧 id 快照、在重建后对账并回填 `legacyId` 与 alias；冲突清单阻止自动合并。
4. 约束与代码同时存在；历史库的冲突须先跑 `conflicts` 逐条裁决再升级。
5. 切换派生实体与外部消费者；保留一个版本的只读旧列。
6. 删除旧 UUID 列前确认无消费者。

## 九、拒绝了什么

- **长名称直接做主键**：`codeId` 列宽 36 且遍布外键与索引，扩宽是高风险 schema 迁移；可读性已由 `qualifiedName` 提供。
- **纯 surrogate id**：没有稳定自然键就无法把旧行与新行对上，增量与迁移仍要额外 key。
- **正文/AST 内容 hash 作为身份**：每次编辑都变，只能做版本指纹。
- **含行号/列号的 hash 作为身份**：行号移动即断，codegraph 的实践已证明其只适合同内容重建与快速路径，不适合跨编辑身份。
- **随机 UUID**：每次重建全变，无法增量。
- **只用 qualifiedName**：重载、重复声明、跨模块同名会合并不同实体。
- **indexId 使用运行 id**：会让文件与模型 id 全部随重建漂移。
- **Neo4j 内部 id/elementId 作为身份**：官方不保证跨事务稳定，删除后复用。

## 十、非目标

- 不定义符号的语义分析或调用解析算法。
- 不定义图查询 API 的字段投影。
- 不定义具体数据库表名、ORM 实体字段或迁移脚本。
- 不保证匿名类、lambda、局部类的身份在任意编辑下稳定；它们显式标记为 unstable。
- 不替代 `nop-code-cli-design.md` 的进程契约与导出格式。
