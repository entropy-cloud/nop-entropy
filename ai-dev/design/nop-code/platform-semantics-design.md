# nop-code 平台语义层设计（属性映射归一 / 拆分类折叠 / code-semantics DSL）

**范围**：`nop-code-core`（语义规则引擎与模型投影）、`nop-code-lang-java` 等语言适配器（规则消费点）、`nop-code-meta`（规则模型持久化）、`nop-code-service`（查询归一）、未来的 `nop-refactor`（重构消费者）
**状态**：DSL 基座已实现（N10.1，plan 37：xdef `code-semantics.xdef` + 加载/Delta + 四类规则引擎 + `ProjectAnalyzer` 双集成点 + 规则文件增量检测）；`usagePolicies` 使用事实分类规则族已实现（Plan 45，五类规则族；设计见 `usage-analysis-design.md`）；Nop 基线模型/跨框架矩阵/重构执行见 roadmap N10.2–N10.4
**灵感来源**：Nop 平台自身的代码约定——JavaBean accessor 与属性的双视图、`Xxx extends _Xxx` 生成基类拆分（partial class 物化形态）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **平台代码约定是一等分析事实**：Nop（以及同类框架）的代码有两个"字面源码看不到"的语义层——① JavaBean accessor（`getXXX`/`setXXX`/`isXXX`）与属性 `xxx` 是同一逻辑符号的双视图，XLang/表达式层写 `obj.xxx` 实际解析到 accessor；② `Xxx extends _Xxx` 是类拆分（等价 C# partial class / Lombok 落盘版），带 `_` 前缀的生成基类只是非下划线类的**一部分**，不是独立逻辑单元。分析、查询、重构都必须在这两个语义层之上工作，而非字面 AST 之上。
2. **语义关系以 `code-semantics` XDSL 声明式描述**：文件形态 `*.code-semantics.xml`，xdef 定义于 `/nop/code/schema/code-semantics.xdef`（模块自有 schema 命名空间，随 `nop-code-core` 分发；nop-lint/nop-ai 同款先例），模型经 `code-semantics.register-model.xml` 注册的 xdsl-loader 加载，支持 Delta 覆盖。规则种类：`propertyMapping`（accessor ↔ 属性归一）、`stringPropPath`（字符串属性路径上下文）、`classFold`（拆分类折叠）、`refactorPolicy`（重构影响面与编辑路由）、`usagePolicy`（使用事实的通道/性质/读档位分类，Plan 45，设计见 `usage-analysis-design.md`）。
3. **单一事实源同时驱动分析与重构**：nop-code 索引期消费同一份 `code-semantics` 模型做归一/折叠/补边；`nop-refactor`（未来模块）消费同一份模型做改名传播、合法编辑面判定与"改模型重新生成"路由。不出现"分析一套规则、重构另一套规则"的平行事实。
4. **产出物仍走通用代码模型**：语义归一与折叠不引入 Nop 专属节点/边——属性符号是 `CodeSymbol`（kind=PROPERTY），折叠是符号归属重定向 + 查询期合并视图，隐式引用边是 INFERRED `CodeUsage`（provenance=FRAMEWORK_INFERENCE）。符合 `00-vision.md` 约束 9（框架适配不入核心）：DSL 是规则的**载体**，`code-semantics` 规则引擎是 SPI 消费端，核心模型不感知任何具体框架。
5. **折叠识别必须三重佐证，防误伤**：`extends _Xxx` 折叠仅在"基类名 = 子类名前加 `_` 且基类位于 `_gen/` 目录且存在对应源模型文件"三条件同时成立时应用；普通继承（含 `_XxxEx extends Xxx` 反向派生）与手写 `_` 前缀类不折叠。

## 二、背景与动机

Nop 的代码生成把"编译期代码生成"物化成了签入的源码：ORM 实体的 `_gen/_Xxx.java` 包含全部字段、getter/setter、`PROP_NAME_*` 常量；API 消息类的 `_gen/_Xxx.java` 包含全部字段与 `@PropMeta`。按字面 AST 分析会产生系统性偏差：

| 字面分析的偏差 | 语义层应得到的答案 |
|------|------|
| `_Xxx` 与 `Xxx` 是两个类，各自一个 symbol | 逻辑类只有一个；`_Xxx` 的成员归属 `Xxx`，`_Xxx` 是实现细节（查询默认过滤） |
| "谁定义了属性 `userName`" 指向 `_gen` 里生成的 getter | 指向**源模型**（`*.orm.xml` 列声明 / `*.api.xml` 字段声明）；生成基类只是投影 |
| 引用查找只覆盖 Java 调用点 | `userName` 的完整受影响面还包括：XPL/XMeta/EQL 列名、GraphQL `@selection`、`BeanTool.getComplexProperty` 字符串路径、`FilterBeans.eq("userName",...)`、前端表格列绑定 |
| 重构建议落在 `_gen/_Xxx.java` 上 | 落在源模型上，并提示"重新生成"；生成物是禁改面 |

这些关系在平台层是**稳定约定**（由 codegen 模板保证），完全可声明式描述，没有理由让每个分析器硬编码，也没有理由只写进 `docs-for-ai` 供 AI 阅读而不可机器执行。

## 三、核心设计

### 3.1 语义规则 DSL（`code-semantics`）

一个 `*.code-semantics.xml` 文件 = 一个框架/约定包的语义描述，四类规则彼此独立、可按需组合：

```xml
<code-semantics xmlns:x="/nop/schema/xdsl.xdef"
                x:schema="/nop/code/schema/code-semantics.xdef">
  <!-- 结构为 xdef 共形形态：规则族置于包装集合元素下（propertyMappings/…），
       列表项带 key 属性（accessor@pattern / context@role / rename@target /
       forbiddenEdit@pathGlob）。与生产基线 nop-baseline.code-semantics.xml 同构。 -->
  <!-- ① 属性归一：accessor 命名约定 → 属性符号 -->
  <propertyMappings>
    <propertyMapping id="java-bean" language="java">
      <accessors>
        <accessor pattern="get{name}" propStyle="camelLower" kind="read"/>
        <accessor pattern="set{name}" propStyle="camelLower" kind="write"/>
        <accessor pattern="is{name}" propStyle="camelLower" kind="read" appliesTo="boolean"/>
      </accessors>
      <excludes>
        <!-- 例外：OrmEntity 实体族的 id 特殊识别，不走 JavaBean 映射
             （引擎按类型层级解析 owner：声明类沿 superClassName 链与继承边可达 IOrmEntity 即豁免） -->
        <exclude pattern="getId" owner="io.nop.orm.IOrmEntity"/>
      </excludes>
    </propertyMapping>
  </propertyMappings>

  <!-- ② 字符串属性路径：哪些字面量是对属性符号的引用 -->
  <stringPropPaths>
    <stringPropPath id="nop-prop-usage">
      <contexts>
        <context fileGlob="**/*.xmeta" role="schema-prop-ref"/>
        <context fileGlob="**/*.orm.xml" role="column-to-prop"/>      <!-- EQL 列名 → 属性 -->
        <context call="io.nop.core.reflect.BeanTool#getComplexProperty,setComplexProperty"
                 argIndex="0" role="prop-path"/>                      <!-- 点路径逐段归一 -->
        <context call="io.nop.core.lang.eval.FilterBeans#eq,ge,le,lt,gt,like,in,notEq,isNull,isNotNull"
                 argIndex="0" role="prop-ref"/>
        <context fileGlob="**/*.graphql" pattern="@selection" role="selection-prop"/>
      </contexts>
    </stringPropPath>
  </stringPropPaths>

  <!-- ③ 拆分类折叠：Xxx extends _Xxx → 单一逻辑类 -->
  <classFolds>
    <classFold id="nop-gen-split" subclassPattern="{base}" baseNamePattern="_{base}">
      <guard baseInGenDir="true" sourceModelExists="true"/>   <!-- 三重佐证之二；extends 边由语言适配器确认 -->
      <fold generatedMembers="redirect-to-base"/>             <!-- 成员符号归属逻辑类 -->
      <ownerModel glob="**/model/*.orm.xml" linkBy="entityName"/> <!-- 符号定义归属源模型 -->
      <visibility generatedClass="implementation-detail"/>     <!-- 查询默认过滤，显式请求才返回 -->
    </classFold>
  </classFolds>

  <!-- ④ 重构策略：影响面、禁改面、重生成路由 -->
  <refactorPolicies>
    <refactorPolicy id="nop-gen-refactor">
      <renames>
        <rename target="property" propagate="accessors,PROP_NAME_const,ownerModelColumn,xmetaProp,selectionRefs,stringPropPaths"/>
      </renames>
      <forbiddenEdits>
        <forbiddenEdit pathGlob="**/_gen/**,_*.java,_*.xml,_*.xmeta"
                       action="redirect-to-model" hint="regenerate"/>
      </forbiddenEdits>
    </refactorPolicy>
  </refactorPolicies>
</code-semantics>
```

约束：

- **DSL 只声明关系，不声明算法**：`classFold` 说"成员归属重定向"，怎么合并视图是规则引擎的职责；`refactorPolicy` 说"改名传播到哪些面"，怎么定位每个面是重构引擎的职责。
- **平台基线模型随模块分发**：描述 Nop 自身约定的 `code-semantics` 模型放在 nop 平台模块的资源目录（随 `nop-code-meta` 或独立 meta 模块分发）；应用项目用 Delta 增补/覆盖自己项目特有的约定。`nop-code` 核心不内置任何具体框架模型。
- **xdef 校验 + Delta 合成**：与其他 XDSL 一致，`x:schema` 校验、Delta 目录覆盖、`x:gen-extends` 不适用（本 DSL 无生成语义，纯声明）。

### 3.2 索引期消费（nop-code）

```mermaid
flowchart LR
    A[语言适配器<br>AST 提取] --> B[通用符号/边<br>CodeSymbol / CodeUsage / CodeInheritance]
    S[code-semantics 模型<br>规则引擎] --> C[语义应用阶段]
    B --> C
    C --> C1[属性归一<br>accessor → PROPERTY 符号]
    C --> C2[类折叠<br>成员归属重定向]
    C --> C3[隐式引用边<br>字符串属性路径 → INFERRED CodeUsage]
    C1 & C2 & C3 --> D[持久化 + 查询视图]
```

- 语义应用是**符号解析后的固定阶段**（与 `model-extensions-design.md` 的 OVERRIDES 提取同层），不是可选后处理。
- 边置信度口径：accessor 归一边 = EXTRACTED（命名约定确定性）；字符串属性路径边 = INFERRED；折叠不产生边，而是符号归属（`parentId` 重定向 + 原始位置保留在 `extData` 供审计）。
- 增量失效：`code-semantics` 模型文件本身纳入变更检测（与源码同通道）；规则变更触发受影响符号集重投影。

### 3.3 查询期归一（nop-code-service）

- 符号定位/搜索输入 `userName` / `getUserName` / `setUserName` 均归一到同一 PROPERTY 符号；`id` 等被 `exclude` 的访问器保持独立。
- 默认视图过滤 implementation-detail 符号（`_Xxx` 生成类）；`includeGenerated=true` 显式参数才返回，返回时标注"生成物，归属 `Xxx` / 源模型 `xxx.orm.xml`"。
- 实体类的**有效大纲** = 源模型声明（列/关系/alias） + 保留层手写成员；生成样板（getter/setter/PROP_NAME 常量）在大纲视图中折叠为一条"由模型生成"标注，不逐成员展开。

### 3.4 重构消费（nop-refactor，未来模块）

- `refactorPolicy.rename` 定义传播面清单；重构引擎按清单逐面定位引用（Java 直引、accessor、PROP_NAME 常量、owner 模型列、字符串属性路径边、selection 边），给出完整受影响文件集——每面的定位手段即 §3.2 产出的符号与边，重构引擎不自己重新解析。
- `forbiddenEdit` 是**合法编辑面判定**：目标文件命中禁改 glob 时，重构动作重定向为"修改源模型 + 触发重新生成"，不产出对生成物的文本编辑。
- `nop-refactor` 尚不存在；本节是其对外契约的约束来源——任何重构实现必须消费 `code-semantics` 模型，禁止内嵌框架约定。
- **core 侧过渡影响面规划器（N10.4，plan 40）**：`io.nop.code.core.semantics.RefactorImpactPlanner` 是本节契约的**过渡查询/规划面**，不是重构引擎——输入 = 分析结果 + rename 规格 + refactorPolicy 配置，输出 = 结构化影响计划（各面文件集 + 逐文件 `edit`/`redirect-to-model` 处置 + hint）；各面定位手段即 §3.2 产出的符号/边/unresolved 登记（accessor 符号、`CodeUsage` 直引、CONSTANT 词元精确匹配、glob 上下文 unresolved 字符串契约锚点 `matched file '<path>'`、INFERRED 边 source）。词元匹配启发式为已裁定契约限制。真实文本改写仍归 nop-refactor。

## 四、多框架适用性与规则命名空间

### 4.1 表达能力边界

四类规则是**框架无关的形状**，任何"代码生成/转换型"框架的约定，凡能归约为这四种关系之一即可表达：

| 规则 | 通用能力 | 其他框架示例 |
|------|---------|-------------|
| `propertyMapping` | 方法 ↔ 逻辑属性的命名约定归一 | Lombok `@Data` 生成的 accessor、Kotlin data class、C# `get_Xxx`/`set_Xxx`、Protobuf builder accessor |
| `stringPropPath` | 字符串字面量 → 属性/符号引用的上下文 | MyBatis `property="..."` 映射、JPA `mappedBy`/`@Access`、Jackson `@JsonProperty` 反射路径、Spring `@Value("${key}")` |
| `classFold` | "两个类实际是一个逻辑类"的拆分/合成 | C# `partial class`、MyBatis Generator `Xxx extends XxxBase`、JOOQ 生成表类、gRPC `XxxGrpc` 外壳类 |
| `refactorPolicy` | 改动传播面 + 禁改面 + 重定向动作 | MapStruct 映射字段联动、`.proto` ↔ 生成物禁改关系、OpenAPI spec ↔ 生成客户端 |

DSL 描述的是**生成结果与逻辑模型的关系**，不关心生成器实现（codegen 模板、Lombok、注解处理器、独立 CLI 均可）——这是它覆盖其他框架的原因，也是边界：它不理解生成过程，只理解生成产物的语义投影。

**矩阵裁定（N10.3，plan 39，六框架三件套实测 `CrossFrameworkMatrixTest` + csharp 模块测试）**：

| 框架 | 裁定 | 依据 |
|------|------|------|
| Lombok | 可表达（落盘 accessor 归一）；未落盘 @Data 变体 = **能力边界（not-modeled）**，AST 增广属新规则种类预案，非 unresolved 噪声 | 字面 AST 无 accessor 可归一 |
| MyBatis Generator | 可表达：`{base}Base` 后缀折叠（guard 双 false 命名佐证）+ XML `property` 上下文 = **unresolved-only**（无 XML 属性产边形状）；Java mapper call 上下文真产边 | 引擎文本匹配形状 |
| JPA/Hibernate | 注解属性值（mappedBy/@Access）= **需新规则种类**（`annotation` context 形态，§4.1 预案），现形状如实登记 unresolved | PropPathContext 无注解形态 |
| MapStruct | 同 JPA（@Mapping source/target 注解属性值）；冲突消解 = 特异性→装载序（无置信度步） | 同上 |
| protobuf/gRPC | builder accessor 归一可表达（跨形状复用）；`XxxGrpc` 外壳折叠 = **能力边界**（外壳不 extends 内部类型，classFold 形状不适用） | classFold 依赖 superClassName |
| C# partial | 同名合并 = **能力边界**（analyzer 无 partial 处理、无 superClassName；两段符号共存不静默丢弃）；propertyMapping 归一经 csharp 语言复用生效 | csharp adapter 实测 |

表达不了的情形及落点：

- 语义不属于四类形状（注解处理器改变类型推导、字节码增强等）→ **新增规则种类**，这是模型层通用扩展（xdef + 规则引擎），不为单个框架写适配代码。
- 上下文依赖动态反射、静态无法定位 → 标记 unresolved，落 `NopCodeUnresolvedRef`（见 `model-extensions-design.md`），不静默丢弃。

### 4.2 命名空间隔离与冲突消解

- 每条规则以 `id` 隶属一个框架包的命名空间（如 `nop-gen-split`、`mbg-split`、`lombok-bean`）；多个框架的基线模型可同时装载，互不覆写。
- 同一符号允许命中多条规则；产出冲突时按 **特异性优先、置信度次之、模型装载序最后**消解（如 `classFold` 的多重佐证命中数多者优先），消解不掉的登记 AMBIGUOUS 并进 unresolved 审计面，不静默取舍。
- 应用项目经 Delta 只覆盖**自己命名空间**的规则，不修改平台基线命名空间——与 Delta 定制的一般约定一致。

### 4.3 与既有框架适配 DSL 的关系

nop-code 已有 `FrameworkPatternDsl`（`nop-code-core`，N5.3 交付）承载**入口点/路由/DI 模式**识别；本设计的 `code-semantics` 是**符号语义（属性归一/折叠/重构策略）**的独立 xdef，两者同属框架适配 DSL 族但规则族不同、消费阶段不同（前者在入口点/流分析，后者在符号解析后语义应用阶段），不合并；若后续发现规则形状重合，收敛方向是统一为多规则族的单 DSL 而非并行第二套引擎。

## 五、拒绝了什么

| 方案 | 拒绝理由 |
|------|------|
| 硬编码在 `JavaFileAnalyzer` / 各分析器内（现状 Spring 路由的做法） | 每个消费者重复实现同一套约定且互相漂移；违反约束 9；无法被 nop-refactor 复用 |
| 每框架一个 Java SPI 接口（`INopSemanticsProvider` 等） | 接口爆炸；框架约定的演进需要发版；Delta 定制、xdef 校验、跨模块分发都失去载体 |
| 只写进 `docs-for-ai` 让 AI 自觉遵守 | 人读规则不等于机器可执行；查询/重构引擎无法消费散文 |
| 在通用模型中新增 Nop 专属节点/边（如 GeneratedClass、OrmProp） | 污染语言无关模型，其他语言/框架无法复用；语义全部可由现有模型承载（归属重定向 + INFERRED 边 + extData） |
| 分析与重构各自维护规则 | 双事实源必然漂移；同一关系两个消费者给出矛盾答案比没有答案更糟 |

## 六、与已有设计的关系

- `00-vision.md` 约束 9（框架适配不入核心）：本设计是该约束的落地方案之一——DSL 承载规则、规则引擎作为 SPI 消费端；愿景中"DSL 为远期选项"在语义规则维度上被落定为采用。
- `01-architecture-baseline.md`：`IEntryPointPatternProvider` 是本设计的同族先例（框架模式 SPI）；语义应用阶段挂接在语言适配器与符号解析之后。
- `model-extensions-design.md`：INFERRED 边、`CodeUsageKind`、unresolved ref、extData 承载约定均复用该文档的模型扩展；字符串属性路径解析失败落 `NopCodeUnresolvedRef` 而非静默丢弃。
- `symbol-identity-design.md`：属性归一影响 symbolKey 生成——PROPERTY 符号的 key 以属性名为准，accessor 不单独成 key。
- `docs-for-ai/02-core-guides/model-first-development.md` 与 AGENTS.md 生成物 Hard Stop：`forbiddenEdit` 的 glob 集合与"禁改生成物"规则同源；实现时以 `code-semantics` 模型为机器可执行载体，文档为人类读者载体，两者口径一致。
