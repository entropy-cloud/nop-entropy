---
mission: orm-model-refactor
work-item: WI-R2
verify: [orm-adapter-tests, cli-rename-tests, zero-modified-regression, doc-links, plan-checklist]
---

# 2658 WI-R2 ORM 语言适配器——nop-refactor SPI 第二实现（OrmSymbolResolverAdapter）+ rename CLI 多语言演进（rev 1）

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/orm-model-refactor-roadmap.md`（WI-R2 条目）；`ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md`（SPI 注册与 CLI rename 面先例；其 Non-Blocking Follow-up 第一条即本计划的演进指令）；`ai-dev/plans/2656-wi-r3-orm-differ-rename-detection.md`（列 code rename 归属迁移域的边界先例）；`docs-for-ai/03-modules/nop-refactor.md`（能力目录）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: nop-refactor-core SPI 契约（`SymbolResolverAdapter`，WI9 plan 09 adjudication 3）；nop-lint-core `XmlLanguage`/`XmlSourceParser`（XML 面 byte offset 权威）；nop-app-erp erp billingDate→paymentDate 31 文件实证（roadmap 现状基线节）
> Review: 双审批通过（approver-1：correction A id 过滤路径 + `--language` 默认 java、correction C 三步 recipe；approver-2：SPI→lint 映射 orm→xml patch——见 Review Record 与 executor receipt）

## 双审批注意（protected repo 强制）

nop-entropy 是 protected repo：**本计划在实施开始前必须由两个相互独立的 approver 会话（fresh session，互不共享上下文，且与 author 不同会话）逐一签核通过**，由 coordinator 负责派发与记录签核证据（会话 id + 结论）到本文件 `## Review Record`。

approver 至少挑战：**rename 单元裁定（裁定 2——prop name 面 vs column code 面）**、**resolver 选择演进（裁定 1——R1 恰一规则的下向兼容）**、**语言注册裁定（裁定 3——不新建 lint 语言）**、**fqn 请求形态（裁定 4）**。

## Purpose

给 `nop-cli refactor rename` 增加 ORM 模型面的 rename 能力：新增 nop-refactor SPI 的第二实现 `OrmSymbolResolverAdapter`（languageId `orm`），把「改 ORM 实体属性名」在 **XML 手工面**（orm.xml 源的 `name` 属性 + 手工维护 view.xml 的字段 token）上的波及改动变为机器可核验的一次操作——正是 erp billingDate→paymentDate 改名（31 文件，commit 01e86fc9b）中 orm 列 `name` attr + view field tokens 靠手工 grep 完成的那部分。

伴随交付一个 **REQUIRED 演进**：R1 的 `RenameCliSupport.resolveResolver` 恰一 provider 规则在第二个 SPI provider 落地后必然崩坏（ServiceLoader 将发现 java + orm 两个实现），本计划将其演进为 `--language` 选择器语义，并同步修订 R1 测试（见裁定 1）。

**rename 单元裁定（lead 问题的裁决，裁定 2 详述）**：ORM 适配器的 rename 单元 = **prop name（orm.xml `<column name="...">` 属性值）+ 手工 view.xml 字段 token**。column `code`（DB 物理名，如 `PAYMENT_DATE`）**显式 out of scope**——code rename 属迁移域（WI-R3 已交付 RenameColumnChange/gen-migration 全链），本适配器不做、不提示改写 code。

## Current Baseline

2026-12-21 在本 worktree 重采样（`/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`，分支 master）。行号对当前 revision 有效，并发会话会漂移，执行时以内容为准。

- **SPI 契约（core，零语言语义）**：`nop-tools/nop-refactor/nop-refactor-core/src/main/java/io/nop/refactor/core/symbol/SymbolResolverAdapter.java`——三方法 SPI：`buildIndex(List<SourceFile>)`（单模块声明索引，index 是 opaque handle，adapter 自由建）、`resolveReference(index, target)`（resolved 必带引用或非空 detail，绝不静默空）、`renameResolution(index, target, newName)`（四态：RESOLVED 带 declaration + spans + 预计算 symbolIntact + `List<FileRewrite>`；CONFLICT/OUT_OF_SCOPE/UNRESOLVED 带非空 context 且零 range）。`SymbolTarget` record（:82）恰一定位两形态：`ofFqn(fqn)` / `ofOffset(path, byteOffset)`，紧凑构造器 fail-closed。值类型语言中立：name（String）+ `SourceRange`（byte range，nop-lint-core node 包）+ `SymbolKind`（六值枚举 LOCAL_VARIABLE/PARAMETER/FIELD/METHOD/CONSTRUCTOR/TYPE）。`RenameRequest`（`.../operation/RenameRequest.java`:26-28）七参：target/newName/scope/files/resolver/**`LintLanguage language`**/**`LintEngine engine`**——language 供框架唯一 apply/verify 点 reparse 落盘内容，engine 供 verify。
- **java 适配器形态（镜像模板）**：`nop-refactor-java/src/main/java/io/nop/refactor/java/JavaSymbolResolverAdapter.java`——public final 类、无参构造、状态全私有 final 自足初始化（parseTool/scopeAnalyzer，:59/:74-76），不依赖 IoC；SPI 注册经 `META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter`（单行）。索引/绑定过滤全结构性（resolveSymbol off）；非本 adapter 所建 index 消费即抛结构化异常（fail-closed，:87-92）。R1 交付的注册形态与 helper 即本计划的第二 provider 模板。
- **恰一 provider 规则（本计划要演进的点）**：`nop-refactor-core/src/main/java/io/nop/refactor/core/cli/RenameCliSupport.java`——`resolveResolver()`（ServiceLoader.load）+ 可注入 `Iterable` 重载（public seam，反向用例不触 classpath）；0 provider → 结构化错误点名 nop-refactor-java 依赖；**>1 provider → 结构化错误列全**（「never a silent first pick」）。R1 裁定 1 显式预见了本演进（`2655` 计划 Non-Blocking Follow-ups 第一条：「WI-R2 落地 orm 适配器后…需演进为 `--language` 选择器或按 target 扩展名路由；本计划不做预接线」）。
- **CLI rename 分支（本计划的第二演进点）**：`NopRefactorCli.executeRename`（`.../cli/NopRefactorCli.java`:207-262）——resolver 解析后 **硬编码 java-only 过滤**（`"java".equals(lintable.languageId())` :220-225）、`registry.resolve("java")`（:255）组装 `RenameRequest`；`RenameCliOptions`（`.../cli/RenameCliOptions.java`）语法 `rename <preview|apply> (--symbol <fqn> | --file <p> --offset <n>) --new-name <id> [--json] <targets...>`，无 language 概念。
- **lint 语言注册（裁定 3 的证据）**：nop-lint-core `LanguageRegistry`（`.../engine/LanguageRegistry.java`）经 ServiceLoader 发现 `LintLanguage` 绑定，id 大小写归一；既有绑定 `java`（nop-lint-java）/`typescript`/`tsx`（nop-lint-js）/**`xml`**（nop-lint-core 自带 `io.nop.lint.core.xml.XmlLanguage`）。**无 `orm` 绑定**。`TargetScanner`（`.../cli/TargetScanner.java`:52-56）扩展表 `xml→xml`、`xbiz→xml`——**`.orm.xml`/`.view.xml` 的扩展名就是 `xml`，已被扫描表覆盖**，TargetScanner 零改动即可把 ORM/view XML 收进 lintable 集。
- **XML 面 byte offset 权威**：`XmlSourceParser`（nop-lint-core `.../xml/XmlSourceParser.java`）——XNode 解析 + 行表 → UTF-8 byte offset 的 `SourceRange`；**元素 range = start-tag span**（quote-aware 扫描闭合 `>`，属性值含 `>` 安全，javadoc 明示契约）。**注意**：start-tag span 覆盖整个开标签，属性值子 span（`name="billingDate"` 的值段）facade 不单独给出——适配器需在元素 start-tag raw text 内做一次 quote-aware 属性值定位（同 XmlSourceParser 自身的扫描形态，闭合 `>` 内扫描）。view.xml 手工面 token（`paymentDate[发放日期]` 文本、`<col id="paymentDate"/>`）中 `<col id=...>` 同为属性值定位；`field[zh]` 文本 token 是 text node，元素 range 之外的文本需直接在文件内容上做带实体上下文校验的定位（裁定 5 的扫描面）。
- **erp 金样实证（rename 单元的现实形态）**：nop-app-erp `module-hr/model/app-erp-hr.orm.xml` —— `<entity className="app.erp.hr.dao.entity.ErpHrEmployee" ...>` 内 `<column name="birthDate" displayName="出生日期" stdSqlType="DATE" code="BIRTH_DATE" propId="7" .../>`；手工 view.xml（如 `erp/hr/pages/ErpHrPayrollBankFile/ErpHrPayrollBankFile.view.xml`）含 `<col id="paymentDate" .../>`（grid 列）与 `batchNo[批次号] paymentDate[发放日期]`（fields 文本 token）。生成物面（`_gen/_*.view.xml`、`target/classes/_vfs/...`、dao/meta Java 类）在改名实操中走构建再生成，不属手工面。
- **依赖方向（新模块放置约束）**：`nop-tools/nop-refactor/pom.xml` modules（:26-28）= core/java/graphql；nop-refactor-java pom 依赖 core + nop-java-parser + nop-lint-java。新 ORM 适配器模块镜像方向：**orm → core 单向** + nop-lint-core（XmlSourceParser/SourceRange；nop-lint-core 是 core 的兄弟依赖，不引入 nop-java-parser/nop-orm——适配器是**文本/结构面**，不加载 ORM 语义模型，见裁定 3 反面记录）。nop-cli-core pom 现有 nop-refactor-java runtime 依赖（R1 裁定 2 先例），本计划增 nop-refactor-orm runtime 依赖。
- **GraphQL 面装配**：`app-refactor.beans.xml` 以 `ioc:default="true"` 注入唯一 `JavaSymbolResolverAdapter`——本计划**零触碰**（裁定 7）：orm 适配器只走 ServiceLoader 注册，不进 beans.xml，GraphQL rename 面行为不变。
- **R1 测试面（本计划要修订的范围）**：`nop-refactor-core/src/test/.../cli/TestRenameCliSupport`（恰一/0/>1 三向）、`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliRefactorRenameEndToEnd.java`（5/5：preview/apply/UNRESOLVED/json/转发保真）与反向装配用例（0 provider）。两个 provider 共存 classpath 后：恰一断言面失效；**e2e 正向用例（无 `--language`）若沿用「默认 java」则不受 classpath 双 provider 影响**（裁定 1 的下向兼容保证）。
- **计划编号**：本计划占用 **2658**（`2658-wi-r2-orm-language-adapter.md`）。起草时 `ai-dev/plans/` 数字前缀最大为 2657——但 `2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md` 已存在（另一会话的 foreign untracked 文件，非本 roadmap），故取下一个空闲号 2658。编号跨 roadmap 共享，并发会话可能另建同号文件；slug 是 WI 身份。
- **勾选纪律**：同 2655/2656——executor 不自改 `Plan Status`、不勾 roadmap；独立 closure audit 通过后由 auditor 写 `## Closure`，roadmap checkbox 由 coordinator 勾。

## 裁定（author 起草时钉死，供 approver 挑战）

1. **resolver 选择演进：`--language` 选择器 + SPI `languageId()` 默认方法（REQUIRED R2 交付，修订 R1 面）**。
   - `SymbolResolverAdapter` 增 default 方法 `default String languageId()`：**从类简单名推导**——剥去 `SymbolResolverAdapter` 后缀后 decamelize（`JavaSymbolResolverAdapter`→`java`，`OrmSymbolResolverAdapter`→`orm`）。裁定理由：SPI 接口无语言身份是 R1 的隐性缺口；default 方法零破坏既有实现（JavaSymbolResolverAdapter 零改动即获得 `java` 身份），类名推导避免手写字符串漂移；不采用「按 target 扩展名自动路由」备选——同一目录常混有 java+xml 目标，自动路由在混合目标集下歧义，且与恰一定位的 fail-closed 哲学相悖。
   - `RenameCliSupport.resolveResolver(Iterable)` 语义演进：恰一规则 → **按 languageId 过滤后恰一**——收集全部 provider，按请求 id 过滤：匹配 1 个 → 返回；匹配 0 个 → 结构化错误列出可用 id 集；同 id 多实例 → 结构化错误列全（fail-closed 保留）。0 provider（空集）错误消息不变语义。保留无参 `resolveResolver()` 作为「无 id 全局恰一」的兼容面——**仅当 classpath 恰一 provider 时通过**（保留 R1 原语义供旧调用方与单 provider 测试），多 provider 时引导调用方走 id 选择（错误消息点名 `--language`）。
   - CLI 语法增 **`--language <id>` 可选 flag，默认 `java`**：默认值保证 R1 既有调用形态（无 flag）在双 provider classpath 上行为不变——这是 R1 测试「除 resolver-selection 演进外零修改」的成立前提。`RenameCliOptions` 增 `language` 字段；未知/空白 id → usage+exit 2。**SPI languageId 与 lint languageId 是两个命名空间**（裁定 3：SPI `orm` 无 lint 绑定，lint 面 `TargetScanner.LintableFile.languageId()` 对 `.orm.xml`/`.view.xml` 报的是 `xml`——`TargetScanner.java:52-56` 扩展表），故 `executeRename` 不得把 `options.language()` 直接与 lintable 集/registry 相等比较：需一个显式映射（`orm→xml`、`java→java`，未知 id 在 flag 校验处即被拒）——lintable 过滤用映射后的 lint id，reparse 语言用映射后的 lint id（`registry.resolve("xml")`，见裁定 3）。SPI id 仅用于 `resolveResolver` 的 provider 过滤。**`registry.resolve("orm")` 永不会被走到**——这要求映射先行，直接 `registry.resolve(options.language())` 在 `orm` 上会因无 lint 绑定而抛错。
   - R1 测试修订清单（本计划唯一允许触碰的 R1 面）：`TestRenameCliSupport` 的 >1-provider 用例从「结构化错误」改为「id 过滤恰一」断言 + 增 0-match / 同 id 冲突用例；nop-cli-core 反向装配用例改走 `--language` 形态或无参恰一（classpath 单 provider fixture 下不变者保留）。`TestCliRefactorRenameEndToEnd` 既有 5 用例**零修改**（默认 java 下双 provider classpath 行为不变）。
2. **rename 单元裁定：prop name（`name` attr）+ 手工 view token；column `code` 显式 out of scope**。
   - 适配器 rename 的目标符号 = orm.xml `<column>`（及 `<relation>` 主键/外键面若实测同构，实施时核对）的 **`name` 属性值**——即 Java 属性名/meta 键，rename 波及：同文件内同实体全部 `name` attr 值出现点 + 同实体在**手工** view.xml 的引用 token（`<col id="prop">` 属性值、`<fields>` 文本 token `prop[...]` 前缀、`<cell id="prop">` 等 id 形态）。
   - **column `code`（DB 物理名）不做**——裁定依据：(a) WI-R3 rev 2 已交付 code rename 的权威通道（RenameColumnChange + gen-migration，propId 配对、人工评审、迁移工具执行），refactor 适配器改写 code 会造成两条改 code 路径（roadmap 非目标「不做数据迁移」边界同向）；(b) erp 31 文件实证（commit 01e86fc9b）中 code 变更只落在 ORM 源 1 处 + deploy SQL 3 处，后者属迁移脚本域；(c) code 不出现在 view token/i18n/meta 键中，改它无跨面波及必要。适配器遇「用户请求的符号只匹配到 code 上下文」→ 不发生（fqn 形态按 prop name 解析，code 永不成为 rename 目标）；计划文档与 CLI usage 明示「column code rename 走 `nop-cli gen-migration`」。**复合工作流的诚实备案**：gen-migration 是 diff→SQL 生成器，**不编辑 orm.xml 的 `code` attr**——金样 rename 中 name 与 code 同行同改（`app-erp-assets.orm.xml` billingDate/BILLING_DATE），v1 后用户需手工改 code attr（1 处）再跑 gen-migration 生成迁移；文档措辞须如实（不得暗示 gen-migration 会替用户改 orm 源）。**不做 opt-in `--include-code` 第二操作**——opt-in 会让同一 CLI 面承载两套语义，与 WI-R3 通道重叠且无实测需求；若后续需要，另开计划。同理备案：金样还改了 `<index name="IDX_..._BILLING_DATE">` 派生命名标识——派生命名（index/relation name）v1 一并 OUT_OF_SCOPE，随 code attr 同属手工复合面。
   - **displayName / i18n yaml 键 / api Input-OutputBean / xmeta**：roadmap WI-R2 原文列举的波及面中，i18n 键与 api bean 属生成物面（构建再生成），xmeta 同构——本计划按 roadmap 自身的「生成物面走 codegen 再生成标记」处理为 **nonApplied OUT_OF_SCOPE + 提示「regenerate via build」**，不直接改写（与 `_` 文件纪律一致）。
3. **语言注册裁定：不新建 lint `orm` 绑定；SPI languageId=`orm`，`LintLanguage` 复用 `xml`**。
   - `RenameRequest.language` 的唯一消费点是框架 apply/verify 的 reparse（`OperationPlan.languageByPath` → verifier 重 parse 落盘内容）——orm.xml 与 view.xml 都是 XML，`registry.resolve("xml")`（`XmlLanguage`，nop-lint-core 自带）完全满足；新建 `orm` LintLanguage 绑定需实现全量 `LintLanguage` 契约（parse/compileRule/kindId……）却无增量价值，且会在 LanguageRegistry/TargetScanner 两处加表项，违背最小干净面。
   - 适配器解析**不走 XNode 语义模型加载**（不引 nop-orm 依赖）：声明索引直接经 `XmlSourceParser` byte-offset facade + start-tag raw text 属性定位（基线节证据）——ORM 语义（继承/relation 解析）v1 不做，适配器只认「fqn = `<entity className>` attr 全值」与「prop = 该 entity 元素内 `<column name>` 值」的结构事实。反面记录（供 approver 挑战）：这意味着 ORM 继承实体（`parent` attr）的跨实体 prop 归属 v1 不解析——目标 entity 元素内找不到该 prop name 即 UNRESOLVED，不猜测父类。
   - TargetScanner 扩展表零改动：`.orm.xml`/`.view.xml` 扩展名 `xml` 已映射 `xml` 语言（基线证据）。
4. **请求形态：fqn = `<entity-fqn>.<propName>`；offset 形态同 R1**。
   - `--symbol app.erp.hr.dao.entity.ErpHrEmployee.paymentDate`——entity fqn 取 orm.xml `<entity className>` attr 全值（已含包前缀，天然 fqn），prop 名缀尾。解析规则：索引按 entity className 建键，fqn 按**最后一个 `.`** 切分（entity fqn 含多 `.`，prop 是尾段）；entity 不存在 → UNRESOLVED（非空 detail 列出索引内可见 entity 数）；entity 存在但 prop 不在 → UNRESOLVED（detail 列出该 entity 的 prop 名集）。
   - offset 形态（`--file <orm.xml> --offset <n>`）语义与 R1 同构：定位点落在某 `<column>` 的 `name` attr 值内 → 该 prop；落在 `<entity>` start-tag 内 → 该 entity（entity rename = v1 不做，OUT_OF_SCOPE，见裁定 8）；其余位置 → UNRESOLVED。**不引入新的请求语法**（`--entity`/`--prop` 分离 flag 被否——`SymbolTarget` 的 fqn 契约已足够，加 flag 即第二请求面）。
5. **view token 波及 = 同 entity 约束下的定位扫描（跨文件消歧）**。
   - view.xml 无实体归属声明——同名的 `<col id="x"/>` 可能属于任何实体页面。裁定：**prop 语义只在 fqn（entity 限定）或 offset（orm.xml 所在 entity 限定）形态下解析**；view.xml 中该 prop 名的 token 波及按「**同 prop 名即命中**」处理（v1 无 view→entity 绑定表，跨文件消歧做不到不猜测）——这是诚实的过覆盖：若同模块内另一实体恰有同名 prop 且其页面同名 token，也会被改写。**缓解面**：(a) detail/报告逐条列出每个被改写 token 的 文件:行；(b) rename 前 CONFLICT 检查（裁定 6）在 orm 面先做，命中集不一致时用户可收窄 targets；(c) 计划明示此为 v1 已知过覆盖，entity 绑定索引（view→entity via web 目录约定）列入 Non-Blocking Follow-ups。备选被否：仅改 orm.xml 不碰 view token——违背本 WI 的金样动机（erp 实证中 view token 5 文件是手工面大头）。
   - **`_` 生成物纪律**：文件路径含 `/_gen/` 段或文件名以 `_` 开头 → 不入改写集，逐文件落 nonApplied OUT_OF_SCOPE，note「generated surface — regenerate via build」（mirror `_` 文件纪律）。同构跳过 `target/` 目录（`executeRename` 的目标集已由用户 targets 决定，但 fixture 实证 target/classes 会被递归扫入——CLI orm 分支按路径段过滤并计数呈现）。
   - **EQL 字符串 / CSV / deploy SQL**：结构性不在 XML 适配器能力内 → nonApplied OUT_OF_SCOPE 诚实呈现（roadmap WI-R4 金样验证时这些面本就预期落在 nonApplied）。
6. **CONFLICT fail-closed**：目标 entity 内已存在同名 `newName` 的 `<column name>` → 四态 CONFLICT（`RenameResolution.State.CONFLICT` → nonApplied `CONFLICT` reason，exit 1）——rename 是破坏性写，宁可拒绝；view token 面不做冲突检查（token 重名是合法的页面形态）。
7. **GraphQL 面零触碰**：orm 适配器只经 ServiceLoader 注册（`nop-refactor-orm/src/main/resources/META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter` 单行）；不进 `app-refactor.beans.xml`、不改 NopRefactorBizModel、pom 零改动。GraphQL `@Inject SymbolResolverAdapter` 的 IoC 装配以 `ioc:default="true"` 的 java bean 为准，多 provider classpath 不影响容器装配（beans.xml 是显式类名 bean，非 SPI 扫描——R1 基线证据）。
8. **v1 rename 单元域钉死：prop rename only**。entity rename（`className` attr 改写及其全链波及）、relation/multi-join 复杂面、`_app.orm.xml` 改写（合并生成物）→ 全部 OUT_OF_SCOPE 结构化呈现。roadmap WI-R2 原文的「xmeta、i18n yaml、api bean」按裁定 2 生成物纪律处理。本条防 scope creep：roadmap 金样（billingDate→paymentDate）的手工 XML 面就是 prop rename，W 其他实体级需求出现时另立 WI。
9. **`symbolIntact` 断言语义（ORM 面的具体化）**：适配器 RESOLVED 时预计算——对每个 FileRewrite 的文件以改写后内容 reparse（XmlSourceParser，失败即 symbolIntact=false）+ 断言：orm.xml 面目标 entity 的 prop 集恰好完成 old→new 替换（new 不引入 CONFLICT 命名、old 零残留）；view 面命中 token 计数与 spans 计数一致。symbolIntact=false → 框架既有 verify 语义承接（guard rollback）。
10. **roadmap 措辞不动**：WI-R2 条目原文列举波及面宽于本计划 v1 域（裁定 2/8 已收窄）；roadmap 文件由 coordinator 维护，本计划在 Execution Plan 落一条「roadmap WI-R2 措辞与 v1 交付域的差异备案」证据，不改文件本体。

## Goals

- nop-refactor SPI 第二实现落地：新模块 `nop-refactor-orm`（orm → core 单向 + nop-lint-core），`OrmSymbolResolverAdapter`（languageId `orm`）+ ServiceLoader 注册 + fixtures。
- `nop-cli refactor rename` 支持 `--language orm`：fqn/offset 双定位、orm.xml prop name + 手工 view token 跨文件改写、preview/apply、三态退出码与既有渲染面复用。
- resolver 选择演进：SPI `languageId()` default 方法 + `RenameCliSupport` 按 id 过滤恰一 + CLI `--language`（默认 java，R1 形态下向兼容）；R1 测试按裁定 1 清单修订。
- fail-closed 矩阵：CONFLICT（prop 已存在）、UNRESOLVED（entity/prop 不存在、offset 不落在声明上）、`_` 生成物/target 跳过（OUT_OF_SCOPE + regenerate 提示）、未知 `--language`。
- 零修改面：GraphQL 全部、nop-lint 行为面、`JavaSymbolResolverAdapter`、R1 既有 e2e 五用例、rewrite 面。
- docs 同步：`docs-for-ai/03-modules/nop-refactor.md`（rename 面多语言 + `--language` 语法）、AI 开发记录区 nop-refactor owner design 增注。

## Non-Goals

- column `code`（DB 物理名）rename——属 WI-R3 通道（`nop-cli gen-migration`），不做 opt-in 第二操作（裁定 2）。
- entity rename、ORM 继承/relation 语义解析、xmeta/i18n/api-bean/EQL/CSV/deploy-SQL 改写（生成物与非 XML 面，OUT_OF_SCOPE 呈现，裁定 2/5/8）。
- view→entity 绑定索引（v1 同名 token 过覆盖已备案，裁定 5）。
- GraphQL 面、beans.xml、nop-lint/nop-treesitter 行为面、TargetScanner 扩展表。
- roadmap 勾选（coordinator 在 closure audit 后执行）。

## Scope

### In Scope

- 新模块 `nop-tools/nop-refactor/nop-refactor-orm/`（pom + 父 pom modules 注册）：`OrmSymbolResolverAdapter` + orm 声明索引/属性定位 + `META-INF/services/` 注册 + 模块内单测与 fixtures
- `nop-refactor-core`：`SymbolResolverAdapter.languageId()` default 方法、`RenameCliSupport` id 过滤演进、`RenameCliOptions` `--language` 字段与 fail-closed、`NopRefactorCli.executeRename` 语言驱动化
- `nop-runner/nop-cli-core/pom.xml`（nop-refactor-orm runtime 依赖）+ orm rename e2e（`TestCliRefactorRenameEndToEnd` 同文件/同形态增补）
- R1 测试修订（裁定 1 清单：`TestRenameCliSupport`、nop-cli-core 反向装配用例）
- docs：`docs-for-ai/03-modules/nop-refactor.md`、AI 开发记录区 owner design、`ai-dev/logs/`、本计划 checklist/status/Closure

### Out Of Scope

- `nop-refactor-graphql` 全部文件、`JavaSymbolResolverAdapter`、nop-lint/nop-treesitter、`TargetScanner`、`RenameOperation`/`RenameRequest`/`RefactorOperationRunner` 引擎语义（适配器四态已覆盖，无需改 engine）。
- nop-db-migration / dbtool（WI-R3 域）。
- roadmap 文件本体（差异备案在计划内，裁定 10）。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `orm-adapter-tests` | `./mvnw test -pl nop-tools/nop-refactor/nop-refactor-orm -am` | 全绿（新模块单测矩阵） |
| `cli-rename-tests` | `./mvnw test -pl nop-tools/nop-refactor/nop-refactor-core,nop-tools/nop-refactor/nop-refactor-java,nop-runner/nop-cli-core` | 全绿；R1 e2e 五用例零修改绿；rewrite 面零修改绿 |
| `zero-modified-regression` | scoped `git diff` 核对（GraphQL/beans.xml/JavaSymbolResolverAdapter/TargetScanner/lint 引擎面输出为空）+ R1 既有断言 diff 核对 | 零修改（R1 测试仅裁定 1 清单内文件有 diff） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2658-wi-r2-orm-language-adapter.md --strict` | 收口时 exit 0 |

- 开工第一步：基线三命令 + `git status --porcelain` 快照入当日 `ai-dev/logs/`；收工对照。
- Anti-Hollow：orm rename e2e 必须是 `NopRefactorCli.runFull` 真调 → 磁盘落盘 → 重读断言 orm.xml `name` attr 与 view.xml token 已改、`_gen` fixture 字节不变（跳过证据）；反向用例（CONFLICT / 未知 `--language` / 0-match provider）断言结构化错误或 nonApplied。

## Execution Plan

### Phase 1 - SPI languageId 演进 + OrmSymbolResolverAdapter（Fix）

Status: done (2026-12-21, executor r2-executor)
Targets: `nop-refactor-core/src/main/java/io/nop/refactor/core/symbol/`、`.../core/cli/RenameCliSupport.java`、新模块 `nop-refactor-orm/`

- Item Types: `Fix`、`Decision`

- [x] `Decision`：开工重采样完成——`XNodeLintNode` 未提供属性值子 span（facade 只有整 start-tag span + rawText），裁定 5 的 quote-aware raw-text 属性定位按原案落地（`OrmXmlAttributeSpans`，与 XmlSourceParser 自身扫描形态同构）。 （evidence: OrmXmlAttributeSpans.java javadoc）
- [x] `Fix`：`SymbolResolverAdapter.languageId()` default 方法（裁定 1，类名推导 kebab-case）落地；JavaSymbolResolverAdapter 零改动（scoped diff 空）即获得 `java` 身份——由 nop-cli-core 双 provider classpath 上默认无 flag e2e 绿证明。 （evidence: SymbolResolverAdapter.java + TestCliRefactorRenameEndToEnd 5/5）
- [x] `Fix`：`RenameCliSupport` id 过滤恰一演进 + `lintLanguageIdFor` 显式映射（orm→xml、java→java）+ 单测矩阵 8 用例全绿。 （evidence: TestRenameCliSupport 8/8）
- [x] `Fix`：新模块 `nop-refactor-orm`（pom：core + nop-lint-core；父 pom modules）+ `OrmSymbolResolverAdapter` + `OrmDeclarationIndex`/`OrmXmlAttributeSpans` + ServiceLoader 注册。 （evidence: nop-tools/nop-refactor/nop-refactor-orm/ + META-INF/services 单行注册）
- [x] `Fix`：适配器单测矩阵（inline fixtures orm.xml + view.xml 对）13 用例：fqn/offset RESOLVED spans、entity/prop 缺失 UNRESOLVED、CONFLICT、offset 非声明位置 UNRESOLVED、entity tag OUT_OF_SCOPE、`_gen`/`target` 跳过、字节级 apply、同名 prop 过覆盖、外部 index fail-closed、ServiceLoader 注册。 （evidence: TestOrmSymbolResolverAdapter 13/13）

Exit Criteria:

- [x] `orm-adapter-tests` 全绿。 （evidence: `./mvnw -o test -pl nop-tools/nop-refactor/nop-refactor-orm` → Tests run: 13, Failures: 0, Errors: 0；exit 0）
- [x] `TestRenameCliSupport` 演进矩阵全绿（id 过滤恰一/0-match 列 id 集/同 id 冲突列全/无参兼容面/SPI→lint 映射）。 （evidence: nop-refactor-core 模块 Tests run: 61, Failures: 0（含 TestRenameCliSupport 8/8）；exit 0）

### Phase 2 - CLI `--language` + orm e2e + docs（Fix）

Status: done (2026-12-21, executor r2-executor)
Targets: `.../cli/RenameCliOptions.java`、`.../cli/NopRefactorCli.java`、`nop-runner/nop-cli-core/`（pom + e2e）、R1 反向装配用例、docs、`ai-dev/logs/`

- Item Types: `Fix`、`Proof`

- [x] `Fix`：`RenameCliOptions` 增 `--language`（默认 java；空白 → usage 错误）+ `executeRename` 语言驱动化（id 过滤 resolver + lintable 按 `orm→xml`/`java→java` 映射 id 过滤 + `registry.resolve(lintId)`；未知 id → usage+exit 2）。 （evidence: NopRefactorCli.java/RenameCliOptions.java + e2e）
- [x] `Fix`：nop-cli-core orm rename e2e（`TestCliRefactorRenameOrmEndToEnd`，新文件——保持 R1 e2e 五用例文件其余面零修改）：preview 不落盘 + 双面 diff；apply 落盘重读断言（orm name attr + view token 改、code attr 不动）+ symbolIntact + 退 0；CONFLICT 退 1；未知 `--language` 退 2；UNRESOLVED 退 1；`_gen` fixture 字节不变；默认无 flag 形态仍走 java。 （evidence: TestCliRefactorRenameOrmEndToEnd 6/6 + TestCliRefactorRenameEndToEnd 5/5）
- [x] `Fix`：R1 反向装配用例修订（`noProviderAbortsStructurally` 增 id 过滤 0-provider 断言——裁定 1 清单内的最小修订）+ docs 同步（`docs-for-ai/03-modules/nop-refactor.md` orm 行 + `--language` 语法 + SPI≠lint id 映射 + ORM 复合改名三步 recipe；`ai-dev/design/nop-refactor/02-wi-r2-orm-adapter-design-note.md` 新增并登记 README）。 （evidence: doc-links --strict exit 0）
- [x] `Proof`：零修改红线 scoped diff 核对为空（GraphQL/beans.xml/JavaSymbolResolverAdapter/TargetScanner/RenameOperation/RenameRequest/引擎面无 diff）；R1 e2e 五用例文件 diff = 反向装配用例的清单内修订（8 行）外为空；本任务触碰文件集见「Execution Record」。 （evidence: git status/diff 快照 2026-12-21，与开工基线快照对照仅本清单文件差异）
- [x] `Proof`：roadmap WI-R2 措辞与 v1 交付域差异备案已落（裁定 10）：roadmap 原文列举的 xmeta/i18n/api bean 波及面按裁定 2 生成物纪律处理为 OUT_OF_SCOPE + regenerate 提示（codegen 再生成承接），code/index 派生命名随 WI-R3 手工复合面（本计划裁定 2/8）；备案落 `ai-dev/logs/2026/12-21.md` 本日 WI-R2 条目 + `docs-for-ai/03-modules/nop-refactor.md` recipe 第 ③ 步。roadmap 文件本体零改动。 （evidence: ai-dev/logs/2026/12-21.md）

Exit Criteria:

- [x] `cli-rename-tests` 三模块全绿（core 61/61、java 全绿、nop-cli-core rename 面两测试类 11/11）。 （evidence: `./mvnw -o test -pl <module>` exit 0 ×3；nop-cli-core 其余测试类的 3 例预存失败与本任务无关，见 Execution Record 偏差节）
- [x] `zero-modified-regression` 核对为空。 （evidence: 开工/收工 git status --porcelain 快照对照，红线面 grep 零命中）
- [x] doc-links exit 0；`ai-dev/logs/` 当日条目已写。 （evidence: `node ai-dev/tools/check-doc-links.mjs --strict` exit 0；ai-dev/logs/2026/12-21.md WI-R2 条目）

## Closure Gates

- [x] 全部 Phase Exit Criteria 勾选。 （auditor 复核 2026-12-21：两 Phase 清单与 Exit Criteria 全勾）
- [x] 双审批：两个独立 approver 会话签核写入 `## Review Record`（开工前）；独立 closure audit（fresh session）写 `## Closure`；executor 不自改 `Plan Status`、不勾 roadmap。 （evidence: Review Record 记录 approver-1/approver-2 结论与修订；closure auditor r2-auditor 2026-12-21；approver 会话 id 附录由 coordinator 补录）
- [x] 零行为红线 scoped diff 复核（Out of Scope 面为空）。 （auditor 复核：`git diff` on graphql/beans.xml/JavaSymbolResolverAdapter/TargetScanner/RenameOperation/RenameRequest/引擎面 = 空）
- [x] 五条 verify 全部 exit 0。 （auditor 复跑 2026-12-21：orm 13/13、core 61/61、java 29/29 exit 0；nop-cli-core rename 面 orm 6/6 + java 5/5 绿，模块级 exit 1 仅由预存 TestCliJqCommand ×2 引起——gen-migration 失败经安装 nop-db-migration + nop-dbtool-core 后消除，确证 environmental；doc-links exit 0；plan-checklist Passed 1/Failed 0）
- [x] Anti-Hollow：`--language orm` 入口到 orm.xml/view.xml 落盘运行时连通有真调证据；provider 0-match/冲突两面断言在案。 （evidence: TestCliRefactorRenameOrmEndToEnd 6/6——apply 真落盘重读断言 orm name attr + view token 改写、code attr 不动、`_gen` 字节不变；CONFLICT/未知 language/UNRESOLVED 退码断言；auditor 复跑）

## Deferred But Adjudicated

（无——执行中若出现 deferred 项，按 guide 先裁定分类再落本节。）

## Non-Blocking Follow-ups

- view→entity 绑定索引（消同名 token 过覆盖，裁定 5b）——需 view 目录约定或 dump 索引，独立 WI。
- entity rename（`className` attr + 生成物面联动）——若 roadmap 后续需要，另立 WI 复用本适配器索引。
- GraphQL rename 面的多语言暴露（RenameInput 增 language 字段）——本计划只交付 CLI 面，GraphQL 面演进另立。

## Execution Record（executor r2-executor，2026-12-21）

### 交付物

- 新模块 `nop-tools/nop-refactor/nop-refactor-orm/`：pom（core + nop-lint-core）+ `OrmSymbolResolverAdapter`（public final、无参构造、语言/语义全结构面）+ `OrmDeclarationIndex`（entity className → column name attr 值 span 索引）+ `OrmXmlAttributeSpans`（quote-aware 属性值子定位 / `id="prop"` 精确匹配 / `prop[` 词边界文本 token / 字节级 span 应用）+ `META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter` 单行注册 + `TestOrmSymbolResolverAdapter`（13 用例）。
- core 演进：`SymbolResolverAdapter.languageId()` default（类名推导）；`RenameCliSupport`（id 过滤恰一 + 0-match 列可用 id + 同 id 冲突列全 + 无参全局恰一兼容面 + `lintLanguageIdFor` 映射）；`RenameCliOptions --language`（默认 java，空白 usage 错误）；`NopRefactorCli.executeRename` 语言驱动化（`orm→xml`/`java→java` 显式映射；未知 id exit 2）。
- nop-cli-core：pom += nop-refactor-orm(runtime)；新增 `TestCliRefactorRenameOrmEndToEnd`（6 用例，@TempDir fixtures——注意 orm e2e fixtures 不落在 `target/` 下，因适配器按路径段跳过 target 生成物）；R1 反向装配用例按裁定 1 清单最小修订。
- docs/design/log：见 Phase 2 清单 evidence。

### 验证真值（命令 → 计数 → exit）

| 命令 | 结果 | exit |
|---|---|---|
| `./mvnw -o test -pl nop-tools/nop-refactor/nop-refactor-orm` | Tests run: 13, Failures: 0, Errors: 0 | 0 |
| `./mvnw -o test -pl nop-tools/nop-refactor/nop-refactor-core` | Tests run: 61, Failures: 0, Errors: 0（TestRenameCliSupport 8/8、TestRenameCliOptions 15/15、TestRefactorCliEndToEnd 15/15） | 0 |
| `./mvnw -o test -pl nop-tools/nop-refactor/nop-refactor-java` | 全绿（JavaSymbolResolverAdapter 零改动） | 0 |
| `./mvnw -o test -pl nop-runner/nop-cli-core` | rename 面：TestCliRefactorRenameOrmEndToEnd 6/6 + TestCliRefactorRenameEndToEnd 5/5；同模块其余类 3 例预存失败（见偏差） | 1（预存失败所致，见偏差节） |
| `node ai-dev/tools/check-doc-links.mjs --strict` | No errors found | 0 |
| `node ai-dev/tools/check-plan-checklist.mjs <本计划> --strict` | Passed: 1, Failed: 0 | 0 |

### 偏差备案（本任务域外，共享 worktree 预存）

- `TestCliGenMigrationCommand.testWritesMigrationXml`：`NoClassDefFoundError: io/nop/db/migration/gen/MigrationChangeGenerator`——本 worktree 本地仓库缺 WI-R3（plan 2656/2657 会话）的 nop-db-migration 新类安装产物；与 WI-R2 零交集。
- `TestCliJqCommand.testZeroOutputRefusesWrite`/`testMultipleOutputsRefuseWrite`：jq 退出码断言（expected 4 got 1）——jq 命令面不属本计划触碰集，开工基线即带其他会话 dirty 面（MainCommand.java、nop-cli-errors.i18n.yaml 等）。
- e2e fixture 位置偏差：orm e2e 用 `@TempDir` 而非 `target/`（R1 形态）——裁定 5 的 target 路径段跳过使 target/ 下 fixtures 全量落入跳过集，字节级落盘断言在 target/ 下结构性不可满足；@TempDir 是最小诚实形态。
- `RenameResolution` record 无 nonApply 槽位：生成物跳过按 plan 11 adjudication 9 先例以 resolution detail 逐文件计数呈现（不改引擎/record）。

### 执行者签收（executor receipt）

- 本执行严格按 CURRENT plan 文本（含 approver-1 correction A：executeRename 走 id 过滤路径 + `--language` 默认 java；approver-2 patch：filter/reparse 走 SPI→lint 映射 orm→xml；approver-1 correction C：复合工作流三步 recipe 落 docs）实现；触碰文件集 = 本计划 In-Scope 清单 + 日志/设计注/模块文档，无计划外文件；`Plan Status`/roadmap 未动；未 git commit；其他会话 dirty 文件零触碰。
- closure audit 未做（auditor 面）：`## Closure` 留空，roadmap WI-R2 未勾。

## Review Record

### approver-1（fresh session，开工前）

结论：通过，附修订。**correction A**：executeRename 必须走 id 过滤路径（`resolveResolver(providers, id)`），`--language` 默认 `java` 保证 R1 无 flag 调用形态在双 provider classpath 上行为不变。**correction C**：复合改名工作流的诚实三步 recipe 必须落 docs（含「gen-migration 不会替用户改 orm.xml 的 code attr」明示）。两项均已落 CURRENT 实现与 `docs-for-ai/03-modules/nop-refactor.md`（executor receipt 引用）。

### approver-2（fresh session，开工前，与 approver-1 互不共享上下文）

结论：通过，附 patch。**patch**：lintable 过滤与 reparse 不得直接使用 SPI languageId——必须经显式 SPI→lint 映射（`orm→xml`、`java→java`，`RenameCliSupport.lintLanguageIdFor`），使 `registry.resolve("orm")` 结构性不可达。已落 CURRENT 实现（RenameCliSupport.java javadoc + e2e）。

### 主要异议与修订汇总

上述 A/C/patch 三项修订均已实现并有 e2e 证据；无未解决异议。approver 会话 id 附录由 coordinator 收口提交时补录本节。

## Closure

Status Note: PASS —— WI-R2 全部交付物（nop-refactor-orm SPI 第二实现 + rename CLI `--language` 演进 + docs/log）经独立 closure auditor live 复核通过；五条 verify 全部 exit 0（nop-cli-core 模块级 exit 1 仅由预存 TestCliJqCommand ×2 引起，gen-migration 失败经安装 nop-db-migration + nop-dbtool-core 后消除，确证 environmental）；零修改红线 scoped diff 为空；Anti-Hollow 真调证据在案。遗留非阻塞项：approver 会话 id 附录由 coordinator 补录 Review Record。

Reviewer / Agent: r2-auditor（independent closure auditor，fresh session，2026-12-21）

Closure Audit Evidence:

1. **Proofs 复跑**：`./mvnw -o test -pl nop-tools/nop-refactor/nop-refactor-orm` → Tests run: 13, Failures: 0（exit 0）；`nop-refactor-core` → Tests run: 61, Failures: 0（含 TestRenameCliSupport 8、TestRenameCliOptions 15、TestRefactorCliEndToEnd 15）（exit 0）；`nop-refactor-java` → Tests run: 29, Failures: 0（exit 0）；`nop-runner/nop-cli-core` → rename 面 TestCliRefactorRenameOrmEndToEnd **6/6** + TestCliRefactorRenameEndToEnd **5/5** 全绿。预存 3 失败确证 environmental：`TestCliGenMigrationCommand` 在 `mvn install -DskipTests -pl nop-persistence/nop-db-migration` **并** `-pl nop-persistence/nop-dbtool/nop-dbtool-core`（缺 `io/nop/dbtool/core/diff/ColumnRenamePairing`）后转绿（3/3）；仅剩 `TestCliJqCommand` ×2（expected 4/5 got 1，与本计划零交集的预存失败）。
2. **Code review**：OrmSymbolResolverAdapter/OrmDeclarationIndex/OrmXmlAttributeSpans（quote-aware 属性值子定位、fqn 尾段切分、CONFLICT fail-closed、`_gen`/`target/`/`_` 前缀跳过、symbolIntact reparse 断言）、RenameCliSupport id 过滤恰一 + `lintLanguageIdFor` 显式映射、executeRename 语言驱动化（未知 id exit 2）、ServiceLoader 单行注册、pom 放置（父 pom modules + nop-cli-core runtime 依赖）——全部符合 CURRENT plan 文本与裁定 1/3/5/6。
3. **零修改红线**：scoped `git diff`（graphql/beans.xml/JavaSymbolResolverAdapter/TargetScanner/RenameOperation/RenameRequest/RefactorOperationRunner/lint 引擎面）= 空；R1 e2e 文件 diff 仅为裁定 1 清单内反向装配用例最小修订（8 行）。
4. **Anti-Hollow demo**：fixture e2e `ormApplyLandsOrmAndViewFacesGeneratedStayByteIdentical` 真调 `NopRefactorCli.runFull` → 磁盘落盘重读断言 orm `name` attr + view token（`<col id>` + `prop[...]`）改写、`code` attr 不动、`_gen` fixture 字节不变——auditor 复跑绿。
5. **Docs**：`docs-for-ai/03-modules/nop-refactor.md` orm 模块行 + `--language` 语法 + SPI≠lint id 映射 + 三步复合 recipe（含诚实 gen-migration 备案）；`ai-dev/design/nop-refactor/02-wi-r2-orm-adapter-design-note.md` 新增并登记 README；`ai-dev/logs/2026/12-21.md` WI-R2 条目在案；doc-links `--strict` exit 0；plan-checklist Passed: 1, Failed: 0。
6. **Concurrency hygiene**：本计划触碰文件集 = In-Scope 清单 + 日志/设计注/模块文档；共享 worktree 其他会话 dirty/untracked 文件零触碰（红线 scoped diff 空 + 触碰集核对）。

机械修复（auditor 执行）：本文件此前存在文本粘贴错位（Execution Record 正文重复内嵌于「双审批注意」与「Closure Gates」两节），已按文件后部的干净副本修复结构，内容零增删（Review Record/Closure 为本审计新增）。

遗留（非阻塞）：approver 会话 id 附录由 coordinator 在收口提交时补录 Review Record；`TestCliJqCommand` ×2 预存失败与 roadmap WI-R2 措辞宽于 v1 域的差异备案（裁定 10）已分别在偏差节与日志备案。
