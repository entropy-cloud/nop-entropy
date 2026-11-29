# nop-stream 版本化迁移指南（首版）

> 定位：nop-stream 流作业在版本间行为变更时的迁移指南首版——覆盖 **XDSL 拓扑变更**与**状态格式变更**两条轴 + 版本策略声明。
> CDC 专项见 `03-modules/nop-stream-cdc-cookbook.md`；运维操作（savepoint/reshard/reset-state）权威步骤见 owner doc `03-modules/nop-stream.md`「运维手册」节。

## 版本策略声明（先读）

- nop-stream **尚无已发布版本**，因此本指南是**前瞻性政策**：规定「未来发生不兼容变更时，变更如何被识别、迁移如何执行」。
- 三个独立的版本轴（live 现状，each 均有 fail-fast 校验）：

| 版本轴 | 载体 | 当前值 | 兼容语义 |
|---|---|---|---|
| checkpoint 信封格式 | `CheckpointSerDe` 的 `formatVersion` 字段（checkpoint JSON + epoch manifest JSON 均打标） | `2`（legacy `1`） | 缺失字段 = legacy v1，**向后兼容接受**（debug 日志）；未来格式变更递增该数字 |
| RocksDB key 布局 | `RocksDBKeyEncoder` 的 `keyLayoutVersion`（v2 = `[keyGroupId:int32 BE][nsLen][nsJson][keyLen][keyJson]`，key-group 前缀连续以支持增量恢复） | `2`（legacy `1`） | 增量恢复**要求恰好 v2**（v1/缺失 fail-fast）；全量恢复容忍缺失版本字段（跨后端 Memory 快照存原始用户键） |
| 单状态 schema 指纹 | `SerializerFingerprint.schemaVersion` + `schemaChecksum`（SHA-256 over 类型签名 canonical 串） | `schemaVersion=1`（前瞻预留，恒定） | 恢复时按 `schemaChecksum` 相等校验，不匹配且无迁移函数 → `ERR_STREAM_STATE_SCHEMA_MISMATCH` fail-fast |

- **manifest/body checksum 已落地（Stage 51 + F-10b）**：epoch manifest 的 `stateFormatVersion` 与 canonical `checksum`（Stage 51，roadmap item 25）及 `.checkpoint` body 的 canonical `checksum`（F-10b，plan 2026-09-04-1326-3）均已落地——写入侧 `CheckpointSerDe` 咽喉打标，恢复侧先验后析（失配 → typed `ERR_STREAM_CHECKPOINT_CHECKSUM_MISMATCH`），旧产物（无字段）legacy 容忍。checksum 为**附加字段**（不递增 `formatVersion`）；跨版本升级兼容测试基建仍显式 defer（无已发布版本、无测试对象）。
- **revisit 触发点**：首次格式版本递增或首个发布版本出现时，重估跨版本升级测试基建（含旧版本产物 → 新版本恢复的自动化升级路径）。

## 轴一：XDSL 变更（拓扑定义演进）

`.stream.xml` 是声明式模型（xdef 合同 `/nop/schema/stream/stream.xdef`），版本间拓扑迁移的主机制是平台标准 **Delta**：

### 拓扑演进

| 变更 | 迁移机制 | 约束 |
|---|---|---|
| 上游基座升级、本地派生保持 | `x:extends="/path/to/base.stream.xml"` 显式继承，或 `_delta` 分层目录（`x:extends="super"` 自动叠加） | transform 按 `id` 合并；被继承方新增 transform 不破坏派生方 |
| 只调参数不动拓扑 | 仅改 `parallelism` / `<checkpoint>` 配置 | 模型 fingerprint 不变（设计如此——配置派生不产生新拓扑身份） |
| 插入/删除节点 | Delta 中新增 `<transform>` + 重接 `<edge>` | 边按 `from`/`to` 显式声明；被绕开的旧边须显式移除 |

行为由 `TestStreamModelDeltaExtends`（flow 模块）钉定；产品级示例：fraud-example 的 `fraud-s2-file-delta.stream.xml` 在 S2 基座上插入黑名单 filter。

### bean 引用兼容约束

- transform 的 `bean="..."` 引用经 NopIoC `BeanContainer` 解析——**bean id 与签名是跨版本兼容面**：基座模型升级若重命名/删除 bean id，派生模型 build 期 fail-fast（不会静默丢 transform）。
- `<windowingStrategies>` 等组件注册表按稳定 ID 引用：改 ID = 破坏派生方，须保持 ID 稳定或同步迁移派生文件。
- XDSL 面不支持的配置（`asyncSnapshot*`、`unaligned*`、`maxRestartsPerRegion` 等 Java-only 项）不因版本升级而自动进入 XDSL——以 `stream.xdef` 为准。

## 轴二：状态格式变更

### key-group 布局与 reshard

- key→key-group 路由：`stableHash(key) % maxParallelism`（默认 maxParallelism=128，上界 32768）——**maxParallelism 变更会重哈希全部 key 的分组映射**。
- 改 maxParallelism 的唯一支持路径 = **离线 reshard**：

  ```bash
  <java> io.nop.stream.runtime.maintain.StreamMaintenanceMain reshard \
      oldSavepointPath=<path> oldMaxParallelism=<n> newMaxParallelism=<m> outputBaseDir=<dir>
  ```

  语义：读旧 savepoint（只读）→ 全局 key 池按新 maxParallelism 重分布 → 原子写新 savepoint（`.tmp` + rename）+ `reshard-report.json` 审计报告；per-state key 数守恒断言；`old==new` 拒绝；operator（非 keyed）状态按下标 1:1 复制、扩容 subtask 从空起步。锚点：`TestMaxParallelismReshardMigrationE2E`（128→256 / 256→128 / rocksdb 恢复正确性 / key 守恒 / fail-fast 族）、产品级 `TestS2OfflineReshardE2E.s2OfflineReshard128to256ThenRestoreCompletesExactlyOnce`。
- **改 parallelism（不改 maxParallelism）**：无需 reshard——key→group 映射不变，仅 group→subtask 划分重排（跨集群 stop-the-world 重启即可，见 owner doc「恢复操作」）。

### 序列化指纹与状态 schema 迁移

- 每个状态在快照中携带 `SerializerFingerprint`（stateName + schemaVersion + schemaChecksum）；恢复时与当前 `StateDescriptor` 的指纹比对。
- **兼容变更**（指纹不变）：值类型不变的业务逻辑调整——无需任何动作。
- **不兼容变更**（指纹变化，如 `Integer`→`Long`）：必须注册迁移函数，否则恢复 fail-fast：

  ```java
  StateMigrationFunction<Integer, Long> fn = ...;  // migrate / sourceFingerprint / targetFingerprint
  streamComponents.registerStateMigrationFunction("myState", fn);
  ```

  迁移在恢复后首次 `getState()` 同步执行（元素处理前），幂等。锚点：`TestStateMigrationEndToEnd`（memory + rocksdb 双后端全链 round-trip 与 fail-fast 对照）、`TestStateMigrationFunctionRegistration`（注册/查询语义 10 用例）。
- **accumulator 状态注意**：Reducing/Aggregating 状态的 accumulator 是不透明对象——schema 变更时 accumulator 迁移是用户责任（无法自动转换）。
- CEP 状态（NFA computationStates / SharedBuffer）：经 `__java_bytes__` base64 marker 走 Java 序列化——**CEP 内部状态格式随引擎版本演进，不做跨引擎版本迁移承诺**；跨版本恢复 CEP 作业前先验证（或 reset-state 重跑）。

### 原生反序列化白名单（F-10a，plan 2026-09-04-1326-3）

`__java_bytes__` 载体（`JavaStreamSerializer`，覆盖 CEP NFA/SharedBuffer 状态与用户自定义 `Serializable` 状态）在恢复时经 JEP 290 `ObjectInputFilter` 白名单校验：

- **基线前缀**：`io.nop.*` / `java.*` / `javax.*` / `jakarta.*`（含数组描述符）——引擎自身与 JDK 集合状态不受影响。
- **白名单外类 → typed 拒绝**（`ERR_STREAM_CLASS_NOT_ALLOWED`，错误信息携带迁移提示）——checkpoint 存储字节跨信任边界（存储写权限集 > operator 集），此前该路径无任何过滤。
- **用户自定义状态类迁移口径**：第三方包前缀（如 `com.mycompany.stream.state.*`）的 `Serializable` 状态恢复须声明系统属性 `nop.stream.state.deserialize.allowed-prefixes`（逗号分隔前缀表），在恢复进程启动参数（`-D`）中设置；不声明即拒绝（显式 breaking 语义——此前无过滤可裸恢复，属安全收紧）。证明：`TestStreamDeserializationFilter`（基线 round-trip/拒绝/逃生口放行）。

### JDBC 2PC 台账 schema（v2 命名空间键，plan 368 Phase 4 / R5-CON-01）

`JdbcTwoPhaseCommitSink` 的 epoch 台账表**默认表名为 `stream_epoch_ledger_v2`**，DDL 主键为**三元复合键 `(sink_namespace, epoch_id, subtask_id)`**（幂等提交守卫的载体，DDL 由 `getLedgerTableDDL()` 提供）：

- `sink_namespace` = 部署期任务身份 `jobId|vertexId`（经 `StreamSinkOperator.provider()` 在 subtask setup 时调用 `forTaskLocation(TaskLocation)` 注入；缺省实现委派 `forSubtaskIndex(int)`）。同库多条 sink 支路（不同 vertex）、跨作业共库不再互踩幂等守卫——修复前键 `(epoch_id, subtask_id)` 缺命名空间，同作业双写支路的第二条会被第一条的账本行**静默挡写（数据丢失）**。未走部署管道（直接构造、无任务身份）时回退用目标数据表名作 namespace。
- **升级行为（响亮自洽，无静默混用）**：旧表（3 列 `stream_epoch_ledger` 或更早单列表）**不迁移、不读**；本版本首次部署 `initializeLedgerTable()` 直接建全新 `stream_epoch_ledger_v2`，幂等守卫历史从零开始（首次恢复窗口内若恰有 durable-未提交 epoch，将重提交——只影响首个 epoch 一次，非静默）。旧表可手工 DROP（只丢台账行，不丢业务数据）。
- 显式配置 `ledgerTableName` 的部署：配置名按原样使用，但本版本写入的 DDL/查询已是 4 列 v2 形状——指向旧 3 列表会在首次写入时**响亮失败**（column not found），须改配置指向新表或按 v2 DDL 重建。

历史处置记录（v2 之前的两代表内迁移，均已过时，仅存档）：单列主键遗留表 → 复合键 `(epoch_id, subtask_id)` 表（commit `2de622fb6a`，D2 裁定 DROP 重建）。旧「同库多链 2PC sink 须各用独立 ledger 表」的共享约束已被 v2 命名空间列取代，不再需要。

### 状态重置（不迁移，全新重跑）

`StreamMaintenanceMain reset-state`（拒绝语义与操作步骤见 CDC cookbook 第四节 / owner doc）——当迁移成本高于重放成本时的正当选择。

## 迁移决策速查

| 场景 | 动作 |
|---|---|
| 只改 XDSL 配置/拓扑（状态 schema 不变） | Delta 派生 + 正常重启（自动从 durable checkpoint 恢复） |
| 改并行度（maxParallelism 不变） | stop-the-world 重启（TM 数可变）。**例外**：含 2PC sink 的顶点恢复时并行度须与快照一致——跨并行度恢复被 typed 拒绝（`ERR_STREAM_2PC_SINK_PARALLELISM_CHANGE_UNSUPPORTED`，D1 裁定），改 2PC sink 并行度需 reset-state 重跑或全新作业 |
| 改 maxParallelism | 离线 `reshard` → 新目录恢复 |
| 状态值类型/结构变更 | 注册 `StateMigrationFunction`（或 reset-state 重跑） |
| 遗留 2PC 台账表（3 列 `stream_epoch_ledger` 或更早单列表） | 不迁移不读：新版本首次部署自动建 `stream_epoch_ledger_v2`（命名空间键）；旧表可手工 DROP（见「JDBC 2PC 台账 schema」节） |
| checkpoint 格式不兼容（信封 formatVersion 拒绝） | 无迁移工具——reset-state 重跑（当前 formatVersion=2 向后兼容 legacy v1，此场景仅在远期版本出现） |
| `.checkpoint` body checksum 失配（`ERR_STREAM_CHECKPOINT_CHECKSUM_MISMATCH`） | 存储字节被篡改/截断——按安全事件处置并 reset-state 重跑（body 完整性不支持「修复后续跑」） |
| 用户自定义 `Serializable` 状态恢复被 `ERR_STREAM_CLASS_NOT_ALLOWED` 拒绝 | 恢复进程 `-Dnop.stream.state.deserialize.allowed-prefixes=<前缀表>` 声明第三方前缀（见「原生反序列化白名单」节） |
