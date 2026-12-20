# `_dump` 清单（manifest）设计

**范围**：`dump:` 命名空间产物树（`_dump/{appName}/...` 或 `nop.core.resource.store.dump-root-dir` 指定目录）的机器可读清单；清单生成、源路径逆映射、层归属解析与原子写出。实现位于 `nop-kernel/nop-core`。

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **清单是 dump 产物的派生物**：从 `dump:` 命名空间下实际存在的文件树生成，不在各个 dump 写点插桩，不改变任何 dump 触发条件或调试门控。
2. **源路径由 dump 路径逆映射得到**：`getDumpPath` 把名字空间字符 `:` 替换为 `__`，逆映射只在 `__` 前缀是已注册名字空间时还原该分隔符；还原失败时保留逻辑路径原样，由层归属字段暴露其可解析性。
3. **层归属按 D1 只从运行时有效路径解析**：禁止对逻辑路径做 `/_delta/` 前缀推断；显式差量/租户/名字空间路径先分类，其余路径经 VFS 解析有效资源后，用有效路径与 `getDeltaLayerIds()` 判定。
4. **清单在应用启动序列末端的低优先级 initializer 中生成**：真实运行时调用方是 `CoreInitialization`；没有 dump 产物时零副作用（不建目录、不写文件）。
5. **清单不是新的门控，也不是 actuator 端点契约**：它是 `dump:` 树的普通产物文件；actuator 的 `dumpManifest` 只是该树的只读列举者，本设计不复制其字段。

## 二、背景与动机

`dump:` 命名空间映射为一棵普通文件树。调试期的模型合并结果、IoC bean 合并结果、i18n 合并结果、GraphQL schema 与 site-map 菜单树都写入这棵树。树里的文件是最终合并结果，带有 LOC 来源注释，但没有索引：无法从产物自身回答"`_dump` 里有哪些文件、每个文件对应的源 VFS 路径是什么、该路径归属哪一层"。

从 dump 路径看层归属是不可靠的：`getDumpPath` 先经 `getStdPath` 剥掉 `/_delta/{layer}` 与 `/_tenant/{tenantId}` 前缀，再把 `:` 换成 `__`。因此同一 dump 路径可能来自 base、任意差量层或租户层，且后写覆盖先写。层归属必须回到运行时的有效路径解析，而不是从 dump 路径猜测。

清单的价值边界：

- 它回答"在清单观测时刻，dump 树里有什么，每个条目的源路径与层归属是什么"；
- 它不回答"合并后的 XML 由哪些层共同贡献"——该事实仍只由 dump 文件内的 LOC 来源注释承担；
- 它不是 dump 的触发器、门控或清理机制。

## 三、核心设计

### 3.1 清单产物契约

**位置与命名**：清单固定写在 dump 根目录下，文件名为 `manifest.json`。dump 根目录由 `dump:` 命名空间解析（默认 `_dump/{appName}`，或 `nop.core.resource.store.dump-root-dir`）。

**编码与排版**：

- UTF-8 编码；
- LF 换行；
- 两空格缩进的 JSON；
- 文件以恰好一个换行结尾；
- 不使用平台默认编码或平台换行。

**根对象**（键序固定）：

| 字段 | 类型 | 语义 |
|---|---|---|
| `formatVersion` | 整数 | 当前为 `1`。加性可选字段不升版本；删除、改名或改变既有字段语义必须升版本。消费者必须忽略不认识的字段。 |
| `entries` | 数组 | dump 文件的清单条目，按 `dumpPath` 升序。 |
| `skipped` | 数组 | 被跳过的树节点及稳定原因标记，按 `dumpPath` 升序；无跳过项时为空数组。 |

**条目对象**（键序固定）：

| 字段 | 类型 | 可空 | 语义 |
|---|---|---|---|
| `dumpPath` | 字符串 | 否 | dump 根相对路径，以 `/` 起始、`/` 为分隔符，不带 `dump:` 前缀，不含 `.`/`..` 段。 |
| `sourcePath` | 字符串 | 否 | 由 `dumpPath` 逆映射得到的源 VFS 路径（见 3.2）。 |
| `effectivePath` | 字符串 | 是 | 层归属解析时实际命中的资源路径（见 3.3）；无法解析时为 `null`。 |
| `layer` | 字符串 | 是 | 差量层 id；非差量来源或不可解析时为 `null`。 |
| `layerKind` | 字符串 | 否 | `base`、`delta`、`tenant`、`namespace`、`unresolved`、`inconsistent` 之一。 |

**跳过对象**（键序固定）：`dumpPath`（同条目语义）与 `reason`。`reason` 是稳定标记，不是异常消息：`symbolic-link`、`not-regular-file`、`not-exists`、`unreadable`、`children-unreadable`。异常文本可能含绝对路径与主机信息，因此不进入清单。

**条目集合边界**：

- 只列普通文件，不列目录；
- 根目录的 `manifest.json` 自身不进入 `entries`；
- 根目录中以 `.manifest.json.tmp` 为前缀的临时文件不进入 `entries`；
- 子目录中的同名文件是普通 dump 产物，照常列入；
- 不写时间戳、绝对路径、主机名、文件大小或修改时间：这些字段随环境变化，会破坏确定性，也无法由清单独立复核。

**可空语义**：`effectivePath` 与 `layer` 在 JSON 中以 `null` 出现，不以空串代替；`layerKind` 恒出现，用 `unresolved`/`inconsistent` 表达失败分类，而不是省略字段。

**理由**：单文件、固定键序、稳定排序的 JSON 可以被整体原子替换，读者不会看到半份清单；条目同时给出 dump 路径、源路径与有效路径，使每条归属结论都能脱离生成器独立复核；不写环境相关的元数据，同一棵树的结果才能字节级复现。

**拒绝项**：NDJSON/TSV（无法整体原子替换，跨进程下读者可能看到半行）；每个 dump 文件旁的 sidecar 索引（产物翻倍，且无法覆盖既有 dump）；在清单中记录文件大小/修改时间（随环境和写入次数变化，破坏确定性，元数据列举另有只读端点承担）；用空串代替 `null`（无法区分“没有层”与“层 id 为空”）；不排序、按遍历顺序输出（文件系统枚举顺序不稳定）。

### 3.2 源路径获取机制

**选定项**：从 dump 产物路径逆映射。

**规则**：

1. 输入是相对 dump 根的路径，先统一为以 `/` 起始、`/` 分隔的形式；反斜杠（Windows 产物）在读入时归一为 `/`。
2. 在第一个字符之后查找第一个 `__`。前缀取 `__` 之前、去掉前导 `/` 的部分；前缀必须非空且不含 `/`。
3. 候选源路径 = 前缀 + `:` + `__` 之后的剩余部分。只还原第一个 `__`；后续 `__` 保持原样（源文件名本身可能含 `__`）。
4. 前缀是否"已注册名字空间"由候选路径的真实解析探测：经调用方传入的 VFS 解析候选路径（不要求文件存在、不读内容、不写任何东西）。解析抛 `nop.err.core.resource.unknown-namespace` 即未注册；其它解析错误（如路径被名字空间安全策略拒绝）说明名字空间存在，按已注册处理。
5. 已注册：`sourcePath` 即候选路径，保持名字空间形式（不加前导 `/`）。未注册：`sourcePath` 是步骤 1 归一后的原路径。
6. 前缀不在任何位置查询硬编码的名字空间表：注册集合随应用装配变化，探测是唯一不需要新增公开枚举 API 的事实来源。

**已知歧义**：`__` 到 `:` 的映射有损。若一个真实逻辑路径的首段恰好形如 `classpath__a.txt`，逆映射会优先解释为 `classpath:a.txt`。歧义无法从 dump 路径本身消除；条目同时给出 `dumpPath`、`sourcePath`、`effectivePath`，消费者可据后两者判断该解释是否成立。歧义优先级固定为"名字空间解释优先"，保证同一产物树的映射确定。

**正例/反例**：

| dumpPath | 判定 | sourcePath |
|---|---|---|
| `/nop/core/a.xml` | 前缀 `nop` 不含 `/`，`nop:` 不是注册名字空间 | `/nop/core/a.xml` |
| `/classpath__a.txt` | `classpath` 是注册名字空间 | `classpath:a.txt` |
| `/classpath__a__b.txt` | 只还原第一个 `__` | `classpath:a__b.txt` |
| `/nop__core/a.xml` | `nop` 不是注册名字空间（`nop__core` 是普通目录名） | `/nop__core/a.xml` |
| `/nop/foo__bar.xml` | `foo__bar` 的前缀是 `nop/foo`，含 `/`，不是名字空间 | `/nop/foo__bar.xml` |
| `/dump__nop/a.xml` | `dump` 是注册名字空间（自引用边界） | `dump:nop/a.xml` |

**拒绝项**：

- **A. 只做全局 `__` → `:` 替换**：会把文件名中的 `__` 也改掉，产生不存在的源路径。
- **B. 硬编码名字空间表**：与运行时装配脱节；名字空间可由模块、插件或测试装配增删。
- **C. 只按 dump 路径的目录结构猜测**：`getStdPath` 已剥掉层与租户前缀，dump 路径不携带该信息。
- **D. 以文件是否存在判定名字空间**：注册与存在是两件事；缺文件的合法名字空间会被误判为普通路径，探测必须由解析行为而非存在性判定。

### 3.3 层归属：D1

**决策 D1：层归属只从运行时有效路径解析。** 禁止对逻辑路径做 `/_delta/` 前缀推断。

**规则**：

1. 每个条目携带 `sourcePath`（源 VFS 路径）。本设计的 `sourcePath` 恒由 3.2 的逆映射重建，不是写点记录；`dumpPath` 与 `sourcePath` 同时出现，使该来源可辨。
2. 若 `sourcePath` 本身以 `/_delta/` 开头：`layer = ResourceHelper.getDeltaLayerId(sourcePath)`；`getDeltaLayerIds()` 非 `null` 且不包含该层时 `layerKind = inconsistent`，否则 `layerKind = delta`。这是解析显式差量路径，不是推断逻辑路径。
3. 否则若 `sourcePath` 以 `/_tenant/` 开头：`layer = null`，`layerKind = tenant`。
4. 否则若 `sourcePath` 带非 dump 名字空间（如 `classpath:`）：`layer = null`，`layerKind = namespace`。
5. 否则解析有效路径：`IResource effective = vfs.getResource(sourcePath, true)`，其中 `vfs` 由调用方传入（生产入口传全局实例，测试传本地 VFS 夹具）。
   - `effective == null` → `layer = null`，`layerKind = unresolved`；不得回退到从 `sourcePath` 猜测。
   - `effective.getPath()` 以 `/_delta/` 开头 → `layer = getDeltaLayerId(effectivePath)`；若 `getDeltaLayerIds()` 非 `null` 且不包含该层，`layerKind = inconsistent`（保留 `effectivePath` 作为证据）；否则 `layerKind = delta`。
   - `/_tenant/` 开头 → `layerKind = tenant`。
   - 其它存在路径 → `layerKind = base`。
6. 条目必须写出 `effectivePath`（不可解析时为 `null`），使归属结论可独立复核。

**补充裁定（不改 D1 分类）**：

- 规则 2–4 的 `effectivePath` 记为 `sourcePath` 本身：显式差量、租户与名字空间路径已经是具体路径，无需再经 VFS 解析。
- `getDeltaLayerIds()` 在每个清单生成过程中只采样一次，作为该次观测的层身份快照；一次清单内的全部条目使用同一快照，避免生成途中 VFS refresh 造成条目间口径不一致。刷新后必须重新生成清单，不得跨 refresh 缓存该快照。
- 规则 5 的解析抛异常时，按 `unresolved` 处理并保留 `sourcePath`；异常文本不进入清单。

**语义边界**：层归属回答"在清单观测时刻，哪个差量层为 `sourcePath` 提供有效资源（或 `sourcePath` 显式指定了哪一层）"，不回答"合并结果由哪些层共同贡献"。后者继续由 dump 文件内的 LOC 来源注释承担。

**理由**：

1. dump 路径不携带层信息：`getDumpPath` 经 `getStdPath` 剥掉 `/_delta/` 与 `/_tenant/` 前缀后再把 `:` 换成 `__`。从 dump 路径或其逆映射只能得到逻辑路径。
2. `getDeltaLayerId` 是纯前缀解析，非 `/_delta/` 路径一律返回 `null`。直接用在逻辑 `sourcePath` 上会把所有差量来源静默标成 base。
3. `getDeltaLayerIds()` 是运行时层身份来源，按查找优先级返回不可变快照；拿有效路径与它比对能反映自动 `default` 层与 refresh 后的变化，无需重解析配置或反射内部字段。
4. 先解析有效路径还能区分 base / tenant / namespace / unresolved 四种不同事实，避免用一个 `null` 掩盖全部。

**正例/反例（本子系统语境）**：

- **正例（多层命中最高优先级）**：`sourcePath = /nop/main/graphql/schema.graphql`，层 `[app, product]`，`app` 层有该文件 → `effectivePath = /_delta/app/nop/main/graphql/schema.graphql`，`layer = app`，`layerKind = delta`。
- **正例（回落到下一层）**：同上但 `app` 层无文件、`product` 层有 → `effectivePath = /_delta/product/...`，`layer = product`。
- **反例（禁止前缀推断）**：`sourcePath = /nop/a.xml`，`getDeltaLayerId(sourcePath)` 恒为 `null`；不能据此写 `layerKind = base`。若 VFS 解析命中 `/_delta/app/nop/a.xml`，正确答案是 `app`。
- **反例（不可解析不得猜测）**：`sourcePath = /nop/missing.xml`，VFS 返回 `null` → `effectivePath = null`，`layerKind = unresolved`，`layer = null`；不得回退为 base。
- **反例（不一致）**：`sourcePath = /_delta/ghost/a.xml`，`getDeltaLayerIds() = [app]` → `layer = ghost`，`layerKind = inconsistent`，`effectivePath = /_delta/ghost/a.xml`。

**拒绝项**：

- **A. 直接把 `getDeltaLayerId(sourcePath)` 用于逻辑路径**：非 `/_delta/` 一律返回 `null`，会把差量层来源全部误判为 base。
- **B. 读取 `nop.core.vfs.delta-layer-ids` 或 `VfsConfig` 再匹配**：配置不是运行时有效状态（空配置且存在 `/_delta/default` 时会自动补 `default` 层，refresh 可重建），等于制造第二事实源。
- **C. 反射 `DeltaResourceStore.deltaLayerIds` 私有字段**：已有公开 getter，反射无额外信息且破坏封装。
- **D. 从 dump 路径结构推断**：`getStdPath` 已剥层，dump 路径里没有 `/_delta/` 段，无信息可推。
- **E. 只在写点记录资源对象自带的层**：写点路径形态混杂（有效路径、逻辑路径、合成 merged 路径），懒加载写入还可能跨越 VFS refresh；没有一条一致的写点规则。
- **F. 枚举 `/_delta/` 目录（`getChildren`）**：目录存在不等于合并优先级命中，jar/classpath store 下也不完整，代价高。
- **G. 归属"全部贡献层"**：无界且没有机器可读来源（只有 LOC 注释文本），会把清单变成第二个合并溯源器。

### 3.4 生成时机与触发点

**选定项**：应用启动序列末端的低优先级 core initializer（`INITIALIZER_PRIORITY_POST_PROCESS`），经 `META-INF/services/io.nop.core.initialize.ICoreInitializer` 注册。

**真实运行时调用方**：`CoreInitialization` 在每次 Nop 应用启动时执行该 initializer；不需要任何消费者主动调用。它排在 IoC 容器启动与后处理之后，因此启动期产生的 dump（包括不受 `nop.debug` 门控的 GraphQL schema dump）已经落盘。

**行为**：

- 取全局 VFS 的 `dump:` 根；根不存在、不是目录或没有可列条目时直接返回，不创建目录、不写文件；
- 生成成功后原子替换 `manifest.json`；
- 任何环境性异常在 initializer 内捕获并记 WARN，启动流程继续；编程错误（如传入 `null` VFS）由生成器以参数异常拒绝；
- 启动后懒加载产生的 dump 不会自动进入清单，直到显式调用生成器公开入口重新生成。该限制由 3.10 记录。

**拒绝项**：

- **A. 列举 `dump:` 树时惰性生成**：列举是读操作，生成是写操作；把写放进读路径会让只读 dump 根在列举时失败，并让列举结果依赖写入副作用。直接对 `dump:` 根资源调用 `IFile.getChildren()` 的消费者不经过 VFS 级钩子，要覆盖它们必须在 dump 资源对象上做包装，扩大 dump 命名空间行为的改动面。当前没有真实的生产列举方，惰性生成等于把触发点放在无人调用的路径上；每次列举都重写文件还制造自我观察（清单出现在被列举的树里）。
- **C. 仅显式 API**：没有消费者会主动调用，正常调试流程永远看不到清单；启动末端生成是幂等且无 dump 时零副作用的，没有必要把可用性寄托在未来的工具上。

### 3.5 与调试门控的关系

清单是实际 dump 的派生物，不是新门控：

- 不新增 `nop.debug` 判断；
- 不创建 dump 根目录；
- 不产生任何 dump 内容（清单是索引，不是 dump 产物）；
- 只要存在实际 dump 就可被列出，包括不受 `nop.debug` 门控的 GraphQL schema dump；
- 没有 dump 时不写出清单或目录。

清单生成不读取、不改变 `nop.graphql.dump-schema-enabled` 或 workbook 的 dump 开关语义。

**理由**：dump 的门控已经在各写点完成；清单若再读 `nop.debug`，就会漏掉由其它开关产生的真实 dump（GraphQL schema），并引入与写点不一致的第二套门控语义。清单只观测已存在的产物，不创建根目录，因此“没有 dump”时天然无输出。

**拒绝项**：以 `nop.debug` 作为清单生成门控（隐藏真实 dump，制造第二门控）；无 dump 时也创建根目录并写空清单（副作用与误导）；把清单本身当作 dump 内容再递归列出（自我观察）。

### 3.6 并发、原子性与跨进程语义

- **同 JVM 串行化**：生成过程持有进程内静态锁，同一时刻只有一个生成在写；并发调用者依次执行，后执行者观测到更晚的树状态。
- **原子替换**：文件型 dump 根上，清单先写入同目录临时文件（`.manifest.json.tmp` 前缀），再以原子重命名替换目标；不支持原子移动的文件系统退化为同目录替换移动。临时文件在成功或失败后都清理。
- **读者可见性**：读者只会看到完整的旧清单或完整的新清单，不会看到半写 JSON。
- **跨进程**：多个进程共享同一 dump 根时是"最后写者胜"。每个进程写的是自己观测到的完整清单，不做条目级合并；并发生成可能丢失另一进程的条目。这是已记录的非阻塞残余，而不是半写风险。
- **非文件型 dump 根**：没有真实文件可重命名时，退化为对资源直接写文本；该形态不存在跨进程共享，原子性要求由资源实现自身承担。

**理由**：进程内锁消除同 JVM 的并发写；同目录临时文件 + 原子重命名保证任何时刻的可见文件都是完整文档；不引入跨进程锁，是因为清单是派生物，丢条目可以重新生成，而锁文件会留下清理与死锁问题。

**拒绝项**：直接覆盖写（可能留下半写 JSON）；条目级追加/合并（需要跨进程锁，且旧条目无法失效）；跨进程文件锁（遗留锁文件与死锁风险，收益只是避免可重新生成的丢条目）；失败时保留临时文件（污染 dump 树）。

### 3.7 错误处理与跳过项

生成器对"环境失败"不向调用方抛出；编程错误（`null` VFS）立即失败。initializer 额外捕获全部异常并记 WARN。

| 情况 | 行为 |
|---|---|
| dump 根不存在 | 直接返回；不创建目录或文件。 |
| dump 根存在但没有可列条目 | 直接返回；不写空清单。若旧清单仍在，它是过期产物（见 3.10）。 |
| 根不可列举 | 直接返回并记 WARN；不写清单。 |
| 子目录不可列举 | 记 `skipped` 条目 `{dumpPath, children-unreadable}`，继续兄弟节点。 |
| 符号链接（文件或目录） | 不跟随；记 `symbolic-link`。避免环与逃逸 dump 根。 |
| 非普通文件 | 记 `not-regular-file`。 |
| 文件不可读 | 记 `unreadable`。 |
| 节点在遍历中消失 | 记 `not-exists`。 |
| 单节点 stat/解析失败 | 记 `unreadable`，继续其余节点。 |
| 清单写入失败（权限、只读根、磁盘错误） | 捕获并记 WARN；不留下临时文件；启动不失败。 |

跳过原因以稳定标记写入清单，不写异常消息：消息可能含绝对路径、用户名或主机信息。

**理由**：清单是诊断辅助，不是启动依赖；单个坏节点不应让整份清单消失，也不能让应用启动失败。稳定原因标记既能让跳过项可复核，又不会把主机信息写进产物。

**拒绝项**：遇到不可读节点即中止（整份清单缺失）；静默跳过（消费者以为树里没有该文件）；把异常消息或绝对路径写进清单（泄露环境信息且不可复现）；跟随符号链接（可能成环或逃逸 dump 根）。

### 3.8 确定性与幂等

同一 dump 树两次生成的结果字节级一致：

- `entries` 与 `skipped` 均按 `dumpPath` 的字符串自然序排序，遍历顺序不影响结果；
- 键序由固定的有序映射决定；
- 不写时间戳、序号或任何随调用变化的字段，也不写绝对路径或主机信息；
- 文件内容只取决于树状态与 VFS 观测结果，不取决于调用次数。

重复生成不改变条目集合与顺序；树变化后下一次生成反映新状态。清单总是整文件替换，不做增量合并。

**理由**：清单要能被 diff、缓存和独立复核，重复生成必须字节级一致；排序与固定键序消除了文件系统枚举顺序与哈希顺序的影响。

**拒绝项**：写入时间戳或生成序号（每次生成都不同）；依赖遍历顺序或 `HashMap` 键序；增量追加（旧条目无法失效，且与原子替换冲突）。

### 3.9 与 actuator `dumpManifest` / 差量层 getter 的边界

- **actuator**：`dumpManifest` 是 `dump:` 命名空间的只读列举消费者，拥有的是"如何列举并返回端点载荷"的契约，不拥有清单生成契约。本设计只引用该边界，不复制其字段（path/rawPath/name/directory/size/lastModified）。清单文件出现在该端点的列举结果中时，只是树里的一个普通文件。
- **差量层 getter**：`getDeltaLayerIds()` 是层身份的唯一运行时来源。返回 `null` 表示实现不支持报告层信息：D1 的规则 2/5 退化为 `layerKind = delta`（解析出的层 id 保留），不做 `inconsistent` 判定；返回空列表表示支持报告且当前没有差量层，此时任何有效路径上的差量层都判为 `inconsistent`。租户层不出现在该列表中，只以 `layerKind = tenant` 表达。

**理由**：两个相邻契约各有 owner，清单设计只引用它们的边界，避免同一事实出现两个副本；层身份只走公开 getter，不碰 store 内部状态。

**拒绝项**：复制 actuator 端点的字段或把清单塞进端点契约；反射 `DeltaResourceStore` 的私有层字段；把租户层当成差量层计入 `layer`。

### 3.10 失败模式与消费者解释

| 失败模式 | 表现 | 消费者应如何解释 |
|---|---|---|
| stale manifest | 清单生成后 dump 树继续变化（懒加载、运行期 codegen、其它进程写入） | 清单是观测时刻的索引，不是实时状态。以磁盘树为准；需要最新结果时重新生成。 |
| 跨进程覆盖 | 两进程同时生成，后写者覆盖前写者，条目可能缺失 | 条目缺失不等于文件不存在；清单不承载完整性证明。 |
| 不可逆路径 | `__` 歧义导致 `sourcePath` 与真实逻辑路径不同 | 对照 `effectivePath`/`layerKind`；必要时按 `dumpPath` 回到产物与 LOC 注释。 |
| 合成 merged 路径不可解析 | `sourcePath` 在 VFS 中不存在（合成路径、已删除资源、错误歧义） | `layerKind = unresolved` 且 `effectivePath = null`；不是 base，也不是"无层"。 |
| 层信息不支持报告 | VFS 的 getter 返回 `null` | `layerKind = delta` 只表示有效路径上的显式层，不表示该层仍在当前层集合中。 |
| dump 根只读 | 清单写入失败，记 WARN | dump 文件本身仍可读；清单缺失不代表 dump 缺失。 |
| 清单被列举 | `manifest.json` 出现在 dump 树列举结果中 | 它是清单自身，不是 dump 产物；清单条目不包含它。 |

**理由**：这些是派生物固有的时效性边界，必须在消费者解释时显式化，否则会被误读为完整性证明。

**拒绝项**：把清单当实时状态或完整性证明。

### 3.11 模块落点与测试入口

**模块**：`nop-kernel/nop-core`，包 `io.nop.core.resource.store`。

**职责边界**：

- **清单生成器**（公开入口）：拥有 dump 树遍历、条目装配、源路径逆映射、D1 层归属、JSON 序列化与原子替换。以调用方传入的 VFS 为唯一环境输入，不读取全局单例；生产触发点负责传入全局实例。
- **启动 initializer**：只拥有触发时机与失败隔离；不含生成逻辑。
- **不在本设计范围**：`ResourceHelper.getDumpPath` 的映射、`DumpNamespaceHandler` 的命名空间解析、任何 dump 写点的行为都保持不变；生成器只读 dump 树并把清单写回同一根目录。

**测试入口**：`nop-kernel/nop-core` 的 `io.nop.core.resource.store` 测试包中的 TestDumpManifest（JUnit 5）。夹具：

- `InMemoryResourceStore` + `InMemoryTextResource` 构造 base 与 `/_delta/{layer}/...` 资源；
- 经 `VfsConfigLoader.registerDefault(VfsConfig)` 装配本地 `DefaultVirtualFileSystem`（自定义 `IDeltaResourceStoreBuilder` 返回带层列表的 `DeltaResourceStore`），不依赖全局 VFS；
- dump 根指向 `target/` 下每例清理的隔离目录，经 `BaseTestCase.setTestConfig` 设置 `nop.core.resource.store.dump-root-dir` 并在结束后恢复；
- 真实 dump 写入用 `ResourceHelper.getDumpPath(sourcePath)` + dump 资源写出完成；测试不手写清单，也不为清单提供测试专用旁路。
- 聚焦运行命令按模块 artifactId 选择测试类：`ib-run test --class nop-core:TestDumpManifest`。

**理由**：生成逻辑与触发点分离，生成器不依赖全局单例，测试可以对本地 VFS 夹具直接验证；触发点只做失败隔离，便于在不改生成契约的前提下调整时机。

**拒绝项**：把生成放进 actuator 模块（颠倒 owner 与消费者）；新建独立 Maven 模块（nop-core 已拥有 dump 命名空间与 VFS）；在测试中手写清单或提供测试专用旁路（无法证明生产路径）。

## 四、拒绝了什么（跨决策汇总）

除 3.2、3.3、3.4 各自列出的拒绝项外：

- **拒绝 NDJSON/TSV 清单**：单文件 JSON 可整体原子替换，读者不会看到半行；行式追加格式在跨进程下无法保证完整文档。
- **拒绝每个 dump 文件旁边的 sidecar 索引**：产物数量翻倍，且写点分散时无法覆盖既有产物；单根清单只有一个观测点。
- **拒绝在清单中记录文件大小/修改时间**：这些值随环境和写入次数变化，破坏确定性；元数据列举由 actuator 的只读端点承担。
- **拒绝失败即中止生成**：单个不可读节点不应让整份清单缺失；跳过项带原因写入清单。
- **拒绝静默跳过**：所有跳过都进入 `skipped`，不用空方法体或吞异常冒充正常。
- **拒绝在清单里记录绝对路径或异常消息**：泄露主机信息，且不可复现。
- **拒绝把清单当作 dump 的清理/触发机制**：清单只读树、只写自身；不删除、不触发、不门控任何 dump。

## 五、与已有设计的关系

- **actuator 运行时内省设计**：其 `dumpManifest` 端点只读列举 `dump:` 树，是消费者不是 owner；本设计是清单生成契约的唯一事实源，二者不互相复制字段。
- **VFS 差量层 getter**：`IVirtualFileSystem.getDeltaLayerIds()` 是层身份的公开只读来源；本设计不扩展该契约，只消费它并定义 `null`/空列表的降级语义。
- **`docs-for-ai/02-core-guides/debugging-and-diagnostics.md`**：平台使用面的 `_dump` 说明；清单使用面（在哪、字段含义、如何解释 `unresolved`/`inconsistent`）在该处维护，完整契约以本设计为准。
- **`docs-for-ai/04-reference/source-anchors.md`**：`DBG-004` 锚定 dump 命名空间的实现位置；清单生成器同属该调试出口，锚点按需补充。
