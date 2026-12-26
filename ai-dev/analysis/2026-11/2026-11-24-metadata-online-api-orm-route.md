# nop-metadata 在线 API 层取数路线评估：raw SQL 沙箱 vs ORM/EQL querySpace 化

> Status: resolved
> Date: 2026-11-24
> Scope: nop-metadata（15-online-api-layer-design）、nop-persistence/nop-orm、nop-dyn、nop-dao
> Conclusion: 在线 API 取数主路径改为 ORM/EQL 机制（外部数据源注册为动态 querySpace + 目录驱动动态 xorm 模型），raw SQL 沙箱降级为 legacy 直通；写路径不再整层禁止，改为"单源写按 ORM 能力 + 权限点开放（M2），跨源编排写永久拒绝"。结论已沉淀进 `ai-dev/design/nop-metadata/15-online-api-layer-design.md`（§3.2/§3.3/§3.4/§3.7/§四 修订，另同步 §一/§3.5-§3.8 口径）与 roadmap 范围硬边界。

## Context

15 号设计（`ai-dev/design/nop-metadata/15-online-api-layer-design.md`）为在线 API 层（nop-metadata-open）选定的取数路径是：手写 SQL 模板 + `?` 占位符 + `MetaMethodSqlValidator` 黑名单沙箱 + raw `Connection` 执行（external 路径），并在 §四 拒绝"动态 ORM / 外部源 querySpace 化"。

评审中提出两项质疑：

1. **取数路线**：ORM 层能力（方言抽象、EQL 结构化查询、类型映射、投影、分页、乐观锁、批量）是平台长期积累，自建 raw SQL 路径无法复制，应改为 ORM 机制实现数据库访问，ORM 层按需改造。
2. **写路径**：metadata 提供的应是完备 API，是否允许写由权限控制，不应整层禁止 DML。

本分析核实平台代码事实后重新裁定这两点。

## 证据底账

| # | 事实 | 锚点 |
|---|------|------|
| F1 | ORM 会话工厂提供 per-querySpace 方言与执行器：`IDialect getDialectForQuerySpace(String)` / `IQueryExecutor getQueryExecutor(String)` | `nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmSessionFactory.java:56,72` |
| F2 | ~~平台 ORM 抽象已覆盖非 JDBC 后端~~ **勘误（2026-11-25 深度调研证伪）**：nop-orm-drivers 下 es/mongo/redis 三模块无任何实现代码（src/main/java 零文件），唯一真实现 tdengine 走 JDBC（`TdEntityPersistDriver` + taos-jdbcdriver）；ORM 之下连接层整条链为 JDBC 专用，非 JDBC 后端接入 = 驱动级开发（`IEntityPersistDriver` + per-querySpace `IQueryExecutor`），非"机制已有" | `nop-persistence/nop-orm-drivers/`（实测）；`TdEntityPersistDriver.java:44`；`ai-dev/archived/audits/2026-09/check2/orm-periph.md:5` |
| F3 | 方言能力矩阵为平台长期积累（分页、upsert/returning、nulls-first、full join、lateral、集合操作等 flag/capability） | `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/impl/DialectImpl.java`；`nop-dao/src/test/java/io/nop/dao/dialect/TestDialect*`（约 18 个方言测试） |
| F4 | 联邦执行器 external/sql 路径为 raw Connection 分派，不经 EQL | `nop-metadata/nop-metadata-service/.../tableref/TableReferenceExecutor.java:105-134` |
| F5 | entity 路径已经过平台事务（`runInTransaction(querySpace, SUPPORTS)`），证明 per-querySpace 事务机制现成可用 | `TableReferenceExecutor.java:70-103` |
| F6 | SQL 校验器为黑名单形态（save-time `method-impl-invalid` + query-time `method-sql-unsafe`） | `nop-metadata/nop-metadata-service/.../method/MetaMethodSqlValidator.java` |
| F7 | nop-dyn 已验证动态模型注册链路：生成 biz 模型 + `reloadModel()` + `bizObjectManager.setDynamicBizModels(...)` | `nop-dyn/nop-dyn-service/.../codegen/DynCodeGen.java:121,440-451` |
| F8 | ORM 写能力现成：`save / saveDirectly / saveOrUpdate / batchSaveOrUpdate` | `nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmTemplate.java:122-141` |
| F9 | 原设计拒绝动态 ORM 的理由是"工程量与安全模型迁移不必要"，未引用 nop-orm-drivers / IOrmSessionFactory querySpace 事实 | `ai-dev/design/nop-metadata/15-online-api-layer-design.md` §四 |
| F10 | 原设计禁写理由"事务/补偿/幂等语义完全不同"；其中事务语义 per-querySpace 已由 F5 消解，幂等由实体主键+乐观锁消解，唯跨源一致性不可由权限消解 | 同上 §3.2 + F5 + F8 |
| F11 | WI0 spike 尚未执行、nop-metadata-open 无任何实现代码，改设计无返工成本 | `ai-dev/backlog/nop-metadata-online-api-roadmap.md`（WI0-WI8 全 todo）；仓库无 `NopMetaApiObject` 代码 |

## Analysis

### 议题一：取数路线 —— raw SQL 沙箱 vs ORM/EQL querySpace 化

**Option A（原设计）**：external 路径 raw Connection + 手写 SQL 模板 + 黑名单沙箱。

- 优点：首版改动面小；不触碰 ORM 层。
- 缺点：
  - 方言能力归零：分页语法、类型映射、upsert/returning、nulls-first 等全部丢失（F3），每个外部库差异要手工处理。
  - 安全模型劣化：黑名单校验器（F6）只能枚举已知危险，永远追着绕过跑；EQL 是结构化 AST，注入式构造在语法层不可表达——结构化路径安全性严格更强。
  - 类型化输出要另建推断器（LIMIT 0 + ResultSetMetaData）；ORM 模型本身即类型契约，派生免费。
  - 与平台架构基线冲突：平台 ORM 本就是异构数据源抽象层（F1、F2），自建平行取数路径违背"复用优先"原则，长期形成第二套查询引擎。

**Option B（本分析建议）**：外部数据源注册为动态 querySpace + 目录（NopMetaEntity/Field/Join）发布时生成动态 xorm 模型，取数经 EQL/QueryBean 执行。

- 优点：复用 F1-F3/F5/F7/F8 全部既有能力；类型化输出从 ORM 模型免费派生；安全升级为结构化路径；写路径能力随 ORM 到位。
- 缺点/改造点（需评估的 ORM 层改造，按依赖顺序）：
  1. 动态 querySpace 注册：`NopMetaDataSource`（连接配置+凭据）→ 运行时 DataSource → `IOrmSessionFactory` 增/注销 querySpace（现状绑定启动配置，需 DynamicDataSourceRegistry；nop-dyn 只有模型级动态注册先例，无连接级）。
  2. 目录 → xorm 模型生成：对齐 nop-dyn 的 DynCodeGen 模式（F7），但目标从"平台库+静态 orm 目录"变为"任意库+目录驱动"；需定义实体名/字段类型映射。
  3. 方言覆盖面：任意注册产品 productName → IDialect 映射，长尾产品显式回退 generic dialect。
  4. 事务边界：per-querySpace 事务现成（F5），但连接池治理、凭据解密、健康检查需接平台既有设施。
- 适用：目录登记的一切可建模数据源。遗留 SQL 直通场景保留 Option A 路径作为 legacy 通道（显式低等级，黑名单沙箱不删）。

**裁定：Option B 为主路径，Option A 降级为 legacy SQL 直通。** F9 表明原拒绝理由基于不完整事实——F2（非 JDBC 后端驱动已是平台既成事实）直接否证"外部源进 ORM 抽象是异端"的前提。

### 议题二：写路径 —— 整层禁 DML vs 权限控制的完备 API

原设计"首版只读 + mutation 执行器显式拒绝"把三类问题打包禁掉，重新拆解后归类不同：

| 原打包理由 | 拆解后归属 |
|---|---|
| 跨数据源写的一致性（无 2PC） | **永久拒绝**：per-querySpace 事务无法跨源，属 Saga/补偿事务问题，非权限可解，不属 metadata API 层职责 |
| 幂等（重试重复执行） | **消解**：ORM 写走实体主键+乐观锁（F8），天然幂等，与平台自身 CRUD 同机制 |
| 事务/补偿语义要自建 | **消解**：per-querySpace 事务现成（F5），写能力现成（F8） |
| 模型完备性（外部实体缺 PK/版本列） | **配置化**：per-datasource/per-entity 能力评估（有 PK 才开放写），进 publish 校验清单 |
| 权限 | **配置化**：mutation 函数注册独立权限点（`apiObjectName__functionName`），谁能写由 nop-auth 授权 |

**裁定：终态 = 完备 API（query + mutation），写经 ORM 会话走平台惯例，权限粒度到函数/实体 action 级；单源写 M2 开放，跨源编排写永久拒绝。**"禁止"降级为"能力开关 + 权限配置"，`functionKind=mutation` 从执行器拒绝改为按权限点执行。

## Conclusion

1. 在线 API 取数主路径改为 ORM/EQL 机制：外部数据源动态 querySpace 化 + 目录驱动动态 xorm；raw SQL 沙箱保留为 legacy 直通（显式低等级，黑名单不删但不再新增依赖）。**适用范围限定**：querySpace 化仅覆盖 JDBC 外部源；非 JDBC 外部源（ES/Mongo 等）无现成机制基础，保留既有 withConnection 分支语义，驱动级开发另立项。
2. 写路径：单源写 M2 按"ORM 能力 + 权限点"开放；跨源编排写与 xpl/java 维持永久拒绝（与权限无关的能力边界）。
3. 原设计 §四 拒绝清单中"动态 ORM / 外部源 querySpace 化"与"首版禁写"两条理由基于不完整事实（F9、F10），予以修订。
4. 后续工作：修订 `ai-dev/design/nop-metadata/15-online-api-layer-design.md`（§3.2/§3.3/§3.4/§3.7/§四 修订，另同步 §一/§3.5-§3.8 口径）与 `ai-dev/backlog/nop-metadata-online-api-roadmap.md` 范围硬边界；WI0 spike 的验证目标同步改为"动态 querySpace 注册 + 目录→xorm + EQL 取数 + 声明式输出类型"端到端。

## Open Questions

- [ ] 动态 querySpace 的连接池与凭据管理是否复用平台现有 datasource 配置设施（需在 WI0 spike 中确认最小接线点）
- [ ] 逻辑删除/审计列等平台写惯例在外部库缺失时的降级策略（缺列实体只开放受限于 PK 的最小写集？）
- [ ] generic dialect 回退时哪些能力显式不可用（分页语法？upsert？）需在方言映射设计中明确

## References

- `ai-dev/design/nop-metadata/15-online-api-layer-design.md`（被修订对象）
- `ai-dev/backlog/nop-metadata-online-api-roadmap.md`
- `nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmSessionFactory.java`
- `nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmTemplate.java`
- `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/impl/DialectImpl.java`
- `nop-metadata/nop-metadata-service/src/main/java/io/nop/metadata/service/tableref/TableReferenceExecutor.java`
- `nop-dyn/nop-dyn-service/src/main/java/io/nop/dyn/service/codegen/DynCodeGen.java`
