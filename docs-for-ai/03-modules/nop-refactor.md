# nop-refactor — AI-First 代码修改工具链

> 定位：平台代码工具三件套"读（nop-code）/ 查（nop-lint）/ **改（nop-refactor）**"的"改"面。第一用户是 AI agent：GraphQL 结构化操作 + 机器可核验反馈载荷（self-verification），CLI 为同一引擎的批处理形态。
> 语义权威：本模块源码（RefactorResult/Verification record 与 RefactorOperation SPI 的 javadoc 即契约）。

## 模块拓扑

| 模块 | 职责 |
|---|---|
| `nop-refactor-core` | 语言无关操作框架：`RefactorOperation` SPI（check/plan）+ `RefactorOperationRunner`（apply/verify 框架单点——apply 经 nop-lint `EditPlanApplier`、verify 经 `RefactorVerifier.assemble`，各仅此一处调用）；`RewriteOperation`（codemod）/`RenameOperation`（rename 两档）；`SymbolResolverAdapter` 语言无关 symbol SPI；RefactorResult self-verification 载荷；CLI 批处理形态 |
| `nop-refactor-java` | Java 语言适配（SPI 第一实现）：内嵌声明索引 + 绑定过滤引用搜索（同包/import/限定名）+ rename 两档解析，消费 nop-java-parser 与 nop-lint-java ScopeAnalyzer 公开 API |
| `nop-refactor-orm` | ORM 模型面适配（SPI 第二实现，WI-R2）：XmlSourceParser 字节偏移 facade 声明索引（orm.xml `<entity className>` 内全部 `<column name>` 属性值 span）+ 手工 view.xml token 面（`<col id="prop"/>` 属性值、`prop[...]` fields 文本 token）的定位扫描；rename 单元 = prop name，column `code`（DB 物理名）显式 out of scope（走 WI-R3 gen-migration 通道）；`_gen`/`target/`/`_` 前缀文件跳过并逐文件计数呈现。依赖方向 orm → core 单向 + nop-lint-core（纯文本/结构面，不加载 ORM 语义模型） |
| `nop-refactor-graphql` | `Refactor__*` GraphQL 契约面（四 action）+ beans 装配（app-refactor.beans.xml：biz model + Java 适配器注入） |

依赖方向：java/orm → core 各自单向（core 经 SPI 运行时注入适配，零语言依赖）；graphql → core + java(runtime)；nop-cli-core → core + java(runtime) + orm(runtime)。

## 操作清单 × verification 契约（能力目录）

| 操作 | 入口 | 输入 | 载荷 |
|---|---|---|---|
| 批量 pattern 改写（preview） | `Refactor__previewRewrite` / CLI `nop-refactor preview --rules <prefix> [--json] <files...>` | RewriteInput：rulesetPrefix + paths | RefactorResult（applied=false 不落盘） |
| 批量 pattern 改写（apply） | `Refactor__applyRewrite` / CLI `apply` | 同上 | RefactorResult（applied=true ⟺ 全部计划文件落盘成功；任一文件写盘失败 fail-loud 抛 `NopRefactorException`，无部分成功结果——见「落盘与并发契约」） |
| rename（preview） | `Refactor__previewRename` / CLI `nop-cli refactor rename preview (--symbol <fqn> \| --file <p> --offset <n>) --new-name <id> [--language <id>] [--json] <files...>` | RenameInput：paths（搜索域，按 `--language` 映射的 lint 语言过滤的文件集）+ fqn 或 path+byteOffset（恰一）+ newName；`--language` 默认 `java`（java=java 适配、orm=orm 适配） | RefactorResult（跨文件改写计划 + symbolIntact） |
| rename（apply） | `Refactor__applyRename` / CLI `nop-cli refactor rename apply <同上参数>` | 同上 | RefactorResult（applied=true ⟺ 全部目标文件落盘成功；落盘语义与 fail-loud 边界同上行） |
  （offset 定位约定：**字节偏移**而非字符偏移——UTF-8 文件含多字节字符时两者不同；成员 face 的同类裸调用/`this.` 限定调用点均已绑定并可正常 rename（plan 2661 修复 span 排序缺陷）；保守面保留于 overload 歧义、bound-file receiver 型不可绑定 token、static-import 歧义）

### RefactorResult 载荷（字段不缩水）

- `applied`：preview=false / apply=true（模式标志）。
- `edits`：per-file 结构化编辑（path + 字节区间 + 变更摘要）。
- `diff`：unified diff——AI 的主审读面。
- `verification`：
  - `parseOk`：每个被改文件重解析无 ERROR/missing 节点（AND 聚合）；重解析失败 fail-closed 抛错。
  - `errorNodeCount`：跨文件求和。
  - `residualDiagnostics`：配置规则子集的残留诊断数；`stats.residualRuleCount=0` 表示未配子集（与"已配零残留"机器可区分）。
  - `symbolIntact`：**非 null ⟺ rename RESOLVED 且无回滚**（改写前后目标符号引用计数对称断言，plan 期预演计算）；rewrite 面与 refusal/rollback 路径恒 null。
- `stats`：filesAffected / editsApplied / skipped 四桶（conflict/outOfScope/unresolvedTarget/rolledBack——nonApplied 的计数镜像）/ costTier（v1 恒 IN_PROCESS）/ residualRuleCount。
- `nonApplied`：未应用项显式枚举（reason 四态 CONFLICT/OUT_OF_SCOPE/UNRESOLVED_TARGET/ROLLED_BACK + path + detail）——部分失败是结构化结果，不是错误。

### rename 两档语义

- 第一档：局部变量/参数，单文件（offset 定位）。
- 第二档：字段/非虚方法/类型，模块内符号域（FQN 或 offset 定位）——TYPE 面同步 import 与限定名 mention（dot 边界），非绑定文件的 FQN mention 同样改写；FIELD/METHOD 保守面（receiver 型不可绑定 token → CONFLICT 拒绝）；stale 残留 → plan 期 CONFLICT 拒绝（不落盘损坏状态）。
- 冲突 fail-closed 进 nonApplied（CONFLICT），绝不静默漏改。

### 资源约束（fail-closed 沿 Lint__checkSource 先例）

- `nop.refactor.graphql.max-source-size`（默认 1MB，字节级前置门 + 读后 backstop）。
- `nop.refactor.graphql.max-target-files`（默认 512，读取前拒绝）。
- 退出码（CLI）：0 = 全部应用 / 1 = 存在 nonApplied / 2 = 错误中止。
- rename 的 CLI 适配器发现：ServiceLoader SPI（`META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter`，nop-refactor-java 注册；nop-cli-core runtime 依赖携带）——恰一 provider 才通过，0/>1 均结构化 fail-closed 错误（WI-R1）。
  - **WI-R2 演进**：多 provider classpath 下按 `--language <id>` 过滤恰一（`SymbolResolverAdapter.languageId()` default 方法从类名推导：java/orm）；0 命中结构化错误列出可用 id 集；同 id 多实例结构化错误列全；无 flag 默认 `java` 保持 R1 调用形态下向兼容。
  - **SPI id ≠ lint id**：两个命名空间经显式映射（`orm→xml`、`java→java`）连接——lintable 过滤与 reparse 语言用映射后的 lint id（orm 面走 nop-lint-core 自带 `xml` 绑定，不新建 `orm` lint 语言）；未知 id 在 flag 校验处即被拒（exit 2）。

### ORM 复合改名全流程（prop rename + code 面收尾，WI-R2 × WI-R3）

以「实体属性 `billingDate` → `paymentDate`」为例（对应 erp 金样 commit 01e86fc9b 的手工面）：

1. **① 机器面**：`nop-cli refactor rename apply --language orm --symbol <entity-fqn>.billingDate --new-name paymentDate <module 目录>`——一次落 orm.xml 全部 `<column name>` attr + 手工 view.xml token（`<col id>` / `prop[...]`），CONFLICT（目标 entity 已存在同名 prop）fail-closed 拒绝；`_gen`/`target` 生成物字节不变，构建再生成承接。
2. **② 手工 orm.xml code attr + 迁移生成**：`gen-migration` 是 diff→SQL 生成器，**不会替用户改 orm.xml 的 `code` attr**——手工将同实体的列 `code`（如 `BILLING_DATE` → `PAYMENT_DATE`，及派生的 `<index name>` 标识）改完后，跑 `nop-cli gen-migration`（WI-R3 通道）生成迁移 SQL 并人工评审执行。
3. **③ 重建生成物**：`mvn clean install -DskipTests`（或等价增量构建）触发 codegen 再生成 dao/meta/xmeta/i18n/api bean 面——这些生成物面 rename 命令从不直接改写（OUT_OF_SCOPE + regenerate 提示）。

已知 v1 边界（诚实备案）：view token 传播按「同 prop 名即命中」，无 view→entity 绑定表——同模块内其他实体同名 prop 的同名页面 token 会一并改写（逐 token 文件:行可审读）；ORM 继承实体的父类 prop 归属不解析（目标 entity 元素内找不到即 UNRESOLVED，不猜测）。

## 落盘与并发契约

### 落盘语义（fail-loud，逐文件落地）

`applied=true` 表示全部计划文件都已成功落盘。落地是逐文件 fail-loud，从不是批级原子：任一文件写盘失败即抛 `NopRefactorException`，不产生部分成功的结果对象。异常携带机器可读的部分落地载荷——`landedFiles()`（失败前已落盘的文件清单）与 `notAttemptedCount()`（因中止从未尝试的文件数），消息文本保持人类可读（已落盘枚举 + 失败文件 + 剩余计数），调用方判定已落地集合无需解析消息。崩溃恢复语义显式为 **undo via VCS**：无 journal/事务标记，进程中途被杀后文件集处于混合状态，以版本控制回滚工作区为恢复权威后重跑。`RefactorResult` 既有载荷字段零变更（部分落地数据只存在于失败通道）。

### 编辑应用守卫前置（EditPlanApplier）

写序为 merge → splice → **内存守卫**（改写前后重解析的 error 节点数比对，输入全在内存前置零成本）→ 守卫通过才原子写。守卫被拒的编辑计划零文件落盘（返回 `rolledBack=true`、`appliedEdits=0` 的结果形态，调用契约不变）——被拒内容不出现在磁盘上，并发读取方不可见破损中间态，kill -9 不滞留被拒内容；守卫前置后回滚写不再存在。dry-run 从不写盘，守卫判定不变。

### 写面质量标准（temp 唯一名 + 失败清理 + 原子替换）

三处磁盘写面（EditPlanApplier / lint 结果缓存 / lint baseline）统一为同一标准：`Files.createTempFile` 目标目录内唯一临时名 + 写入 + `ATOMIC_MOVE` 替换 + 失败路径 `deleteIfExists` 清理（清理失败 WARN 不掩主失败）——固定名临时文件的跨进程互踩面结构性排除，崩溃不留半写产物。

### 结果缓存的跨进程互斥与锁生命周期

`--cache` 结果缓存的 load→save 全程读改写临界区由同目录 sibling 锁文件上的文件锁圈定（`LocalFileLock` 使用面引用）：跨进程并发 run 有界轮询后串行化，超时/获取失败 fail-closed 抛错（禁静默降级跳过保存）；同 JVM 的第二个并发持有者立即 fail-closed（运行自身线程嵌套 load→save 可重入）。锁生命周期全部在缓存类内：load 入口获锁、load 失败路径显式释放（失败不毒化后续 run）、save finally 释放；load 与 save 之间中途中止的放弃语义 = CLI 进程域（每 run 一进程，进程退出由 OS 释放文件锁）。BaselineFile 写入走同一 temp+原子替换形态，读路径 fail-closed 语义不变。

## 复杂度预算

nop-refactor 三模块 main Java **4,010 行 / 33 文件**（core 1,848 + java 1,619 + graphql 543），对照 nop-lint 族锚点 21,927 行——预算余量 ~82%。能力归属上游增量（对 nop-lint 净 +399）单列归属——明细见平台 AI 开发记录区的预算审计。

## Runbook 指针

- 规则/DSL 语义（transform/fix 载体语法）：`nop-tools/nop-lint/nop-lint-nop/src/main/resources/_vfs/nop/lint/rules/` 下规则 YAML 即权威示例；lint-rule xdef（lint 模型注册）随 nop-lint-core 资源目录发布，规则 YAML 即权威示例。
- 编辑应用机制（冲突仲裁/原子写/回滚）：`nop-tools/nop-lint/nop-lint-core/src/main/java/io/nop/lint/core/fix/`（EditPlanApplier/FixApplier javadoc）
- 操作框架与载荷类型：`nop-tools/nop-refactor/nop-refactor-core/src/main/java/io/nop/refactor/core/`（operation/symbol 包 + RefactorResult record javadoc）
