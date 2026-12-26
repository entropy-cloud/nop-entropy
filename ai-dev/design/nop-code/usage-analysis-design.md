# nop-code 使用面分析设计（读写分离 / 标准面与业务面 / 配置变量关联）

**范围**：`nop-code-core`（使用事实模型、`code-semantics` 规则族）、`nop-code-lang-*`（字段读写提取）、`nop-code-service`（标准面分类、资源依赖、查询与报告、死面集成）、`nop-code-meta`（符号种类/字典/ORM）、`nop-code-flow`（死面消费）、`nop-code-cli`（报告命令）
**状态**：目标架构（部分能力已存在：声明符号、`BIZ_REF`/`ORM_REF`/`EXPR_REF` 资源边、死面静态清单与运行时账本对拍）
**灵感来源**：Nop 平台模型驱动约定（生成物 / Delta / 标准 CRUD）；`nop-config` 的 `IConfigReference` + `SourceLocation`；actuator 的 `config` 端点

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **一条使用事实，四个正交面**：`direction`（READ/WRITE）、`channel`（FRONTEND/BACKEND）、`nature`（STANDARD/BUSINESS/TEST/OBSERVABILITY）、`detail`（读的档位或写的原因）。死面、重构、导出、查询等消费者只读这一份事实，不各自定义“使用”。
2. **读写分离，写必须可解释**：每条 WRITE 记录“在哪里写”与“为什么写”（封闭原因词表，不是自由文本）；每条 READ 记录读的深度。写原因可聚合、可查询。
3. **读分三档，不做全量污点**：`REFERENCE`（名称/引用对象出现，值未被消费）→ `VALUE`（值被取出并作为数据使用）→ `DECISION`（值参与分支/算术/阈值/校验）。`TEST`、`OBSERVABILITY` 是正交限定词，不是档位。`DECISION` 只在过程内判定并持久化；跨过程沿调用边查询期推导，不落库。
4. **标准面是推导出来的，不是硬编码的**：标准面 = 生成物（`_` 前缀文件、`_gen/` 目录）∪ 框架 DSL 声明的标准动作/表单/按钮/属性。标准面之外的一切使用都是业务使用；标准增删改查之外的按钮一律是业务按钮。判定规则住在 `code-semantics` DSL，核心不内嵌任何框架名。
5. **声明不等于使用**：xmeta 的 `<prop>`、ORM 列、`Configs` 字段、`beans.xml` 中的键名只是定义。只有使用事实计数。只被标准面使用的目标记 `CRUD_ONLY`，与 `BUSINESS_USED`、`UNREFERENCED` 分开报告，永不合并。
6. **配置变量是一等符号**：新增 `CONFIG_VAR` 符号种类，键名即身份。静态关联来自 `IConfigReference` 对象（`Configs` 类）、`beans.xml`/`@InjectValue` 的 `@cfg:`、`AppConfig.var` 调用、XLang 的 `cfg.` 表达式与配置源文件；运行时定义位置来自 `nop.config.vars` 日志与 actuator `config` 端点。
7. **定义位置双源对账**：静态索引给声明位置，运行时给注册位置；不一致即 drift，不静默取舍。
8. **诚实信封**：启发式边、动态键、未解析引用全部显式登记。读是下界；`provenComplete=false` 时只能说“未发现业务使用”，不能说“可证明是死参数”。

---

## 二、背景与动机

“界面可配、后台未用”的参数在真实项目里确实存在：nop-app-erp 的 `erp_sys_config` 表有完整配置页面（`ErpSysConfig.view.xml`），`configKey/configValue` 在 xmeta 中可增改，但 `src/main` 中除自身 CRUD 脚手架外没有任何读取方；实际参数走 `AppConfig.var(...)` 静态配置（service 层 421 处调用）。同一现象在 nop-code 当前能力下的解释是：

| 缺口 | 后果 |
|------|------|
| 声明被当作使用（xmeta prop、ORM 列即“被前端使用”） | 整表字段全部存活，死参数不可见 |
| `code/reference_kind` 虽有 `READ`/`WRITE`，但无生产者 | “读了没有、写没写”查不出 |
| 使用无通道/性质维度 | 生成 CRUD 的引用掩盖业务死面 |
| 配置键只是字符串 | UI 配置表与真实参数之间没有关联 |
| 读无深度 | 日志打印与阈值判断同等计为“使用” |
| 动态消费面不可见 | xmeta 驱动 GraphQL CRUD、xpl、反射：静态分析盲区 |

---

## 三、核心设计

### 3.1 使用事实模型

每条使用事实是如下形状（字段是实现层面的承载，语义在此定义）：

| 面 | 取值 | 说明 |
|----|------|------|
| target | 符号 | `PROPERTY` / `FIELD` / `CONFIG_VAR` / `BIZ_METHOD` / 模型资源 |
| site | 文件 + 所在符号 + 行列 | 使用发生的位置 |
| direction | `READ` / `WRITE` | 复用既有 `CodeUsageKind` 与 `code/reference_kind` 字典 |
| channel | `FRONTEND` / `BACKEND` | 由文件类型经 DSL 判定，不按模块名猜 |
| nature | `STANDARD` / `BUSINESS` / `TEST` / `OBSERVABILITY` | §3.4 |
| detail | 读档位或写原因 | §3.2 / §3.3 |
| provenance | `AST_EXTRACTION` / `SYMBOL_SOLVER` / `HEURISTIC` / `FRAMEWORK_INFERENCE` / `MANUAL` | 复用既有 `EdgeProvenance` 枚举与 `code/provenance` 字典，不新增值 |
| flags | `generated` / `standardSurface` | 供分桶与报告 |

单一事实源的约束：任何“这个参数是否被使用”的判定都必须由这组事实派生，禁止各查询各自重新解释。

```mermaid
flowchart LR
  A[语言/模型适配器<br/>AST + XDSL] --> B[原始引用]
  D[code-semantics<br/>usagePolicy] --> C[分类阶段]
  B --> C
  C --> C1[方向/通道/性质]
  C --> C2[读档位/写原因]
  C1 & C2 --> E[NopCodeUsage 持久化]
  E --> F[查询/报告/死面]
  G[actuator config 快照<br/>nop.config.vars] --> H[定义位置对账]
  E --> H
```

### 3.2 读的粒度

| 档位 | 定义 | 判定依据 | 不承诺 |
|------|------|---------|--------|
| `REFERENCE` | 名称或引用对象出现，值未被消费 | 注解名、注入属性、actuator/日志列举、`Configs` 声明字段、xmeta 字段名 | 不推断意图 |
| `VALUE` | 值被取出并作为数据使用 | `get()`/`var()`/属性读取的结果被赋值、传参、返回、持久化、打印 | 不追踪后续流向 |
| `DECISION` | 值参与条件、算术、阈值、校验、路由 | 过程内 def-use 链到达条件、比较、算术、switch、断言 | 不跨过程持久化 |

正交限定词：`TEST`（测试代码中的使用）、`OBSERVABILITY`（日志/指标/actuator/诊断）。限定词不改变档位。

为什么停在 `DECISION`：

- 不到全量污点：全量跨过程污点代价高、精度是假象，且与既有“过程内持久化 + 过程间查询期推导”的数据流两阶段设计冲突；持久化推导结果会造成双重事实源。
- 不止两档：`REFERENCE` 与 `VALUE` 区分“配置项存在但从未被消费”；`VALUE` 与 `DECISION` 区分“记录/透传”与“真正影响行为”。这两刀正是死参数判定需要的，再细的档位边际收益低。
- 跨过程的 `DECISION` 由查询期沿调用边推导，标记为推导视图，不写回持久事实。
- 读是下界：反射、字符串分发、xmeta 驱动 CRUD 不可见，必须进未解析登记（§3.8）。

### 3.3 写的原因

每条 WRITE 记录 `site + target + reason + 值来源（literal/expression/unknown）`。原因词表封闭：

| reason | 含义 | 典型位置 |
|--------|------|---------|
| `DECLARATION_DEFAULT` | 声明默认值 | `Configs` 的 `varRef` 默认值、字段初始化、ORM default |
| `INJECTION` | 容器注入 | `beans.xml` 的 `@cfg:` 属性、`@InjectValue` |
| `SOURCE_OVERRIDE` | 外部配置源覆盖 | `application.yaml`、profile、JDBC config source、环境变量、系统属性 |
| `PROGRAMMATIC` | 程序动态改写 | `assignConfigValue` / `updateConfigValue` / `reset`、业务代码 setter |
| `PERSISTENCE` | 持久化写入 | ORM save/update、配置表行写入 |
| `GENERATION` | 生成器产物 | codegen 生成的默认值/映射 |
| `TEST_OVERRIDE` | 测试改写 | 测试中的 assign/update |
| `EXTERNAL_IMPORT` | 外部快照导入 | actuator 配置快照导入 |

配置源之间的优先级不在本设计定义：以 `nop-config` 现有语义为唯一事实源，nop-code 只记录“哪个源写了什么”，不复制优先级表。

### 3.4 标准面与业务面

标准面全部可推导，不靠命名猜测：

1. **生成物路径**：`_` 前缀文件、`_gen` 目录（`usagePolicy.generatedGlobs` 声明）。Nop 应用的生成物与手写 Delta 天然分层，例如下划线前缀的生成 xmeta 对应同目录手写 Delta xmeta，`_gen` 目录下的生成 view 对应同目录手写 Delta view。
2. **标准动作**：基类 BizModel 继承的 CRUD 动作与生成 xbiz 中的 action（`usagePolicy.standardActions` 声明，按类型层级/名称模式匹配）。
3. **标准页面部件**：生成 view 中的 form/grid/button id，由生成物自身提供，不另列清单。
4. **标准属性**：xmeta 由 ORM 生成的 prop 属于声明面，本就不算使用。

业务面 = 标准面之外的一切。两个细化裁定：

- 手写 Delta 对 CRUD 页面的显式定制：`nature=STANDARD`、`provenance=MANUAL`，单独报告——它是人的决定，不是业务流程。
- 按钮口径：生成 view 中的标准增删改查按钮集合是标准按钮；其余（submit/approve/post/close 等）一律业务按钮；业务按钮引用的字段与动作计为业务使用。

分桶（永不合并）：

| 桶 | 条件 | 语义 |
|----|------|------|
| `BUSINESS_USED` | 至少一条 `BUSINESS` 使用（前端或后端） | 被业务使用 |
| `MANUAL_CRUD_USED` | 无业务使用，但有手写标准面使用 | 仅在标准面上被人工定制 |
| `CRUD_ONLY` | 只有生成标准面使用 | 业务未使用，但仍是标准 API 契约 |
| `UNREFERENCED` | 零使用 | 声明后无任何引用 |

报告纪律：`CRUD_ONLY` 与 `UNREFERENCED` 不得合并；`CRUD_ONLY` 不等于可删除。

### 3.5 配置变量关联规则

键名即身份：`CONFIG_VAR` 符号的 `qualifiedName` = 规范化键名（去掉 `@cfg:` 前缀与 `|default` 后缀、去空白，不做通配）。静态使用优先通过 `Configs` 类中的静态 `IConfigReference` 对象解析：读取 `Configs.CFG_X.get()` 时归属到该字段声明的键，而不是仅匹配字符串。

| 关联源 | 方向 | 记录 |
|--------|------|------|
| `Configs` 字段：`AppConfig.varRef(s_loc, "key", type, default)` | DEFINE + WRITE(`DECLARATION_DEFAULT`) | 声明类/字段 + 默认值 |
| `AppConfig.var("key"[, default])` | READ(`VALUE`) | 调用点 |
| `@InjectValue("@cfg:key|default")` | READ(`VALUE`) + WRITE(`INJECTION`) | 注解点 + 目标 bean 属性 |
| `beans.xml` 属性 `value="@cfg:key|default"` | READ(`VALUE`) + WRITE(`INJECTION`) | 属性点 + 目标 bean 属性 |
| XLang `cfg.key` / `${cfg.key}` | READ(`VALUE`) | 表达式点 |
| 配置文件键（`application.yaml`、`*.properties`、profile） | WRITE(`SOURCE_OVERRIDE`) | 文件 + 键 |
| JDBC config source / 配置表行 | WRITE(`PERSISTENCE`) 或 runtime 通道 | 运行时外部，静态不可见时登记 |
| actuator `config` 快照 / `nop.config.vars` 日志 | 定义位置证据（非使用事实） | `location` 字段 |

约束：

- 只认字面量键。拼接、常量值未知、变量传入的键 → `NopCodeUnresolvedRef`（带 reason），不静默丢弃。
- `@cfg:` 的默认值后缀属于取值表达式，不属于键身份。
- 同一键可以有多个定义位置（`Configs` 字段、`beans.xml`、yaml）；全部记录，由运行时对账判定哪些真正注册。
- 定义不等于使用：只有 READ 事实参与“被使用”判定。

### 3.6 定义位置双源对账

- **静态源**：索引中的 DEFINE 事实（`Configs`/`beans.xml`/`AppConfig` 调用点）。
- **运行时源**：actuator `config` 端点返回的 `name/type/location/dynamic/staticValue`；启动日志 `nop.config.vars=` 中每个键前的 `# location` 是同一 `SourceLocation` 的文本形态。
- **导入方式**：actuator JSON 快照经显式导入命令进入索引（与外部分析 store 导入同族）。不解析日志作为生产输入——日志格式不是契约，只作人工诊断证据。
- **Drift 分类**：

| 类别 | 含义 |
|------|------|
| `STATIC_ONLY` | 静态声明存在，运行时未注册（模块未加载/条件装配） |
| `RUNTIME_ONLY` | 运行时注册，静态未找到（动态键/外部模块） |
| `LOCATION_MISMATCH` | 同名键声明位置不同（多声明源或版本漂移） |
| `TYPE_MISMATCH` | 声明类型与运行时类型不一致 |

Drift 是报告项，不自动改配置、不静默取舍。

### 3.7 持久化与查询

- `NopCodeUsage.kind` 使用既有 `READ`/`WRITE` 字典项；不新增 direction 列。
- `channel` 与 `nature` 提升为列（过滤与聚合是主查询形态，需索引）；`readDegree`/`writeReason` 放 `metadata` JSON（逐行明细，不做 SQL 过滤），JSON 形状带版本号 `usage:v1`。
- `CONFIG_VAR` 入 `symbol_kind` 字典，键名进 `qualifiedName`。
- 查询面：使用摘要（按 channel/nature/direction/degree 聚合）、参数分桶清单、配置登记表与 drift 报告。
- 死面集成：入边计数只累计 `BUSINESS` 使用；`CONFIG_VAR` 节点纳入既有三态对拍（touched/untouched/deadWithInbound）。
- 导出：新列/新 kind 纳入 `index-export-design.md` 的白名单；缺失值显式导出 null，不省略字段。

### 3.8 报告与诚实信封

每份报告携带信封：`indexId`、`unresolvedCount`、`heuristicCount`、`provenComplete`（任一非零即 false）、适用的 `standardSurfaceRuleIds`。

- “未发现业务使用”与“可证明无使用”必须用不同措辞；只有运行时全量触达账本（`dataSource=full`）也零触达时，才允许后者。
- 采样 trace 不作 untouched 依据（沿用死面既有纪律）。
- 动态访问面（反射、xmeta 驱动 GraphQL、XLang 字符串分发）列入固定盲区清单，缓解手段是字符串字面量交叉匹配与运行时账本，不宣称覆盖。

---

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|------|---------|
| 把声明当使用（xmeta prop 即“被前端使用”） | 整表字段全部存活，死参数不可见，回答不了用户问题 |
| 单一“死/活”布尔 | 丢失 CRUD/业务/测试/观测分面，会把外部 API 契约误判为可删 |
| 全量跨过程污点分析 | 代价高、精度假象，与既有两阶段数据流设计冲突，且持久化推导结果造成双重事实源 |
| 为配置键新建独立子系统/表 | 查询、引用、导出都要重复一套；键就是符号，进既有符号模型即可 |
| 硬编码 Nop/Spring 的标准动作名 | 违反“框架适配不入核心”约束；标准面必须由 DSL 声明 |
| 只依赖运行时 actuator | actuator 只给定义位置，不回答谁读谁写 |
| 只依赖静态分析 | 动态键、反射、xmeta 驱动消费不可见，需要运行时证据对账 |
| 把写的原因写成自由文本 | 不可聚合、不可查询；必须用封闭词表 |

---

## 五、与已有设计的关系

- `model-extensions-design.md`：复用 `CodeUsageKind` 的 READ/WRITE、未解析引用实体与两阶段数据流（`DECISION` 档位只在过程内持久化）。
- `platform-semantics-design.md`：`propertyMapping.accessor` 已有 `kind=read|write`，是本设计的读写方向来源；本设计的 `usagePolicy` 作为 `code-semantics` 的新规则族扩展同一 DSL，不新建第二套框架约定引擎（遵循其 §4.3 收敛方向）。
- `flow-analysis-design.md`：死代码检测消费本设计的事实，标准面避免把生成 CRUD 判成入口或死代码。
- `query-api-design.md`：新增查询动作按聚合根归属。
- `index-export-design.md`：新增列与符号种类进入导出白名单。
- `nop-code-cli-design.md`：报告与快照导入作为 CLI 命令族扩展。
- `docs-for-ai/03-modules/nop-code.md`：实现落地后同步使用面摘要。
- `ai-dev/design/nop-actuator-design.md`：运行时配置定义位置（`config` 端点）的 owner 设计。
