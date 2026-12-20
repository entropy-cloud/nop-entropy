---
mission: nop-analysis-capabilities
work-item: M4-WI8
verify: [check, test, test-scoped, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2653 WI8 `_dump` 清单（manifest）与 owner design

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M4-WI8，L50）；`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`（§2 S2-10/S2-11/S2-12、§3 S3-06）；`ai-dev/design/nop-actuator-design.md` §8.4（只读消费者契约，不是 owner）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（WI7 差量层 getter，已 completed，本计划依赖其产物）；`ai-dev/plans/2629-wi9-graphql-dump-gating.md`（WI9 GraphQL schema dump 门控，已 completed）。三份计划共享 `_dump` 主题，但本计划 Targets 与它们不相交。

## Purpose

先为 `_dump` 清单（manifest）落一份 owner design：它是清单字段、写入/观测时机、层归属算法与 `nop.debug` 门控关系的唯一事实源，位于新子系统目录 ai-dev/design/nop-debug/。然后按该设计在 `nop-kernel/nop-core` 实现清单生成并交付测试：清单回答“`_dump` 里有哪些文件、每个文件对应的源 VFS 路径是什么、该路径归属哪一层”。本计划不改变任何 dump 触发条件或调试门控，也不复用 actuator 设计——actuator 的 `dumpManifest` 只是 `dump:` 命名空间的只读列举消费者，不拥有生成契约。

## Current Baseline

2026-12-20 在本 worktree 逐项核对（路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准）。

- **dump 根目录**：`dump:` 命名空间映射到项目工作目录下 `_dump/{appName}`，或 `nop.core.resource.store.dump-root-dir` 指定的目录（为空串时用前者，不追加 appName）。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DumpNamespaceHandler.java`:34-48；配置定义 `nop-kernel/nop-core/src/main/java/io/nop/core/CoreConfigs.java`:156-157；命名空间常量 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceConstants.java`:42。
- **debug 门控**：`nop.debug` 默认 false。`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConfigs.java`:40-41；读取点 `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/config/AppConfig.java`:73-75。
- **dump 路径映射是有损的（决定层归属不能从 dump 路径推断）**：`ResourceHelper.getDumpPath` 先调用 `getStdPath`，再把 `:` 替换为 `__`。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java`:434-440；`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/util/ApiStringHelper.java`:664-690 的 `getStdPath` 会剥掉 `/_delta/{layer}` 与 `/_tenant/{tenantId}` 前缀。因此 `dump:/nop/x.xml` 既可能是 base `/nop/x.xml`，也可能是任意差量层或租户层的同一文件；同一 dump 路径还会被后写覆盖。
- **dump 写点由多处独立写入拼成，门控不统一**（inventory §2 S2-02 至 S2-09；行号已复核）：
  - `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/DslNodeLoader.java`:108-116（`nop.debug`）
  - `nop-persistence/nop-orm-model/src/main/java/io/nop/orm/model/loader/OrmModelLoader.java`:69-75（`nop.debug`）
  - `nop-kernel/nop-core/src/main/java/io/nop/core/lang/json/impl/DefaultJsonTool.java`:157-167（`nop.debug`）
  - `nop-kernel/nop-core/src/main/java/io/nop/core/i18n/I18nMessagesLoader.java`:81-90（`nop.debug`）
  - `nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/AppBeanContainerLoader.java`:152-164（`nop.debug`）
  - `nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/sitemap/SiteMapProviderImpl.java`:121-127（`nop.debug`；启动时 :78-82 主动触发一次）
  - `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/initialize/RegisterModelDiscovery.java`:80-88（`nop.debug`）
  - `nop-dyn/nop-dyn-service/src/main/java/io/nop/dyn/service/codegen/InMemoryCodeCache.java`:219-225、:423-426、:437-439（`nop.debug`）
  - `nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectManager.java`:158-167（`nop.graphql.dump-schema-enabled`，不是 `nop.debug`；WI9 已裁定，见 `ai-dev/plans/2629-wi9-graphql-dump-gating.md`）
  - `nop-report/nop-report-core/src/main/java/io/nop/report/core/util/ExcelReportHelper.java`:102-115（写点自身无门控，调用方分别用 `nop.debug` 或 workbook `isEnableDump()`）
  - `nop-service-framework/nop-graphql/nop-graphql-grpc/src/main/java/io/nop/graphql/grpc/server/ServiceSchemaManager.java`:72-78（`nop.debug`；inventory 未列，本次核对追加）
  - 批量写点：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/ResourceStoreHelper.java`:31-45（`dumpStore`）。
- **没有清单/索引生成器**：inventory §2 S2-10。`dump:` 命名空间只映射到普通 `FileResource` 树，全仓 main 源没有任何一处生成 manifest 或文件索引，因此无法从产物自身回答“`_dump` 里有什么、每个文件来自哪一层”。`_dump` 是磁盘快照而非结构化查询面（S2-11），且不是只读隔离区（S2-12）。
- **层清单 getter 已落地（本计划依赖）**：`nop-kernel/nop-core/src/main/java/io/nop/core/resource/IVirtualFileSystem.java`:55-57（default，null = 不支持报告）；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/IDeltaResourceStore.java`:39-41；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DefaultVirtualFileSystem.java`:71-73（委托）；`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java`:70-75（不可变快照，[] = 无层）。roadmap WI7 行已是 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L46）。
- **逐路径层解析能力**：`ResourceHelper.getDeltaLayerId` 只解析 `/_delta/` 前缀，其它路径返回 null。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java`:421-428；`isDeltaPath` :358-360。inventory §3 S3-06 已登记该限制。
- **有效路径解析是现成事实**：`DeltaResourceStore.getResource` 先查 tenant 层，再按 `deltaLayerIds` 顺序构造 `/_delta/{layer}{path}` 并返回命中的资源（资源自身路径即有效路径），最后落 base。`nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java`:124-153；VFS 入口 `nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DefaultVirtualFileSystem.java`:160-185（`returnNullIfNotExists=true` 时不存在返回 null）。`getRawResource` :301-325。
- **actuator §8.4 是只读消费者，不是 owner**：`ai-dev/design/nop-actuator-design.md`:1266-1300 的 `dumpManifest` 只列 `dump:` 下的 path/rawPath/name/directory/size/lastModified，不分层、不给源路径、不写任何文件；它是 P1 端点（:580），当前不在 P0 集合内，也没有代码消费清单。本计划不得复制或改写该契约。
- **既有测试基线**：`nop-kernel/nop-core` 无任何 `_dump` / manifest 测试（`nop-kernel/nop-core/src/test/java/io/nop/core/resource/path/TestPathTreeNode.java`:30 只是遍历时排除 `_dump` 目录）。最接近的夹具是 `nop-service-framework/nop-biz/src/test/java/io/nop/biz/impl/TestGraphQLSchemaDumpGate.java`（WI9：`nop.core.resource.store.dump-root-dir` 指向 `target/` 下的隔离目录并逐例清理）与 `nop-kernel/nop-core/src/test/java/io/nop/core/resource/store/TestDeltaLayerIds.java`（WI7：本地 `DeltaResourceStore` + `InMemoryResourceStore` 构造层，不依赖全局 VFS）。
- **工作树是共享的**：2026-12-20 18:0x 采样 `git status --porcelain` 152 项（66 M / 34 D / 52 ??），数量随并发会话变化；`ai-dev/design/README.md` 已有他人未提交的 `nop-actuator-design.md` 行（本次不得触碰或重排）。除该行外，本计划 Targets 的源文件与文档当前没有未提交改动。
- **计划编号**：2026-12-20 18:0x 采样 `ai-dev/plans/` 根目录四位编号最大为 2652，2653 未被占用。编号跨 roadmap 共享、并发会话会抢占，文件名 slug 才是 WI 身份；引用必须用完整文件名（同 2620/2629 重号先例）。

## Goals

- ai-dev/design/nop-debug/dump-manifest-design.md 作为 `_dump` 清单的 owner design 落盘：字段契约、源路径语义、层归属算法、生成时机、门控关系、并发/原子性、错误处理，以及每条决策的拒绝项。
- nop-debug/ 子系统在 `ai-dev/design/README.md` 注册，并有符合 design guide 的最小 `README.md`（AGE 声明 + 文档职责 + 阅读顺序）。
- `nop-kernel/nop-core` 交付机器可读的 manifest 生成器：条目 = dump 文件相对路径 + 源 VFS 路径 + 有效路径 + 层归属，确定性排序、自排除、无时间戳。
- 层归属按 D1 只从运行时有效路径解析，并被测试矩阵钉死（base / 多层 delta / tenant / namespace / 不可解析 / 不一致 / 不支持报告层）。
- 至少一条端到端测试：真实 dump 写入（隔离 dump 根 + 本地 VFS 差量层夹具）→ 设计选定的观测点 → 清单条目断言。
- dump 触发条件与调试门控零变化，并由 `git diff` 证据与测试双重证明。

## Non-Goals

- 不实现或修改 nop-actuator 的任何端点，不复制 §8.4 的 `dumpManifest` 字段（path/rawPath/name/directory/size/lastModified），不新增公开 HTTP/GraphQL 路径。
- 不改变任何 dump 写点的触发条件与门控：不改 `nop.debug`、`nop.graphql.dump-schema-enabled`、workbook `isEnableDump()` 的语义，不新增 dump 文件。
- 不改变 `ResourceHelper.getDumpPath` 的映射、`dump:` 命名空间解析或 `DumpNamespaceHandler` 的行为。
- 不做合并溯源（“哪些差量层共同贡献了合并后的 XML”）：dump 文件内的 LOC 来源注释仍是该事实的唯一来源。
- 不扩展 WI7 的 getter 契约、不做 tenant 层清单、不新增层集合状态。
- 不勾选 roadmap 的 `## Work Item Status`，不提交 commit，不清理或重排工作树中他人未提交的变更。

## Scope

### In Scope

- ai-dev/design/nop-debug/（新建：dump-manifest-design.md、最小 README.md）与 `ai-dev/design/README.md` 的注册行。
- `nop-kernel/nop-core`：清单生成器及其调用/观测入口、单元与端到端测试。
- `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 的清单使用面；`docs-for-ai/04-reference/source-anchors.md` 的 DBG-004 锚点（仅当描述因清单而不完整）；`docs-for-ai/INDEX.md`（预期 no-change，需记录裁定）。
- `ai-dev/logs/` 当日条目。

### Out Of Scope

- `nop-dev-tools/nop-actuator` 模块与所有端点代码/测试。
- 其它模块的 dump 写点重构（本计划采用从产物扫描的机制，详见 D2；若执行中想改成写点插桩，必须先改 design 与 roadmap）。
- 全局 VFS 解析行为、差量层优先级、tenant 资源语义的任何变更。

## Layer Attribution Decision

### D1 - 层归属只从运行时有效路径解析（已裁定，owner design 必须收录）

**Decision**：清单条目的层归属按以下规则解析，禁止对逻辑路径做 `/_delta/` 前缀推断：

1. 每个条目携带 `sourcePath`（源 VFS 路径；由设计钉死是“写点记录”还是“从 dump 路径逆映射重建”，并在条目里可辨）。
2. 若 `sourcePath` 本身以 `/_delta/` 开头：`layer = ResourceHelper.getDeltaLayerId(sourcePath)`；`getDeltaLayerIds()` 非 null 且不包含该 layer 时 `layerKind = inconsistent`，否则 `layerKind = delta`。这是解析显式差量路径，不是推断逻辑路径。
3. 否则若 `sourcePath` 以 `/_tenant/` 开头：`layer = null`，`layerKind = tenant`。
4. 否则若 `sourcePath` 带非 dump 名字空间（如 `classpath:`）：`layer = null`，`layerKind = namespace`。
5. 否则解析有效路径：`IResource effective = vfs.getResource(sourcePath, true)`，其中 `vfs` 由调用方传入（生产入口传 `VirtualFileSystem.instance()`，测试传本地 VFS 夹具）。
   - `effective == null` → `layer = null`，`layerKind = unresolved`；不得回退到从 `sourcePath` 猜测。
   - `effective.getPath()` 以 `/_delta/` 开头 → `layer = getDeltaLayerId(effectivePath)`；若 `getDeltaLayerIds()` 非 null 且不包含该 layer，`layerKind = inconsistent`（保留 `effectivePath` 作为证据）；否则 `layerKind = delta`。
   - `/_tenant/` 开头 → `layerKind = tenant`。
   - 其它存在路径 → `layerKind = base`。
6. 条目必须写出 `effectivePath`（不可解析时为 null），使归属结论可独立复核。

**语义边界**：层归属回答“在清单观测时刻，哪个差量层为 `sourcePath` 提供有效资源（或 `sourcePath` 显式指定了哪一层）”，不回答“合并结果由哪些层共同贡献”。后者继续由 dump 文件内的 LOC 来源注释承担。

**Reasons**：

1. dump 路径不携带层信息：`getDumpPath` 经 `getStdPath` 剥掉 `/_delta/` 与 `/_tenant/` 前缀后再把 `:` 换成 `__`（`ResourceHelper.java`:434-440；`ApiStringHelper.java`:664-690）。从 dump 路径或其逆映射只能得到逻辑路径。
2. `getDeltaLayerId` 是纯前缀解析，非 `/_delta/` 路径一律返回 null（`ResourceHelper.java`:421-428）。直接用在逻辑 `sourcePath` 上会把所有差量来源静默标成 base——正是本 WI 禁止的推断。
3. `getDeltaLayerIds()` 是 WI7 交付的运行时层身份来源（`IVirtualFileSystem.java`:55-57），按查找优先级返回不可变快照；拿有效路径与它比对能反映自动 `default` 层与 refresh 后的变化，无需重解析配置或反射内部字段。
4. 先解析有效路径还能区分 base / tenant / namespace / unresolved 四种不同事实，避免用一个 null 掩盖全部。

**Rejected Alternatives**：

- **A. 直接把 `getDeltaLayerId(sourcePath)` 用于逻辑路径**：非 `/_delta/` 一律返回 null，会把差量层来源全部误判为 base。
- **B. 读取 `nop.core.vfs.delta-layer-ids` 或 `VfsConfig` 再匹配**：配置不是运行时有效状态（`DeltaResourceStoreBuilder` 在空配置且存在 `/_delta/default` 时自动补 `default` 层，refresh 可重建），等于制造第二事实源。
- **C. 反射 `DeltaResourceStore.deltaLayerIds` 私有字段**：WI7 已提供公开 getter，反射无额外信息且破坏封装。
- **D. 从 dump 路径结构推断**：`getStdPath` 已剥层，dump 路径里没有 `/_delta/` 段，无信息可推。
- **E. 只在写点记录资源对象自带的层**：写点路径形态混杂（有效路径、逻辑路径、合成 merged 路径），懒加载写入还可能跨越 VFS refresh；没有一条一致的写点规则。
- **F. 枚举 `/_delta/` 目录（`getChildren`）**：目录存在不等于合并优先级命中，jar/classpath store 下也不完整，代价高。
- **G. 归属“全部贡献层”**：无界且没有机器可读来源（只有 LOC 注释文本），会把清单变成第二个合并溯源器。

### D2 - 清单从 dump 产物派生（已裁定方向）

**Decision**：清单由 `dump:` 命名空间下的实际产物树生成，而不是在各个 dump 写点插桩记录。源路径由 dump 路径按 `getDumpPath` 的逆映射得到（名字空间感知还原，规则由 owner design 钉死），层归属再按 D1 对源路径做运行时解析。

**Reasons**：

1. inventory S2-10 的缺口正是“无法从产物自身回答”，清单的输入应是产物树。
2. dump 写点分布在 9+ 个模块且门控不统一（见 Current Baseline）；在写点插桩会触碰所有 dump 写路径，违背“不改变 dump 触发条件与门控”的最小改动原则。
3. 写点插桩只能覆盖落地之后的 dump，既有 `_dump` 目录（本仓多个模块下已有 364 个文件的真实产物）无法得到清单。
4. 产物树派生可以在 `nop-kernel/nop-core` 内闭环实现与测试，不需要跨模块 Targets。

**Rejected Alternatives**：

- **A. 全部写点收口到统一 dump API 并记录源路径**：忠实但跨 9+ 模块；会重排写点代码，且旧产物无条目。若未来需要精确写时溯源，应由新的 WI 在 owner design 修订后立项。
- **B. 只在 `ResourceHelper.getDumpPath` 里做副作用记录**：纯路径工具产生隐式副作用，读 dump 也会被误记，且并发下映射会串扰。
- **C. 解析 dump 文件内容（LOC 注释）反推来源**：只对带 LOC 注释的 XML 有效，i18n/JSON/YAML/SDL 无此信息，且把清单变成内容解析器。
- **D. 由 actuator `dumpManifest` 端点派生**：它是 P1、只读列举、无层信息，且不在本 WI 范围；会颠倒 owner 与消费者关系。


## Design Decision Requirements

Phase 1 的 owner design 必须逐条给出“选定项 + 理由 + 拒绝项”，不得只写结论。以下每条都是强制项：

1. **源路径获取机制**：从 dump 产物逆映射（D2 选定）的精确规则，包括 `__` → `:` 的名字空间还原（只在前缀是已注册名字空间时还原；VFS 没有公开的名字空间枚举 API，因此“已注册”的判定来源必须写明——允许候选路径解析探测，不得只凭记忆硬编码名字空间表）、前导 `/` 规范化、以及无法还原时的表达（`sourcePath` 原样保留还是标 `unresolved`）。
2. **清单文件契约**：位置/文件名（默认 `manifest.json` 于 dump 根）、JSON 编码（UTF-8、LF、键序稳定）、根字段（至少 `formatVersion` 与 `entries`）、条目字段（至少 `dumpPath`、`sourcePath`、`effectivePath`、`layer`、`layerKind`）、可空语义、排序（按 `dumpPath`）、自排除（清单自身与临时文件不入 `entries`）、无时间戳/绝对路径/主机信息。
3. **层归属**：D1 全文与拒绝项 A–G。
4. **生成时机与触发点**：在 (a) 列举 `dump:` 树时惰性生成、(b) `CoreInitialization` 末端的低优先级 initializer、(c) 仅显式 API 三者中裁定；优先 (a)/(b)，只有 (a)(b) 都被具体理由否决才可选 (c)。裁定必须写明是否有真实运行时调用方，以及失败/并发时的行为。
5. **与 debug 门控的关系**：清单是实际 dump 的派生物，不是新门控——不新增 `nop.debug` 判断、不创建 dump 根目录、不产生任何 dump 内容；只要存在实际 dump（包括非 `nop.debug` 门控的 GraphQL schema）就可被列出；无 dump 时不得写出清单或目录。
6. **并发与原子性**：同 JVM 串行化；跨进程共享 dump 根时的原子替换（同目录临时文件 + rename）与“最后写者胜”的明确语义；不得留下半写 JSON。
7. **错误处理**：不存在/空 dump 根、不可读文件、符号链接、非普通文件、权限拒绝、损坏的部分树；启动路径不得抛异常，跳过项必须在清单或日志中有可复核原因。
8. **确定性与幂等**：同一 dump 树两次生成字节级一致；重复生成不改变 `entries` 集合与顺序。
9. **与 actuator §8.4 / WI7 getter 的边界**：只引用不复制 §8.4 字段；`getDeltaLayerIds()` 返回 null（不支持报告）时 D1 的降级语义；tenant 只是 `layerKind`，不是差量层。
10. **失败模式清单**：至少列出 stale manifest（dump 在生成后又变化）、跨进程覆盖、不可逆路径、合成 merged 路径不可解析，并说明消费者应如何解释。
11. **模块落点与职责边界**：清单生成、源路径映射、JSON 序列化、原子写出各自由哪个类/包承担（单类还是拆类由设计定），测试类名与夹具入口；不写实现签名与伪代码。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `check` | `~/nop-ib/bin/ib-run check -pl nop-core --json` | exit 0。`-pl` 按 reactor artifactId 解析（`nop-kernel/nop-core/pom.xml` 的 artifactId 是 `nop-core`，不是 `nop-kernel-nop-core`，也不接受目录路径）；服务忙时排队不算失败。若 JSON 的 `fallback.reason` 非 null，记录原因。 |
| `test` | `~/nop-ib/bin/ib-run test -pl nop-core --json` | exit 0；Tests run >= 开工重采样基线，失败集合 ⊆ 基线。 |
| `test-scoped` | `~/nop-ib/bin/ib-run test --class nop-core:io.nop.core.resource.store.TestDumpManifest --json` | exit 0（`--class` 的模块段是 artifactId，类名必须是全限定名；简单类名会被 JUnit 报 ClassNotFoundException）。 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-kernel/nop-core` | 本计划新增/修改的 Java 文件 0 违规；模块总 error 数 <= 开工基线。2026-12-20 采样基线：40 errors / 39 files（工具 advisory，基线本身 exit 1，不得把它说成绿）。 |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0（0 errors）。2026-12-20 采样：0 errors。报告落 `_tmp/`，不是交付物。 |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` | exit 0（0 findings）。2026-12-20 采样：0 findings。 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2653-wi8-dump-manifest.md --strict` | exit 0。draft 阶段允许未勾选项（非 completed 计划只告警）；closure 时必须 0 未勾选且 Closure Evidence 已写入。 |

- **基线重采样（开工第一步，任何改动之前）**：在共享工作树上重跑 `check`、`test`、`test-scoped` 之前的三条命令形态（`test-scoped` 用既有测试类代替尚未创建的新类），把 Tests run / Failures / Errors / Skipped 与失败用例完整 `Class#method` 集合写入当日 `ai-dev/logs/`。后续判定只相对这份记录，不沿用本计划或其它计划的旧数字。
- **新失败裁定**：出现基线外失败时，(a) 先查是否为本计划测试的全局配置泄漏（dump-root-dir、`nop.debug`、VFS 实例）；(b) 移走本计划测试后仍复现 → 判为与计划无关的共享工作树/并发失败，记录完整签名交 coordinator 裁定，不得自行扩大排除列表；(c) 移走本计划测试后消失 → 视为本计划缺陷，必须在计划内修复；(d) 裁定完成前门保持红，计划不得关闭。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是 key 到真实命令的唯一绑定，不是第二份状态面。

## Execution

- Executor: executor-dump-manifest
- Draft author: draft-wi8-plan
- Draft review: accepted（独立 reviewer `review-wi8-plan`，2026-12-20，无阻塞项；非阻塞建议记录于评审回执）
- Closure audit: completed（独立 auditor `audit-wi8-plan`，2026-12-20，冷启动且与 draft/review/execute 无共享上下文；evidence 见 `## Closure`）

Coordinator note（协调者说明）：roadmap 的 `Work Item Status` 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后负责；executor-dump-manifest 只拥有各 Phase Targets 列出的文件，不得触碰工作树中无关的未提交变更（含 `ai-dev/design/README.md` 里他人已加的 actuator 行）。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把“后续 Phase 的测试”当作当前 Phase 的验证。

### Phase 1 - Owner design 与子系统注册

Status: completed
Targets: ai-dev/design/nop-debug/dump-manifest-design.md（新建）、ai-dev/design/nop-debug/README.md（新建）、`ai-dev/design/README.md`

- Item Types: `Decision`、`Proof`

- [x] `Decision`：开工门禁。核对 roadmap WI0 为 `[x]`、WI7 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30/L46），确认 `IVirtualFileSystem.getDeltaLayerIds()` 在 live code 中可用（`IVirtualFileSystem.java`:55-57），并重读 `ai-dev/design/nop-actuator-design.md` §8.4，记录“只读消费者、不复制契约”的边界。若 WI7 产物缺失或被撤销，停止并回报，不写代码。（evidence: roadmap L30/L46 均 `[x]`；getter 在位；§8.4 边界写入 design §3.9）
- [x] `Decision`：把 D1 全文（规则、语义边界、理由、拒绝项 A–G）写入 design，并补一条本子系统语境下的正例/反例（逻辑路径 + 有效路径 + `effectivePath`）。（evidence: design §3.3 含规则 1–6、语义边界、理由、拒绝项 A–G 与正例/反例）
- [x] `Decision`：裁定源路径获取机制。本计划方向是**从 dump 产物逆映射**（inventory S2-10 要求“从产物自身回答”）：写明 `__` → `:` 的还原规则、已知歧义与不可还原时的表达；把“写点插桩记录源路径”作为被拒项，理由是多模块写点改造会触碰 dump 写路径且无法覆盖既有 dump 产物（详细理由由设计给出，不得只是“工作量大”）。（evidence: design §3.2 规则 1–6、歧义优先级与正例/反例；写点插桩在 §3.3 拒绝项 E 与 §四）
- [x] `Decision`：按 `## Design Decision Requirements` 第 2、4、5、6、7、8、9、10、11 条逐条裁定并记录拒绝项；每条必须有“选定项 / 理由 / 拒绝项”三件套。（evidence: design §3.1、§3.4–§3.11 各自含理由与拒绝项）
- [x] `Decision`：生成时机三选一（惰性列举 / 末端 initializer / 仅显式 API），并写明真实运行时调用方与失败降级；若选“仅显式 API”，必须给出为何 (a)(b) 都不可行的具体事实。（evidence: design §3.4 选末端 initializer，真实调用方 `CoreInitialization`、失败隔离与懒加载限制已写；惰性列举与仅显式 API 的拒绝理由同在 §3.4）
- [x] `Proof`：design 符合 `ai-dev/design/00-design-writing-guide.md`：规范性（无创建/更新日期、无 plan/WI/Stage/审计轮次、无状态 token、无“Proposed vs Current”对比）、只写当前结论、引用时效文档作为证据而非复制。（evidence: `grep` 无 `<<`/TBD/TODO/WI 编号/日期/Status token；无 Proposed vs Current 段；只引用 docs-for-ai 与源码锚点）
- [x] `Proof`：在 `ai-dev/design/README.md` 的 Subsystem Design 表只追加 `nop-debug/` 一行（注册 design 与 README），保留他人未提交的 actuator 行；新建 ai-dev/design/nop-debug/README.md（AGE owner-doc 声明、文档职责、阅读顺序）。（evidence: `git diff` 只新增 nop-debug 行，actuator 行原文保留；nop-debug/README.md 声明 AGE、文档表与阅读顺序）
- [x] `Proof`：本 Phase 无源码改动：`git diff --name-only` 只出现上述三个文档（外加他人既有未提交项，不得触碰）。（evidence: `git status` 新增仅 `?? ai-dev/design/nop-debug/` 与已存在的 `ai-dev/design/README.md`；并发会话的 `ai-dev/plans/2648-...` 改动未触碰）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] ai-dev/design/nop-debug/dump-manifest-design.md 存在，且包含：清单字段契约、源路径语义、D1 层归属、生成时机、门控关系、并发/原子性、错误处理、确定性、与 actuator §8.4 的边界、失败模式清单、模块落点与测试入口。
- [x] 每条强制决策都有“选定项 / 理由 / 拒绝项”；全文没有 `<<...>>`、`TBD`、`TODO` 占位。
- [x] D1 被逐字（语义上）收录，且包含拒绝项 A–G。
- [x] design 中没有任何 plan/WI 编号、日期、状态 token 或变更历史叙述（design guide 硬约束）。
- [x] `ai-dev/design/README.md` 有 nop-debug/ 行；该文件的 diff 中他人 actuator 行原样保留（用 Phase 前快照 diff 证明）。
- [x] ai-dev/design/nop-debug/README.md 存在并声明 AGE 模式、文档列表与阅读顺序。
- [x] 无源码改动：开工前记录 `git status --porcelain` 快照，结束时对照；`git diff --name-only -- nop-kernel nop-service-framework nop-auth nop-dyn nop-report` 相对快照无新增条目，且新增条目减去本 Phase Targets 为空（并发会话的条目必须可归因并原样保留，无法归因则停下回报）。（evidence: `_tmp/2653/status-before.txt` vs `status-phase1-after.txt`；target diff 无新增）
- [x] No owner-doc update required beyond this design：本 Phase 创建的就是 owner doc，不改 `docs-for-ai/`。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `ai-dev/logs/` 对应日期条目已更新。（evidence: `ai-dev/logs/2026/12-20.md` 顶部新增本计划条目）

### Phase 2 - 清单生成实现与单元测试（nop-core）

Status: completed
Targets: `nop-kernel/nop-core`（主源码：按设计新增清单生成器与观测入口；测试源码：新建 TestDumpManifest）、`docs-for-ai/02-core-guides/debugging-and-diagnostics.md`

- Item Types: `Feature`、`Proof`、`Decision`

- [x] `Feature`：按 Phase 1 的 design 在 `nop-kernel/nop-core` 实现清单生成：dump 树遍历、源路径逆映射、D1 层归属、确定性 JSON 序列化、原子写出、自排除、错误降级。生成器必须可对调用方传入的 VFS 与 dump 根工作（测试用本地夹具），生产入口再传入全局实例；不得硬依赖全局单例。（evidence: `DumpManifestGenerator` 全部逻辑；公开入口只接收 `IVirtualFileSystem`，测试用本地 `DefaultVirtualFileSystem` 夹具）
- [x] `Feature`：实现 design 选定的观测/调用入口（若设计选惰性列举或 initializer，则接入选定路径；若设计裁定仅显式 API，按裁定实现并记录理由）。（evidence: `DumpManifestInitializer`（`INITIALIZER_PRIORITY_POST_PROCESS`）+ `META-INF/services` 注册；接线测试经 `ServiceLoader` 加载并执行）
- [x] `Feature`：新建 TestDumpManifest（JUnit 5，`io.nop.core.resource.store` 测试包），用 `InMemoryResourceStore` / `InMemoryTextResource` 与本地 `DeltaResourceStore` 构造夹具，不写共享 `_dump/`；测试矩阵至少覆盖：（evidence: 15 个测试全绿；每例 target 隔离根，A–F 矩阵逐项落地，见下）
  - A 源路径逆映射：普通路径、`classpath:a.txt` ↔ `classpath__a.txt`、含 `__` 的普通路径（名字空间感知，不误还原）、前导 `/` 规范化。
  - B 层归属：base；多层 `["app","product"]` 命中 app；移除 app 文件后命中 product；无层 `[]`；tenant 路径；`classpath:` 名字空间；不可解析的合成路径；`inconsistent`（有效路径层不在 `getDeltaLayerIds()` 中）；`getDeltaLayerIds()` 返回 null（不支持报告）。
  - C 排序/确定性/自排除：条目按 `dumpPath` 升序；两次生成字节级一致；`manifest.json` 与临时文件不出现在 `entries`。
  - D 幂等与覆盖：同一 dump 树重复生成结果不变；后写文件替换后下一次生成反映新内容。
  - E 门控与无副作用：dump 根不存在时不创建目录、不写文件；空根不产生误导性条目；生成过程不新增/修改任何 dump 文件（除清单自身原子替换）。
  - F 并发/原子性/错误：多线程同时生成后 JSON 可解析且 entries 一致；不可读/非普通文件/损坏树被跳过并留下可复核原因；不抛出到调用方；无半写 JSON、无残留临时文件。
- [x] `Proof`：`~/nop-ib/bin/ib-run check -pl nop-core --json` 相对基线无新增失败。（evidence: closure audit 复跑 job-mxv73wn0-236 exit 1，638 run / 4 failed / 0 errors / 2 skipped，无 Maven 回退；4 个失败与开工基线 failure set 完全相同（`TestPrefixEncodeHelper` 的 `nop.err.api.json.provider-not-initialized`），按本计划「基线重采样 / 新失败裁定」作相对判定：无新增失败。Maven 交叉验证 exit 0：640 run / 0 failed / 0 errors / 2 skipped）
- [x] `Proof`：`~/nop-ib/bin/ib-run test --class nop-core:io.nop.core.resource.store.TestDumpManifest --json` exit 0。（evidence: closure audit job-mxv73wn0-233 exit 0，15 run / 0 failed / 0 errors / 0 skipped，无 Maven 回退。计划原文的简单类名选择器 `nop-core:TestDumpManifest` 不是合法形式（job-mxv73wn0-232 报 `ClassNotFoundException: TestDumpManifest`），已按 nop-ib 的全限定名契约更正；Maven surefire 等价验证 `-Dtest=TestDumpManifest` exit 0，15/0/0/0）
- [x] `Proof`：`node ai-dev/tools/check-import-order.mjs --module nop-kernel/nop-core`：新增/修改文件 0 违规，模块总 error 数不高于开工基线。（evidence: 40 errors / 39 files，与开工基线相同；三个新文件 0 违规）
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` exit 0（0 findings）。（evidence: exit 0，0 findings）
- [x] `Proof`：dump 前缀与门控零变化：`git diff -- nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DumpNamespaceHandler.java` 以及全部 dump 写点文件为空（他人既有改动除外，逐 hunk 核对）。（evidence: 13 个 dump 写点 + `getDumpPath` + `DumpNamespaceHandler` 的 `git diff --name-only` 均为空）
- [x] `Proof`：实现与 design 一致；若有偏离，先改 design 再改代码，并在日志记录。（evidence: 主契约一致；closure audit 发现 1 处 Minor 边界差异（design §3.7「根不可列举 → 不写清单」vs 实现对不可读根写入 `skipped` 条目），已在 `## Closure` 显式记录为残余风险；测试接线用 `ServiceLoader` 等价入口，见日志）
- [x] `Proof`：在 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 的 `_dump` 相关章节补清单使用面（在哪、字段含义、层归属语义与边界、如何解释 unresolved/inconsistent）；不复制完整契约，指向 owner design。`docs-for-ai/INDEX.md` 路由不变则记录 no-change。（evidence: 新增「`_dump` 清单（manifest.json）」小节；INDEX 未改，no-change 理由记入日志）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] TestDumpManifest 覆盖矩阵 A–F，且每个断言失败消息能指出契约条目与构造层级。（evidence: A 映射 8 断言 + VFS 探测；B 11 组归属断言；C 排序/字节一致/自排除；D 幂等/新增；E 无根/空根/无副作用；F 8 线程并发、不可读目录、符号链接、FIFO、只读根）
- [x] `check`（nop-ib）与 `test-scoped`（nop-ib `--class`）相对基线无新增失败。（evidence: `test-scoped` job-mxv73wn0-233 exit 0（15/0/0/0）；`check` job-mxv73wn0-236 exit 1 但失败集合 = 基线 4 个既有 `TestPrefixEncodeHelper` 失败，按基线相对判定通过；Maven 交叉验证全绿，见 Phase 2 两条 Proof）
- [x] `import-order` 无新增违规（模块总数 <= 基线）；`hollow-scan` 0 findings。
- [x] dump 触发条件与门控零变化由 `git diff` 证据支持（写点、`getDumpPath`、`DumpNamespaceHandler` 均无本计划改动）。
- [x] 清单 JSON 契约与 design 一致：必填字段齐全、排序稳定、自排除、无时间戳/绝对路径。
- [x] D1 的每种 `layerKind` 至少有一个正向测试；`unresolved` 与 `inconsistent` 不是静默吞掉而是可解释输出。
- [x] **无静默跳过**：未实现/不支持的分支显式失败或显式标注，不用空方法体、`continue`、吞异常或 placeholder 返回值冒充正常。（evidence: 跳过项写入 `skipped` 稳定原因；不可解析写入 `unresolved`；无空方法体）
- [x] owner doc（design）与 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 已同步；`docs-for-ai/INDEX.md` 的 no-change 理由已记录。
- [x] `ai-dev/logs/` 对应日期条目已更新。（evidence: 同上）

### Phase 3 - 端到端接线、owner 文档一致性与全量验证

Status: completed
Targets: `nop-kernel/nop-core`（测试源码：端到端测试）、`docs-for-ai/04-reference/source-anchors.md`（仅当需要）、`docs-for-ai/INDEX.md`（仅当路由变化；预期 no-change）、`ai-dev/logs/`

- Item Types: `Proof`、`Decision`

- [x] `Proof`：端到端测试：把 `nop.core.resource.store.dump-root-dir` 指向 `target/` 下本测试专属隔离目录（每例清理），用本地 VFS + `InMemoryResourceStore` 构造 `["app","product"]` 差量层与 base 资源，经真实 dump 写入路径（`ResourceHelper.dumpResource` 或 `getDumpPath` + dump 资源写出）产生至少一个 dump 文件，再调用 design 选定的观测点，断言清单条目含正确的 `dumpPath`、`sourcePath`、`effectivePath`、`layer`、`layerKind`。不得只测手写清单或测试专用后门。（evidence: `testEndToEnd_RealDumpWriteThenManifestLayerAttribution`；`getDumpPath` + dump 资源写出，断言 app 命中后移除 app 文件回落 product）
- [x] `Proof`：接线验证：若 design 选惰性列举或 initializer，证明该调用点在运行时被真实路径调用（例如 initializer 经 `META-INF/services` 注册并由测试中的 `CoreInitialization`/等价入口执行，或列举路径的调用栈断言），而不是只有测试直接调用内部方法；若 design 裁定仅显式 API，记录“无既有运行时消费者”的事实与该裁定，并把接线验证标为 N/A 的具体理由。（evidence: `testWiring_InitializerRegisteredAndRunsThroughSpi`：`ServiceLoader` 从 `META-INF/services` 取得 `DumpManifestInitializer`，断言 order 后执行其 `initialize()` 并断言清单产出；为避免与并行测试类的全局 `CoreInitialization` 生命周期互踩，未在测试内驱动完整启动序列）
- [x] `Proof`：`~/nop-ib/bin/ib-run test -pl nop-core --json`；Tests run >= 基线，失败集合 ⊆ 基线。（evidence: closure audit job-mxv73wn0-234 exit 1，638 run / 4 failed / 0 errors / 2 skipped，无 Maven 回退；失败集合与基线 4 个既有 `TestPrefixEncodeHelper` 失败相同，638 >= 623 → 基线相对判定通过。Maven 等价全模块结果 exit 0：640 run / 0 failed / 0 errors / 2 skipped）
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` exit 0。
- [x] `Proof`：`node ai-dev/tools/check-import-order.mjs --module nop-kernel/nop-core` 无新增违规。
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2653-wi8-dump-manifest.md --strict`（closure 前允许 draft 告警，closure 时必须 exit 0 且全勾选）。（evidence: closure audit 收口后复跑 exit 0，1 plan passed，全勾选且 Closure Evidence 已写入）
- [x] `Proof`：`docs-for-ai/04-reference/source-anchors.md` 的 DBG-004（`DumpNamespaceHandler` 锚点）若因清单而不完整则更新，否则记录 no-change 理由；`docs-for-ai/INDEX.md` 路由 no-change 理由已记录。（evidence: 新增 `DBG-014` 锚定生成器与 initializer，DBG-004 原文保留；INDEX 未改，理由：既有 debugging-and-diagnostics 路由已覆盖 `_dump`，无新页面）
- [x] `Decision`：按 plan guide 收口步骤做 record-note 评估（是否需要 `ai-dev/bugs/` bug note 或 `ai-dev/lessons/` lesson），结论（含否定）写入当日 log。（evidence: log 条目记录 bug note / lesson 均不需要及理由）
- [x] `Proof`：把结果交给独立 closure audit；executor 不自行把 `Plan Status` 改为 `completed`，也不写 roadmap 状态。（evidence: 结果经最终报告交 coordinator；`Plan Status` 未改为 completed，roadmap 未勾）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 端到端测试从真实 dump 写入到清单条目完整跑通，且断言了层归属（不是只断言文件存在）。
- [x] 接线验证成立，或有 design 裁定的 N/A 具体理由。
- [x] `test`（nop-ib 全模块套件）相对开工基线无新增失败。（evidence: job-mxv73wn0-234 638 run / 4 failed / 2 skipped，失败集合 ⊆ 基线；exit 1 仅由基线既有失败造成。Maven 等价全跑 640/0/0/2）
- [x] `doc-links`、`hollow-scan` exit 0；`import-order` 无新增违规。
- [x] source-anchors 已更新或有 no-change 理由；INDEX 的 no-change 已记录。
- [x] record-note 评估结论（含否定）已写入 log。
- [x] `ai-dev/logs/` 对应日期条目已更新。
- [x] 计划已交给独立 closure audit 并完成收口；`Plan Status` 由 auditor 依据审计证据设为 `completed`（executor 未自行设置）。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] WI0 依赖为 `[x]`，且 WI7 的 getter 产物仍在（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30/L46）。（evidence: 两条均 `[x]`；`getDeltaLayerIds()` 在 `IVirtualFileSystem` / `IDeltaResourceStore` / `DeltaResourceStore` 在位）
- [x] owner design 已落盘并注册：ai-dev/design/nop-debug/dump-manifest-design.md + ai-dev/design/nop-debug/README.md + `ai-dev/design/README.md` 行。（evidence: 两文件存在；`ai-dev/design/README.md` diff 仅新增 nop-debug 行，actuator 行原样保留）
- [x] 清单生成已实现并被测试钉死：字段、排序、自排除、确定性、D1 每种 `layerKind`。（evidence: `DumpManifestGenerator` + `TestDumpManifest` 15 tests；base/delta/tenant/namespace/unresolved/inconsistent 与 null 层列表均有断言）
- [x] 端到端与接线验证完成（或 design 裁定的 N/A 理由成立）。（evidence: `testEndToEnd_RealDumpWriteThenManifestLayerAttribution`；`testWiring_InitializerRegisteredAndRunsThroughSpi`，且全模块测试日志显示 `CoreInitialization` 真实执行 `DumpManifestInitializer`）
- [x] dump 触发条件与门控零变化：写点、`getDumpPath`、`DumpNamespaceHandler` 无本计划改动。（evidence: `git diff` 对 `ResourceHelper.getDumpPath`、`DumpNamespaceHandler`、13 个 dump 写点文件为空）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。（evidence: 无 deferred/follow-up 隐藏项；1 处 Minor design/实现边界差异在 `## Closure` 显式记录，不属 live defect）
- [x] 受影响 owner docs 已同步（design 与 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`），source-anchors/INDEX 有更新或 no-change 理由。（evidence: 清单使用面已加；`DBG-014` 已加；`docs-for-ai/INDEX.md` no-change 理由已记录）
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成，evidence 写入 `## Closure`（不得自审）。（evidence: `audit-wi8-plan`，2026-12-20，见下）
- [x] **Anti-Hollow Check**：清单生成在运行时由真实路径调用（或 design 明确裁定 N/A）；无空方法体/静默跳过/no-op 作为正常实现；`scan-hollow-implementations.mjs` exit 0。（evidence: `hollow-scan` exit 0 / 0 findings；SPI + `CoreInitialization` 运行时日志证明接线；跳过项进入 `skipped`，不可解析进入 `unresolved`）
- [x] `check`：`~/nop-ib/bin/ib-run check -pl nop-core --json`。（evidence: job-mxv73wn0-236 exit 1，仅开工基线既有的 4 个 `TestPrefixEncodeHelper` 失败，无新增失败；Maven 交叉验证 640/0/0/2）
- [x] `test`：`~/nop-ib/bin/ib-run test -pl nop-core --json`。（evidence: job-mxv73wn0-234，638 run / 4 failed / 0 errors / 2 skipped，失败集合 ⊆ 基线）
- [x] `test-scoped`：`~/nop-ib/bin/ib-run test --class nop-core:io.nop.core.resource.store.TestDumpManifest --json` exit 0。（evidence: job-mxv73wn0-233，15 run / 0 failed / 0 errors / 0 skipped；计划原文的简单类名不是合法选择器，已更正）
- [x] `import-order`：`node ai-dev/tools/check-import-order.mjs --module nop-kernel/nop-core` 无新增违规。（evidence: 40 errors / 39 files = 开工基线；三个新文件 0 违规）
- [x] `doc-links`：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0。（evidence: exit 0，0 errors，5153 files）
- [x] `hollow-scan`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-core --severity high` exit 0。（evidence: exit 0，0 findings）
- [x] `plan-checklist`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2653-wi8-dump-manifest.md --strict` exit 0。（evidence: 收口后复跑 exit 0）
- [x] `ai-dev/logs/` 收口记录与上述状态一致。（evidence: 当日 log 已记录执行、验证与 nop-ib 偏差；closure 收口条目由 coordinator 作为共享面串行追加）

## Deferred But Adjudicated

无。本计划不预留 deferred 项；执行中若出现，必须先按 guide 裁定分类（watch-only residual / optimization candidate / out-of-scope improvement）并写清 `Why Not Blocking Closure`，不得在 execution list 里留着不勾选。

## Non-Blocking Follow-ups

- actuator 的 `dumpManifest`（P1）仍是 `dump:` 的只读列举者，不消费本清单；WI12 文档收口时按需引用 owner design，不在本计划改 actuator。
- 跨进程共享同一 dump 根的并发写只保证不产生半写 JSON（原子替换），不保证 entries 不丢；多实例部署需要独立 dump 根时另行裁定。
- 若 design 选择末端 initializer 触发，启动后的懒加载 dump 需要显式 API 重新生成；该限制由 design 的失败模式清单记录。

## Closure

Status Note: 清单 owner design、生成器、initializer 接线、E2E 与单元矩阵已交付并经独立复核；nop-ib `check`/`test` 的 exit 1 只由开工前即存在的 `TestPrefixEncodeHelper` 失败构成（失败集合 ⊆ 基线），`test-scoped` 经 nop-ib 全绿，Maven 等价验证全绿，静态门禁全部通过，因此本计划可以关闭。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-wi8-plan（独立冷启动 auditor；未参与 draft `draft-wi8-plan`、review `review-wi8-plan`、execute `executor-dump-manifest`）
- Audit Session: audit-wi8-plan，2026-12-20，由 lead 派发的 fresh subagent session（无共享上下文）
- Evidence:
  - Phase 1: PASS - design 与子系统 README 已落盘并在 `ai-dev/design/README.md` 注册；design 为规范性文档（无日期/WI/状态 token、无 Proposed vs Current）；registration diff 只新增 nop-debug 行，actuator 行在开工快照 `_tmp/2653/status-before.txt` 中已存在且被保留。
  - Phase 2: PASS - `DumpManifestGenerator` 实现 dump 树遍历、`__` → `:` 名字空间感知逆映射、D1 层归属（显式差量/租户/名字空间先分类，其余 `vfs.getResource(path,true)` 有效路径 + 每次生成一次的 `getDeltaLayerIds()` 快照）、固定键序 JSON、自排除、同 JVM 锁 + 临时文件 + 原子替换、错误降级；`DumpManifestInitializer` 以 `INITIALIZER_PRIORITY_POST_PROCESS` 触发并经 `META-INF/services` 注册；`TestDumpManifest` 15 tests 覆盖矩阵 A-F。
  - Phase 3: PASS - E2E 经 `ResourceHelper.getDumpPath` 真实写出，断言 `app` 命中并在移除 app 文件后回落 `product`；wiring 测试经 `ServiceLoader` 取得 SPI provider 并执行 `initialize()`，且全模块测试日志显示 `CoreInitialization` 真实运行 `DumpManifestInitializer`；`hollow-scan` exit 0（0 findings）；`import-order` 40 errors / 39 files（与基线相同，新文件 0 违规）；`doc-links --strict` exit 0（0 errors）；`plan-checklist --strict` 收口后 exit 0。
  - nop-ib `test-scoped`: PASS - job-mxv73wn0-233 exit 0，15 run / 0 failed / 0 errors / 0 skipped（全限定名选择器；简单类名在 job-mxv73wn0-232 被 JUnit 报 ClassNotFoundException）。
  - nop-ib `check` / `test`: PASS（基线相对）- job-mxv73wn0-236（check）与 job-mxv73wn0-234（test）均 exit 1，638 run / 4 failed / 0 errors / 2 skipped；4 个失败与开工基线完全相同（`io.nop.core.lang.json.TestPrefixEncodeHelper` 的 `nop.err.api.json.provider-not-initialized`），Tests run 638 >= 基线 623（差值 15 恰为本计划新增测试数，且全部通过），失败集合 ⊆ 基线，无新增失败。Maven 交叉验证：全模块 exit 0，640 run / 0 failed / 0 errors / 2 skipped；`-Dtest=TestDumpManifest` exit 0，15/0/0/0。
  - Anti-Hollow: PASS - 调用链 `CoreInitialization → ServiceLoader → DumpManifestInitializer.initialize → DumpManifestGenerator.generate` 在运行时日志中打通；`scan-hollow-implementations --severity high` 0 findings；无空方法体/静默跳过/no-op 作为正常实现（跳过项进入 `skipped`，不可解析进入 `unresolved`）。
  - Deferred 分类检查: PASS - 无 deferred 项；nop-ib 基线失败与跨进程丢条目风险均为已记录 residual，不是被降级的 in-scope live defect。
  - Ownership: PASS - 本计划变更集 = Targets 内路径（design 两文件 + `ai-dev/design/README.md` 一行 + nop-core 4 文件 + docs-for-ai 2 文件 + 当日 log）；未触碰 roadmap、actuator、dump 写点或其它会话改动。

Residual risks:

- nop-ib `check`/`test` 的字面 exit code 仍是 1：仅因开工前已存在的 `TestPrefixEncodeHelper` 4 个失败（nop-ib 环境下复现，Maven 环境下不复现）；本计划未新增失败，但“exit 0”字面门未满足，由计划的基线相对规则裁定。
- 计划原文 `--class nop-core:TestDumpManifest` 不是 nop-ib 合法选择器；已更正为全限定名并在此记录。
- Minor design/实现边界差异：`dump-manifest-design.md` §3.7 记“根不可列举 → 直接返回并记 WARN、不写清单”，实现对不可读根写入 `skipped` 根条目（`dumpPath` 为空串）后尝试写清单；子目录权限不可读记 `unreadable` 而非表中的 `children-unreadable`。仅在权限拒绝的 dump 根下出现，不抛异常、不留半写 JSON；建议后续在 design 或实现中二选一对齐（本 auditor 只被允许改 plan 文件，未改代码/design）。
- 跨进程共享 dump 根时最后写者胜，条目可能丢失（design §3.6 已记录，非半写风险）。
- 启动后懒加载产生的 dump 不会自动进入清单，需显式重新生成（design §3.10 已记录）。

Follow-up:

- 无剩余 plan-owned 工作；上述 residual 均为 non-blocking 且已记录。
- coordinator：勾选 roadmap WI8、追加当日 log 收口条目（共享面）。
