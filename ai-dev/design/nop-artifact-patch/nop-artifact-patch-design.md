# nop-artifact-patch 设计

**范围**：`nop-tools` 下的 `nop-artifact-patch` 模块组（core + cli）、`nop-runner` 下的 `nop-cli-core`（透传子命令）、`docs-for-ai` 使用文档
**状态**：active — 已落地（实现见 `nop-tools/nop-artifact-patch`；旧 format 名/`.njp` 只读兼容）
**遵循**：[自完备设计](self-contained-design.md)（核心能力自建，不引入外部大型件作为能力源）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

| 编号 | 结论 |
|---|---|
| D1 | **三层身份**：`entryRaw`（条目未压缩字节摘要）、`containerLogical`（容器内容摘要）、`fileRaw`（整个文件字节摘要）。`containerLogical` 是权威身份，`fileRaw` 是可选精确性约束。 |
| D2 | **逻辑身份是内禀递归 Merkle 摘要**：嵌套 jar 在父容器中按其 `containerLogical` 参与摘要，而不是按嵌套文件字节；同一内容的不同构建（时间戳、压缩、顺序不同）得到同一逻辑身份。是否递归计算身份不受 `--no-recursive`、深度预算或任何选项影响；无法在限额内定性一律拒绝。 |
| D3 | **Patch 是内容寻址的单文件包**（`.nap`，zip 容器）：canonical JSON 清单 + 按 SHA-256 寻址的 blob 存储；清单区分“期望摘要”（`EntryRef`）与“随包携带的载荷 blob”。清单声明 base/target 的整体摘要、每个条目的摘要、以及应用后期待的摘要。 |
| D4 | **文件级操作 + 嵌套子 patch**：`add` / `remove` / `replace` / `nested` / `replace-all`；v1 不做二进制 delta。嵌套 jar 是一等 artifact 节点，Spring Boot 的每个 `BOOT-INF/lib/*.jar` 独立 diff。 |
| D5 | **多 jar 组成 application set**：`baseSet` / `targetSet` 摘要把部署映射（`id`、`path`、`kind`、布局）与内容逻辑摘要一起绑定；默认整组应用，支持 `--base-dir` 解析 Maven 仓库式布局。 |
| D6 | **应用是可恢复事务，不是跨文件原子**：先取目的地锁，再读取/预检 base → 暂存构建 → 逐资源（artifact 与 sidecar）fsync 状态机提交；进程崩溃或断电后 `recover` 收敛到全旧或全新。`--in-place` 必须显式开启。 |
| D7 | **信任锚显式**：`targetSet.digest` 可由带外渠道钉定；patch 只支持 Ed25519 分离签名。签名存在但未提供可验公钥时默认拒绝；无签名且无钉定摘要时，破坏性写入（`--in-place`）被拒绝，非破坏性输出给出显著警告。 |
| D8 | **canonical writer 由本工具拥有**：manifest 优先、确定性顺序、固定时间、UTF-8、无多余 extra/data descriptor。`target.raw` 是本工具**从实际 base 字节重放自身 ops** 得到的输出摘要，不是照抄输入 target 文件摘要。 |
| D9 | **命令行与模块**：独立 `nop-artifact-patch`（picocli，exit 0/1/2/3/4，`--json`）；`nop-cli artifact-patch` 只做 `@Unmatched` 透传。模块为 `nop-tools` 下 `nop-artifact-patch` 聚合目录中的 `nop-artifact-patch-core` + `nop-artifact-patch-cli`。 |
| D10 | **布局策略 SPI**：v1 支持 plain jar、Spring Boot executable jar/war、`jar build` 的展开目录输入；Quarkus uber-jar 按 plain jar；Quarkus fast-jar 目录形态明确不支持。布局的全部字节修改（索引规范化、去签名等）只在 `create` 生成 effective target 时落为普通 ops，`apply` 只执行清单并做只读校验。 |
| D11 | **Nop 语义感知**：按 `_vfs` / `_delta` / `_gen` 分组报告；被 patch 的路径若在本地 delta 层有覆盖则告警。工具不做 Delta 合并，Delta 仍由运行时解析。 |
| D12 | **不可信输入 fail-closed**：重复条目、路径逃逸、超限、未知关键字段、签名/布局冲突一律拒绝并给出稳定错误码，不静默降级。 |
| D13 | **多个 patch 可合并为一个**：`merge` 以实际 base 快照为起点，按给定顺序应用输入 patch 到私有工作区，再由最终字节重新 diff 生成单个规范 patch；支持串行升级链与独立批次并集。不复制 ops 拼接、不保留中间 blob、不继承旧签名。见 §十二。 |
| D14 | **dry-run 是一等契约**：`create`/`apply`/`merge`/`recover` 支持 `--dry-run`，执行完整预检、信任、重建与后置校验，但不在目的地写任何内容（含暂存、锁文件、journal、sidecar、备份）；JSON 固定返回预测结果与空写入集。见 §十一。 |

---

## 二、背景与动机

### 2.1 问题

Nop 应用的交付物是大 jar：Spring Boot 可执行 fat jar 通常包含数百个嵌套依赖 jar，Quarkus uber-jar、nop-cli uber-jar、Maven 本地仓库中的依赖集合也都是多 jar 形态。版本升级时，绝大多数条目并未变化，但现有交付方式只能整体替换：

- 传输与存储成本与 jar 总量成正比，而不是与真实变更成正比；
- 离线/内网/客户现场升级需要搬运完整产物；
- 无法从产物本身回答“这次升级到底改了哪些文件、应用后应该是什么内容”；
- 直接覆盖 jar 没有可恢复的事务语义，失败会留下半升级状态。

### 2.2 使用场景

| 场景 | 形态 | 关键要求 |
|---|---|---|
| 产品版本升级 | Spring Boot 可执行 jar / war | 只带变化 lib 与类；应用后能启动 |
| Maven 仓库同步 | 一组独立 jar | 多 artifact 事务；`.sha256` sidecar 一致 |
| 离线/内网交付 | 任意 jar 集合 | 单文件 patch；可签名；可离线校验 |
| Nop 应用定制交付 | 含 `_vfs` / `_delta` 的 jar | 能识别 Delta 覆盖，不误报“已升级” |
| 构建产物比对 | 两次构建的两个 jar | 逻辑身份相同则视为同内容，不受时间戳影响 |

### 2.3 目标

1. 用**内容身份**而不是构建字节描述 jar：同一内容的不同构建必须得到同一身份。
2. Patch 只携带真实差异，并在应用前后都能独立验证。
3. Spring Boot 嵌套 lib 逐个处理，而不是把 fat jar 当不透明 blob。
4. 应用过程可恢复：任何崩溃都能收敛到全旧或全新，不产生静默半状态。
5. 纯 Java、零外部引擎、无网络、无 IoC/DB 依赖；CLI 与库两种使用方式。
6. 与 Nop 既有工具链一致：`nop-cli` 透传、`--json` 机器契约、Nop Delta 语义感知。

### 2.4 非目标

- 不是包管理器或自动更新器：不做版本解析、不下载、不决定“该升到哪个版本”。
- 不是任意文件的二进制 delta 压缩器：v1 只做 jar 条目级 diff；不做 bsdiff/zstd 类算法。
- 不重签 jar：只对 patch 清单做分离签名；jar 内原有签名是内容的一部分，要么保持一致（默认拒绝破坏），要么在 `create` 时显式剥离为新内容。
- 不是沙箱：只保证路径、限额、摘要与事务，不保证签名者意图。
- 不替代 Spring Boot 的 layertools：不负责镜像分层构建。
- v1 不做 Maven 插件；先以 CLI + core API 交付。

### 2.5 成功判据

1. 一个只升级单个 lib 的 Spring Boot 应用，patch 只包含该 lib 的变化条目与派生索引，应用后 `java -jar` 可启动并响应。
2. 同一内容经重排、重压缩、改时间戳重建后，`containerLogical` 不变；`--stored` 下 `fileRaw` 不变。
3. 恶意语料（路径逃逸、重复条目、zip bomb、超大 manifest、深嵌套）全部在限额内被拒绝，且不写出目标目录。
4. 在提交状态机每个转换点注入进程崩溃后，`recover` 后集合要么全旧要么全新；jar 与 sidecar 不出现不一致（不可写/磁盘耗尽等外部不可恢复故障保留 journal 并退出 3，不在此列）。
5. `nop-cli artifact-patch` 与独立 `nop-artifact-patch` 行为一致，且不会终止宿主进程。

---

## 三、身份模型

### 3.1 三个摘要

| 名称 | 输入 | 用途 | 可复现性 |
|---|---|---|---|
| `entryRaw` | 条目**未压缩内容**字节 | blob 定位、单文件校验、嵌套 jar 的字节身份 | 内容相同则相同 |
| `containerLogical` | 条目的 `(name, kind, logical)` 多重集（去重后排序） | **权威内容身份**；base 匹配、target 校验、集合摘要 | 跨构建/平台/压缩方式可复现 |
| `fileRaw` | 整个 jar 文件的字节 | 快速匹配、精确部署校验、传输完整性 | 仅在相同序列化配置下可复现 |

对普通文件条目，`entryLogical = entryRaw`；对嵌套 jar 条目，`entryRaw` 是嵌套文件字节的摘要，`entryLogical` 是嵌套容器的 `containerLogical`。条目记录必须同时携带两者：

```text
EntryRecord = (path, kind, entryRaw, entryLogical, size, method)
kind       = FILE | NESTED
method     = STORED | DEFLATED
```

`entryRaw` 决定要写入/读取哪份字节，`entryLogical` 决定内容是否相同。二者分离是嵌套容器能够“逻辑相等但字节不同”的前提。

### 3.2 容器逻辑模型 `nop-jar-logical-v1`

逻辑模型描述一个 zip/jar 容器的内容视图，而不是它的物理编码。前置条件是规范化（§3.3）；满足后：

```text
logicalDigest(container):
    h = SHA256("nop-jar-logical-v1" || 0x00)
    for (name, rec) in records sorted by UTF-8(name):
        h.update(u32be(len(UTF8(name))))
        h.update(UTF8(name))
        h.update(rec.kind)              # FILE = 0x01, NESTED = 0x02
        h.update(rec.entryLogical)     # 32 raw bytes
    return h.digest()
```

不进入摘要的物理属性：条目顺序、时间戳、压缩方法/级别、extra 字段、注释、目录条目、data descriptor、local header 布局。这些属性都不改变 jar 的类路径语义。

进入摘要的语义属性：条目名、条目内容（普通文件）或嵌套容器内容（嵌套 jar）、条目是否被识别为嵌套容器。`META-INF/MANIFEST.MF` 是普通条目，其内容参与摘要；但它作为 jar 的“第一条”只是写入约定，不是逻辑身份的一部分。

**正确性论证（在假设下）**：若两个容器满足规范化前置条件、条目集合相同、每个条目的 `entryLogical` 相同，则它们的逻辑模型相同。由于重复条目被拒绝，jar 的类路径语义只取决于“名字 → 内容”的映射；顺序、压缩、时间不影响语义。`JarInputStream` 要求 manifest 第一条，这一行为由 writer 保证，不由身份模型表达。因此 `containerLogical` 是内容身份，而不是行为身份的完整替代；工具对行为敏感的布局另做校验（§五）。

### 3.3 规范化前置条件

| 规则 | 处理 | 理由 |
|---|---|---|
| 条目名是 Unicode 字符串，UTF-8 可往返 | 否则拒绝 `NAP-ENTRY-NAME-INVALID` | 身份要与写入编码一致 |
| 禁止 NUL、前导 `/`、反斜杠、`.`/`..` 段、空段、尾随 `/`（目录条目除外） | 拒绝 `NAP-ENTRY-PATH-UNSAFE` | 防路径逃逸；统一 `/` |
| 重复条目名 | **拒绝** `NAP-ENTRY-DUPLICATE` | 重复条目使“名字 → 内容”不成立，ZipInputStream/JarFile 行为不同 |
| 目录条目 | 逻辑模型忽略；splice 写入时保留 | 目录条目无内容语义 |
| 条目长度、条目数、总解压量、压缩比 | 受 §8.4 限额约束 | 防炸弹 |
| 嵌套识别 | 内容判定：解压内容以 ZIP 本地文件头魔数（`PK\x03\x04`）或空归档目录（`PK\x05\x06`）开头，且中央目录可解析 → `NESTED`（不看扩展名，覆盖 zip-in-zip、`.jar`/`.war`/`.zip`/`.ear` 及改名条目）；名字以归档后缀（`.jar`/`.war`/`.zip`/`.ear`/`.jmod`，大小写敏感）结尾但魔数不符或解析失败 → 拒绝 `NAP-NESTED-INVALID`；其余 → `FILE` | 只由内容决定，不看目录、选项或预算；模型版本见 §3.7 与 §4.6（v1 旧模型仅按 `.jar`/`.war` 名称判定） |
| 嵌套容器无法解析/超预算 | 拒绝 `NAP-NESTED-INVALID` / `NAP-LIMIT-DEPTH` | 身份必须是完整递归的结果；不静默降级为普通文件 |

### 3.4 嵌套条目的双摘要

```text
nested entry "BOOT-INF/lib/foo.jar":
    entryRaw     = SHA256(嵌套 jar 文件字节)
    entryLogical = logicalDigest(嵌套 jar 的内容视图)
```

- 递归 patch 用 `entryLogical` 判断“是否需要改”，用子 artifact 的 ops 产生新字节。
- `--no-recursive` 只影响 diff 策略（对嵌套条目倾向整包 replace），**不改变**该条目的 `kind` 与 `entryLogical` 计算。
- 未变化的嵌套 jar **原字节复制**：不重建、不重新压缩，保留其签名与内部时间戳。
- 变化的嵌套 jar 由子 patch 重建；父条目拿到新的 `entryRaw`（由 writer 计算）和新的 `entryLogical`（必须等于子 artifact 的 `targetLogical`）。

### 3.5 base 匹配与 target 校验

```text
matchBase(actual, mode):
    if mode == EXACT and actual.fileRaw != base.raw:   return BASE_REBUILT_REJECTED
    if actual.logical == base.logical:                 return EXACT or REBUILT
    return MISMATCH

verifyTarget(actual, mode):
    if actual.logical != target.logical:               return FAIL
    if mode == EXACT:
        if writerProfile != current:                   return FAIL(UNVERIFIABLE)
        if actual.fileRaw != target.raw:               return FAIL
    else if actual.fileRaw != target.raw:
        return WARN
    return OK
```

- base 默认接受“逻辑相同、字节不同”的 jar（`REBUILT`），因为真实交付物经常被重新打包；只有 `--verify=exact` 要求 base 字节与声明一致。
- **`target.raw` 的定义**：`create` 用 `writerProfile` 对应的确定性构造器，在实际 base 字节的副本上重放该 patch 的全部 ops，所得到输出文件的 `fileRaw`。它不是输入 target 文件的摘要。`target.logical` 取自 effective target。若输入 target 原始文件与原样重放字节不同，只作报告。
- 因此精确性契约是函数式：`(actual base fileRaw, writerProfile, ops) → target fileRaw`。`--verify=exact` 先要求实际 base 的 `fileRaw == base.raw`，再要求重放输出 `fileRaw == target.raw`；任一条件不成立都 fail-closed（`NAP-BASE-REBUILT` / `NAP-TARGET-RAW-MISMATCH`），不降级为逻辑校验。`writerProfile` 未知或不同直接 `NAP-WRITER-UNVERIFIABLE`（退出 4）。
- 默认逻辑模式下，`target.raw` 不相等只告警；`MISMATCH` 的诊断输出条目级差异摘要（新增/删除/变化的路径数与示例），而不是只报两个哈希。

### 3.6 为什么不能只用整体 SHA

单一 `fileRaw` 作为身份在真实工程中不可用：Maven 重新打包会改变时间戳与条目顺序，不同 JDK 的 deflate 输出可能不同，Spring Boot repackage 会重写 manifest 与嵌套 jar。结果是“内容完全相同的两个 jar，整体 SHA 不同”，patch 无法匹配 base，也无法声明可复现的 target。

反过来只用 `containerLogical` 也不够：它不能发现“内容相同但序列化被篡改/损坏”的情况，也不能满足需要逐字节一致的部署校验。因此保留 `fileRaw` 作为快速路径与可选精确性约束，而不是权威身份。

### 3.7 全应用递归模型与容器种类

部署对象统一为**递归容器树**：节点种类 `dir`（文件系统目录）、`jar`（任意 ZIP 归档：jar/war/zip/ear 以及嵌套 zip）、`file`（叶子文件）。递归无例外：

- **目录节点**的子项是文件或归档；**归档节点**的条目是文件或嵌套归档（zip-in-zip）；嵌套归档的子项同样递归。嵌套识别按 §3.3 的内容判定，与名字/后缀无关（`.zip` 里有 `.zip` 里有 `.jar` 同样成立）。
- 递归身份扫描对任何 diff 策略（`--no-recursive`）、成本预算或深度预算都不降级；深度超过 `Limits.MAX_DEPTH` 一律拒绝 `NAP-LIMIT-DEPTH`，嵌套内容损坏拒绝 `NAP-NESTED-INVALID`。深度计数从外层 artifact 起每进入一层嵌套归档/目录 +1；没有“到某一层就悄悄当普通文件”的回落。

**目录容器身份**（`kind: dir`）：

```text
dirLogical = SHA256("nop-jar-dir-v1" || 0x00 ||
    for (path, kind, logical) sorted by UTF-8(path) over全部文件与嵌套归档:
        u32be(len(UTF8(path))) || UTF8(path) || kindByte || logical(32))

dirRaw = SHA256("nop-jar-dir-raw-v1" || 0x00 ||
    for (path, entryRaw) sorted by UTF-8(path) over全部文件与嵌套归档:
        u32be(len(UTF8(path))) || UTF8(path) || entryRaw(32))
```

- 目录条目仅指直接或间接包含的**文件**与**嵌套归档**（相对路径、`/` 分隔）；目录自身、空目录、时间戳、权限位、属主不进入身份。
- 嵌套归档条目的 `kind = NESTED`、`entryLogical = containerLogical`、`entryRaw = sha256(文件字节)`；普通文件 `kind = FILE`、`entryLogical = entryRaw = sha256(文件字节)`。
- 目录的 `fileRaw` 即 `dirRaw`（exact 模式用），逻辑身份即 `dirLogical`。目录没有“压缩方法”。

**顶层对象与更新范围**（清单记录什么）：

| 形态 | 顶层 artifact | 身份覆盖范围 | 清单记录 |
|---|---|---|---|
| 单个归档（jar/war/zip） | 一个 `kind: jar` 根 | `containerLogical` 递归覆盖全部条目（含嵌套归档的内部内容） | 只列**变化**条目的 ops 与**变化**的嵌套子 artifact；未变化条目不建节点，由根摘要绑定 |
| 目录部署（解包应用，`--base-tree/--target-tree`） | 一个 `kind: dir` 根 | `dirLogical` 递归覆盖目录内**每一个文件**与嵌套归档 | 只列变化路径的 ops（add/remove/replace/nested）与变化的嵌套子 artifact；未列出的文件由根的 base/target 摘要绑定不变 |
| 应用集合（Maven 仓库布局，`--base-dir/--target-dir`） | 多个顶层 artifact | `baseSet/targetSet.digest` 覆盖每个顶层对象的 `(id, path, kind, layout, logical)` | 每个顶层对象一条记录；其内部变化按自身（归档/目录）规则展开 |

因此：

- “jar 整体一个签名”成立：一个归档的 `base.logical`/`target.logical` 是对全部内部条目递归计算的 Merkle 根，未变化的内部文件无需逐个写进清单；只要任何未列出的条目变了，base 匹配或 target 后置校验必然失败。
- “dir 逐个文件统计锁定范围”成立：目录根摘要是对每个文件/嵌套归档的 Merkle 根，任何未列出的文件变化都会使实际目录的 `dirLogical` 与声明的 base/target 不相等而被拒绝；清单只承载差异，不承载全量清单。
- 顶层 `targetSet.digest` 始终绑定部署映射（`path`）与目标摘要，不因形态而改变。

**目录上的 ops** 与归档同语义：`path` 相对目录根（`/` 分隔）；`add`/`replace`（载荷为文件字节 blob，`target.raw == target.logical`）、`remove`（删除文件或整个嵌套归档；不按目录前缀删除，空目录不进入身份、apply 可清理）、`nested`（目录中的归档子项由子 artifact 递归重建，`method` 对目录层无意义但子归档内部遵守其自身布局）；`replace-all` 不允许作用于 `dir` artifact（目录不整体用一个 blob 替换，但顶层单个归档 artifact 仍可使用）。目录输入的每次应用都先写暂存树/暂存文件再原子切换（§7）。

---

## 四、Patch 包格式

### 4.1 容器布局

`.nap` 是一个 zip（必要时 Zip64），只允许以下条目：

```text
META-INF/patch-manifest.json      # 必须存在，canonical JSON，STORED
META-INF/patch-signature.json     # 可选，分离签名信封，STORED
blobs/<aa>/<sha256>               # 内容寻址 blob；aa = sha256 前两位十六进制
```

规则：

- 不允许目录条目、其他路径、重复条目名；读取时枚举 central directory 并拒绝重名。
- blob 路径由摘要派生，不受 manifest 控制；任何 `<sha256>` 必须是小写 64 位十六进制。
- manifest 与 signature 使用 STORED；blob 使用 DEFLATED（level 6）以控制 patch 体积。patch 文件的 `fileRaw` 不是身份契约的一部分；契约是 manifest 的 canonical 字节与其中声明的摘要。
- zip 条目时间固定为 `1980-02-01T00:00:00Z`，条目顺序固定（manifest、signature、blob 按路径排序），使相同 manifest/blob 集合的 patch 尽可能字节稳定。

### 4.2 Canonical JSON

manifest 的字节表示是签名与摘要的输入，必须唯一：

1. UTF-8，无 BOM，无注释，无尾随数据。
2. 对象键按 UTF-8 字节序升序；数组顺序由 schema 定义。
3. 紧凑输出：`:` 与 `,` 后无空格，无换行（或统一单个 `\n` 结尾；本设计固定无结尾换行）。
4. 只允许 JSON 的 `object/array/string/integer/boolean/null`；**不允许浮点数/指数**；整数范围为 signed 64-bit（`-2^63` 到 `2^63-1`），超出拒绝。
5. 字符串必须是合法 Unicode 标量值序列（拒绝未配对代理项）；不做 NFC/NFKC 规范化，名字按原始码点的 UTF-8 字节比较。控制字符按 JSON 最短转义（`\" \\ \b \f \n \r \t`，其余 U+0000–U+001F 用 `\u00XX` 小写 hex）；非 ASCII 直接输出 UTF-8（不转 `\u`）。
6. 读取时拒绝重复键、超深（>64）、超大（>32 MiB）、尾随内容、非法 UTF-8、非整数数字；未知字段按 §4.6 处理：仅 manifest 根对象允许 `x-` 前缀字段，其余任何未知字段拒绝。

使用 JSON 而不是 Nop XDSL 的理由：XDSL 的 `x:extends` 会引入外部模型，`x:gen-extends` 会在编译期执行 XPL（[xdef-and-xdsl.md:9-14](../../../docs-for-ai/02-core-guides/xdef-and-xdsl.md)）。patch 是不可信输入，线格式不能带继承/执行语义。JSON 同时满足字节可规范化、跨语言可读、流式解析。

### 4.3 Manifest

字段（所有字段必填，除非标注 optional；完整机器可读约束见同目录 `nop-artifact-patch-manifest.schema.json`（v1）与 `nop-artifact-patch-manifest-v2.schema.json`（v2））：

| 字段 | 类型 | 语义 |
|---|---|---|
| `format` | string | 固定 `"nop-artifact-patch"` |
| `formatVersion` | int | 当前写出 `2`；读取端接受 `1` 与 `2`，拒绝其他 |
| `digestAlgorithm` | string | 固定 `"sha256"` |
| `logicalModel` | string | 写出 `"nop-jar-logical-v1"`；读取端接受 `"nop-jar-logical-v1"` 与 `"nop-jar-logical-v2"`（§3.7），其他拒绝 |
| `writerProfile` | string | 生成 target.raw 时使用的 writer 配置；`--verify=exact` 要求与当前一致 |
| `baseSet` | object | `{count:int, digest:hex}`，base 集合摘要 |
| `targetSet` | object | `{count:int, digest:hex}`，target 集合摘要 |
| `artifacts` | array | artifact 树，按 `id` 排序；详见下表 |
| `blobs` | object | `{sha256: size}`，按 key 排序；只列**随包携带的载荷字节**（见下）。key 为小写 64 位 hex，`size` 为非负整数。不得有孤儿 |
| `x-*` | any | 根对象扩展字段；读取端忽略，不参与任何语义。仅 manifest 根允许 |

Artifact：

| 字段 | 类型 | 语义 |
|---|---|---|
| `id` | string | 稳定标识；根为 `root`，嵌套约定 `parent!/entryPath`；**从不被解析**，父子关系由 `parent`/`entryPath` 表达 |
| `path` | string | 相对 base/target 根的路径；根 artifact 可为显式文件名 |
| `kind` | string | 容器种类：`"jar"`（ZIP 归档，含 war/zip/ear）或 `"dir"`（解包目录，仅 v2）；v1 只允许 `"jar"` |
| `baseLayout` | string\|null | 父级 side 的布局；`base` 为 null 时为 null |
| `targetLayout` | string | 结果布局：`plain` / `spring-boot-jar` / `spring-boot-war` / `unknown`；必须与实际检测结果一致 |
| `parent` | string\|null | 父 artifact id；根为 null |
| `entryPath` | string\|null | 在父容器中的条目路径；根为 null |
| `base` | EntryRef\|null | `EntryRef = {"raw":hex64,"logical":hex64}`；新 artifact 为 null。这是声明的期望摘要，不要求 blob 在包内 |
| `target` | EntryRef | 同上；`raw` 为重放输出摘要，必需 |
| `ops` | array | 相对 base 的操作列表；按 `path` 排序（`replace-all` 无 path）；`replace-all` 必须独占。无变化时为空数组 |

`EntryRef` 对所有条目：`raw = SHA-256(条目未压缩字节)`；`logical = raw`（`FILE`）或子容器的 `containerLogical`（`NESTED`）。`blobs` 与 `EntryRef` 是两类不同概念：只有真正携带目标载荷的操作才把 `target.raw` 列进 `blobs`。

Operation（按 `op` 判别；除 `replace-all` 外 `path` 必填）：

| `op` | 必填字段 | 语义 |
|---|---|---|
| `add` | `path`, `target` | base 中不存在；只允许 `FILE`（`target.raw == target.logical`）；载荷 blob `target.raw` 必须随包 |
| `remove` | `path`, `base` | target 中不存在；不携带 blob |
| `replace` | `path`, `base`, `target` | 整条目替换（普通文件或整个嵌套 jar）；载荷 blob `target.raw` 必须随包 |
| `nested` | `path`, `base`(nullable), `target`, `artifact`, `stored`(bool) | 条目是/变为嵌套容器，字节由子 artifact 重建；不携带整包 blob（`target.raw` 不要求在 `blobs`）。`base:null` 表示新增嵌套容器 |
| `replace-all` | `target` | 整个 artifact 用载荷 blob `target.raw` 替换；必须独占 `ops`，不要求 `path` |

仅 `add`、`replace`、`replace-all` 三类操作的 `target.raw` 必须出现在 `blobs` 中并且被至少一个此类操作引用；`remove`、`nested`、artifact 级 `base`/`target` 的摘要只是期望值，不在 `blobs` 中。

**`formatVersion: 2` 的增量**（读取端接受 1 与 2，写出恒为 2；v1 语义与 schema 保持不变）：

- artifact `kind` 允许 `"dir"`；目录节点的 `base`/`target` 按 §3.7 使用 `dirLogical`/`dirRaw`，`baseLayout`/`targetLayout` 取 `plain`。
- `add`/`replace`/`nested` 增加 `method` 字段：`"STORED" | "DEFLATED"`，表示写入后该条目在父容器中的压缩方法；`nested` 的 `stored` 布尔字段由 `method == "STORED"` 取代。读取 v1 包时缺省按 v1 规则推导（`nested` 用 `stored`，`add` 为 `DEFLATED`，`replace` 保留 base 方法）。
- 默认 `logicalModel` 为 `nop-jar-logical-v2`：嵌套识别按 §3.3 内容判定、支持目录 Merkle（§3.7）；`nop-jar-logical-v1` 只用于纯归档且按扩展名判定的旧包。模型标识随 §4.6 独立演进。
- v2 schema 见同目录 `nop-artifact-patch-manifest-v2.schema.json`；v1 schema 见 `nop-artifact-patch-manifest.schema.json`。

示例（canonical 键序；哈希用重复字符占位，真实值必须是 64 位小写 hex）：

```json
{
  "artifacts": [
    {
      "base": {"logical": "aaaa000000000000000000000000000000000000000000000000000000000001", "raw": "bbbb000000000000000000000000000000000000000000000000000000000001"},
      "baseLayout": "spring-boot-jar",
      "entryPath": null,
      "id": "root",
      "kind": "jar",
      "ops": [
        {
          "base": {"logical": "cccc000000000000000000000000000000000000000000000000000000000001", "raw": "cccc000000000000000000000000000000000000000000000000000000000001"},
          "op": "replace",
          "path": "BOOT-INF/classes/com/example/App.class",
          "target": {"logical": "dddd000000000000000000000000000000000000000000000000000000000001", "raw": "dddd000000000000000000000000000000000000000000000000000000000001"}
        },
        {
          "artifact": "root!/BOOT-INF/lib/foo-1.1.0.jar",
          "base": {"logical": "eeee000000000000000000000000000000000000000000000000000000000001", "raw": "ffff000000000000000000000000000000000000000000000000000000000001"},
          "op": "nested",
          "path": "BOOT-INF/lib/foo-1.1.0.jar",
          "stored": true,
          "target": {"logical": "1111000000000000000000000000000000000000000000000000000000000001", "raw": "2222000000000000000000000000000000000000000000000000000000000001"}
        }
      ],
      "parent": null,
      "path": "app.jar",
      "target": {"logical": "3333000000000000000000000000000000000000000000000000000000000001", "raw": "4444000000000000000000000000000000000000000000000000000000000001"},
      "targetLayout": "spring-boot-jar"
    },
    {
      "base": {"logical": "eeee000000000000000000000000000000000000000000000000000000000001", "raw": "ffff000000000000000000000000000000000000000000000000000000000001"},
      "baseLayout": "plain",
      "entryPath": "BOOT-INF/lib/foo-1.1.0.jar",
      "id": "root!/BOOT-INF/lib/foo-1.1.0.jar",
      "kind": "jar",
      "ops": [
        {
          "base": {"logical": "5555000000000000000000000000000000000000000000000000000000000001", "raw": "5555000000000000000000000000000000000000000000000000000000000001"},
          "op": "replace",
          "path": "com/example/Foo.class",
          "target": {"logical": "6666000000000000000000000000000000000000000000000000000000000001", "raw": "6666000000000000000000000000000000000000000000000000000000000001"}
        }
      ],
      "parent": "root",
      "path": "BOOT-INF/lib/foo-1.1.0.jar",
      "target": {"logical": "1111000000000000000000000000000000000000000000000000000000000001", "raw": "2222000000000000000000000000000000000000000000000000000000000001"},
      "targetLayout": "plain"
    }
  ],
  "baseSet": {"count": 1, "digest": "7777000000000000000000000000000000000000000000000000000000000001"},
  "blobs": {
    "6666000000000000000000000000000000000000000000000000000000000001": 4321,
    "dddd000000000000000000000000000000000000000000000000000000000001": 1234
  },
  "digestAlgorithm": "sha256",
  "format": "nop-artifact-patch",
  "formatVersion": 1,
  "logicalModel": "nop-jar-logical-v1",
  "targetSet": {"count": 1, "digest": "8888000000000000000000000000000000000000000000000000000000000001"},
  "writerProfile": "nop-jar-splice-v1"
}
```

不变量（读取时全部校验）：

1. artifact id 唯一；`parent` 构成树、无环；只有顶层 artifact（`parent:null`）计入集合，其 `entryPath:null`；**所有顶层 artifact（含无变化 `ops:[]` 者）都在 `artifacts` 中列出**。非根 artifact **只在其条目被父级 `nested` op 修改/新建时列出**：未变化的嵌套 jar 原字节复制，不产生子 artifact 节点，也不得列为孤儿；每个列出的非根 artifact 必须恰好被一个 `nested` op 引用且其 `entryPath` 非空。
2. 同一 artifact 内 op 的 `path` 唯一；`replace-all` 非空时独占 `ops`。父 artifact 的每个 `nested` op 恰好引用一个子 artifact；子 artifact 必须满足 `parent = 父.id`、`entryPath = op.path`、`base = op.base`、`target = op.target`、`baseLayout`/`targetLayout` 与内容检测一致；无未被引用的非根 artifact。**顶层 `path` 规范化后必须唯一**；在大小写不敏感的目标文件系统上还必须无大小写折叠冲突（检测到冲突即拒绝 `NAP-PATH-COLLISION`，不依赖具体提交顺序碰运气）。另外顶层 `path` 首段不得为保留控制目录 `.nop-artifact-patch`（`NAP-PATH-RESERVED`），且任一层顶层 `path` 不得等于另一顶层 artifact 路径加受管 sidecar 后缀 `.sha256`/`.sha1`/`.md5`（精确或目标 FS 折叠后相等均拒绝 `NAP-PATH-OWNERSHIP-CONFLICT`）。
3. 被某个 op 删除或替换的条目不能仍被另一个 child artifact 引用修改；`remove`/`replace` 只能作用于叶子条目（嵌套容器整体删除/替换时其子节点不复存在）。`nested` 只能对 `NESTED` 条目使用。
4. blob 引用规则：恰有 `add`/`replace`/`replace-all` 的 `target.raw` 必须作为 key 存在于 `blobs`；不存在其他必需 blob。`blobs` 中每个 key 至少被一个这类 op 引用；`size` 与实际解压载荷长度一致并重算摘要。
5. 所有 hex 必须为小写 64 位；`add.target.raw == add.target.logical`；`replace`/`nested` 的目标若为嵌套容器则应满足 `target.logical` 为子 artifact 递归摘要；`baseSet`/`targetSet` 可由顶层 artifact 列表重算一致。
6. `base:null` 只允许顶层新增 artifact（其 `ops` 非空、通常为新增全部条目或 `replace-all`）或 `nested` 的新增子 artifact；v1 不支持删除整个顶层 artifact（`target` 不可为 null）。
7. **空 ops 与无变化严格等价**：`ops` 为空当且仅当 `base != null`、`base == target`（`raw` 与 `logical` 都相等）、`baseLayout == targetLayout`。`ops` 非空时必须有 `base == null` 或 `base != target`。任何声明了 target 变更却给空 ops、或空 ops 却写不同 target 的清单都是非法输入，schema/解析器/apply/merge 一律拒绝，不得当作“未触及”跳过。

### 4.4 集合摘要

```text
setDigest(side) =
    SHA256("nop-jar-set-v1" || 0x00 ||
           for each top-level artifact that exists on `side`
               (base side: base != null; target side: parent == null)
               sorted by UTF-8(id):
               u32be(len(UTF8(id))) || UTF8(id) ||
               u32be(len(UTF8(path))) || UTF8(path) ||
               u32be(len(kind))     || kind      ||
               u32be(len(UTF8(layout))) || UTF8(layout) ||
               side.logical)                     # 32 raw bytes
```

`baseSet` 只统计 base 侧存在的顶层 artifact（`base != null`，不含新增 artifact），`targetSet` 统计 target 侧全部顶层 artifact（含新增）。`baseSet.count` 可为 0（空 base 目录新增 patch），`targetSet.count >= 1`。两侧对应字段分别取 base 侧的 `baseLayout` 与 target 侧的 `targetLayout`；`setDigest` 的输入字节数计数也随之只包含该 side 存在的 artifact。因此：

- 只钉定 `targetSet.digest` 就足以约束最终内容与部署映射（ops 必须产生该内容与指定 `path`）；
- `baseSet.digest` 防止把 patch 应用到错误版本；
- `id` 是逻辑标识（根为 `root`，嵌套约定 `parent!/entryPath`）；`path` 是根目录内规范化的相对部署路径（`/` 分隔、无 `..`、无盘符、无前导 `/`、无 NUL、无反斜杠），大小写敏感。`path` 不能 relocate：同一内容改挂到另一相对路径必须重新生成 patch，因此 `targetSet.digest` 同时钉住内容与落点。大小写不敏感文件系统上落地时另做大小写冲突拒绝。
- `layout` 取该 side 的 `baseLayout` 或 `targetLayout`，由实际容器检测，不信任清单声明；`setDigest` 因此绑定影响校验/落盘决策的布局。嵌套子 artifact 的部署位置由根容器条目名与递归逻辑摘要传递绑定，不单独计入顶层集合。

### 4.5 Blob 存储

- blob 以最长 1 GiB 的分块流式计算 SHA-256，落盘前校验；按 `blobs/<aa>/<sha>` 读取。
- 同一 blob 可被多个 op / 多个 artifact 引用，天然去重。
- 读取时校验 `size` 与实际解压长度、摘要；不信任 zip header 声明的大小（使用计数流，见 §8.4）。
- 允许空 blob（`sha256("")`），用于 0 字节条目。

### 4.6 版本演进

- `formatVersion` 是整数主版本；读取端接受 `1` 与 `2`（2 的增量见 §4.3），拒绝 `>2` 或 `<1`。任何语义变化（字段含义、op 语义、摘要输入）必须递增。读取端接受 `format: "nop-artifact-patch"` 与旧名 `format: "nop-jar-patch"`（只读兼容，不再写出；集合外名字拒绝）。当前写出口径：`formatVersion: 2` + `format: "nop-artifact-patch"` + add/replace/nested op 带 `method` 枚举落盘（v1 `stored` 标志只读、不再写出）。
- 兼容的附加信息只能放在 manifest 根对象的 `x-` 字段；其他任何位置的未知字段一律拒绝（不是忽略）。schema 使用判别联合并关闭未知属性。
- `logicalModel` 与 `formatVersion` 分离：规范化算法变化递增 `logicalModel`，所有摘要随之失效。
- `writerProfile` 与格式分离：writer 的排序/压缩/元数据策略变化递增 profile；`--verify=exact` 只在 profile 相同且当前实现提供该确定性 profile 时成立。
- 机器可读 schema 为同目录 `nop-artifact-patch-manifest.schema.json`（v1）与 `nop-artifact-patch-manifest-v2.schema.json`（v2）（JSON Schema 2020-12）；每个字段/op 的必填、禁止、整数范围与编码限制以对应 schema 和本节不变量共同为准。任何实现必须运行共享的合法/非法 fixture 套件，不能各自解释线格式。

### 4.7 确定性

对相同的 base/target 与选项：

1. 顶层 artifact 按 `id` 排序后深度优先列出子 artifact（同一父下按 `id`），op 按 `path` 排序，`blobs` 按 key 排序；
2. manifest 不含时间戳、随机数、绝对路径、用户名、主机名；
3. 相同内容只产生一个 blob；
4. 生成后立即做一次完整 dry-run apply，要求所有 target 摘要成立。

因此 `manifestDigest`（canonical manifest 字节的 SHA-256）可重复；patch 文件的 `fileRaw` 只承诺“尽量稳定”，不进入契约。`target.raw` 由同一个确定性重放器计算，避免“输入摘要”与“自产输出摘要”混用。

### 4.8 与用户初始设想的对应

| 初始设想 | 本设计的承载 |
|---|---|
| 每个 jar 有一个整体 sha | `fileRaw`（精确）+ `containerLogical`（权威）；集合级 `baseSet.digest` / `targetSet.digest` |
| 比较两个 jar diff 出少量差异文件 | 条目级 diff；嵌套 jar 递归；blob 去重 |
| 多个 jar 的 diff 打包成一个 patch | `artifacts` 树 + 单一 `.nap` 容器 |
| 说明原始对应的 sha | `baseSet.digest`、`artifact.base.logical/raw`、每个 op 的 `base` |
| 每个文件的 sha | 每个 op 的 `base` / `target`（普通条目 raw==logical；嵌套条目分离） |
| 应用到 jar 包后期待的 sha | `targetSet.digest` + `artifact.target.logical`；`target.raw`（重放输出摘要）在 exact 模式下额外校验 |
| 多个 patch 可合并为一个 | `merge` 要求实际 base，按序应用、冲突拒绝、最终字节重 diff，生成新 manifest 与签名状态（§十二） |
| dry-run 检查 | `create/apply/merge/recover --dry-run` 全量校验并在目的地之外仿真，零目的地写入（§十一） |

---

## 五、Jar 语义与布局策略

### 5.1 通用 jar 规则

| 主题 | 规则 |
|---|---|
| Zip64 | 读写都支持；条目数、大小用 long；限额内。 |
| Manifest | 若存在，writer 必须第一条；`jar build` 在 Spring Boot/WAR 布局下生成必要 manifest。 |
| 重复条目 | 读取即拒绝。 |
| 目录条目 | 逻辑忽略；splice 保留 base 中的目录条目；canonical writer 默认不生成。 |
| 名称编码 | 写入 UTF-8 并置 UTF-8 flag；读取无法往返的名字拒绝。 |
| 多版本 jar | `META-INF/versions/N/**` 是普通条目；替换某类时若存在未同时修改的版本变体，默认警告，`--strict-layout` 失败。 |
| 签名 | 见 §5.6。 |
| `META-INF/INDEX.LIST` | 校验引用的 jar/包是否存在；默认警告，`create --fix-derived` 可删除/重建 effective target 中的该条目。 |
| `Class-Path` | manifest 中的相对 URL：若指向集合内被删除/改名的文件，默认失败；外部路径只告警。 |
| `Bundle-ClassPath` | OSGi：每个非 `.` 条目必须存在；嵌套 jar 按普通嵌套处理；默认校验，完整 OSGi 语义不在 v1。 |
| 压缩方法 | 方法属于物理属性（不进入逻辑身份），但布局约束使其影响可运行性：未变化条目保留原方法；变化/新增条目的目标方法由清单 `method` 字段声明并由 writer 复现；Spring Boot lib 根下嵌套归档在所有 op 形态（add/replace/nested）下强制 `STORED`；`jar build --stored` 全局 STORED。完整规则见 §5.8。 |
| 时间戳 | canonical：固定 `1980-02-01T00:00:00Z`；splice：未变化条目保留原时间，变化条目沿用原路径时间（新路径用固定时间）。 |
| 注释/extra | canonical 不写；splice 可丢弃不承载语义的 extra；不写 data descriptor。 |

### 5.2 Spring Boot 可执行 jar

结构（以 manifest 属性为准，不硬编码版本）：

```text
app.jar
├── META-INF/MANIFEST.MF
├── org/springframework/boot/loader/...
└── BOOT-INF/
    ├── classes/...
    ├── lib/*.jar              # 嵌套依赖，STORED
    ├── classpath.idx          # 有序的嵌套 jar 名单（只列 jar，不列 classes 根）
    └── layers.idx             # 有序层 → 显式文件/目录清单
```

**检测**：读取 manifest 的 `Spring-Boot-Classes` / `Spring-Boot-Lib`（去尾斜杠）作为 classes/lib 根。`classpath.idx` 位置由 `Spring-Boot-Classpath-Index` 显式指定时以属性为准；**缺省始终为 `BOOT-INF/classpath.idx`**（jar 与 war 都是此固定位置，不按 lib 根推导）。`layers.idx` 只属于可执行 jar：位置由 `Spring-Boot-Layers-Index` 显式指定时以属性为准，缺省为 `BOOT-INF/layers.idx`。classes/lib 属性缺失时按官方可执行 jar 规范回退到 `BOOT-INF/classes/`、`BOOT-INF/lib/`。`Main-Class` 的具体 loader 类名不作判据（不同 Boot 版本不同）。`Spring-Boot-Version` 只用于报告。格式依据 Spring Boot 官方规范 [Nested JARs / Index Files](https://docs.spring.io/spring-boot/specification/executable-jar/nested-jars.html) 与 [Efficient Container Images](https://docs.spring.io/spring-boot/3.5/reference/packaging/container-images/efficient-images.html)。

**不变量**：

1. lib 根下的每个 `*.jar` 是一个嵌套 artifact。
2. 这些嵌套归档在**外层**容器中必须 `STORED`，且本地头写入 size/CRC、无 data descriptor。该约束覆盖全部 op 形态：未变化条目原样保留方法；`replace` 按目标方法（lib 根下强制 STORED）；`nested` 的子归档以 STORED 写入；**`add`（如版本升级新增 `foo-2.0.jar`）同样必须 STORED**，不能沿用普通新增条目的默认 DEFLATED。Spring Boot loader 不接受 DEFLATED 的 lib jar；create 对目标校验、apply 对重建后的外层容器执行同样的只读 `validate`，违反即 `NAP-LAYOUT-INVALID` 退出 4（见 §5.8、§7.9）。
3. `classpath.idx`（若存在）是**有序的 jar 名列表**，每项为 lib 根下 jar 的相对路径，各一次；**不包含** `BOOT-INF/classes/` 或任何目录项。行的规范格式为 `- "path/name.jar"`（`-` + 空格 + 双引号字符串）。lib 版本升级是“旧 jar 删除 + 新 jar 新增”，索引必须保持有序且无失效项。
4. `layers.idx`（若存在）是按镜像层顺序排列的层清单，每层显式列出文件或目录（目录以 `/` 结尾，覆盖其下全部文件）；层顺序决定镜像层顺序。新增/删除一个未被目录项覆盖的 lib 必须同步更新其所在层；不能假定目录前缀模式会自动覆盖。
5. manifest 的 `Spring-Boot-Classes`、`Spring-Boot-Lib`、`Spring-Boot-Classpath-Index`、`Spring-Boot-Layers-Index` 指向真实条目。
6. `Start-Class` 对应的类应在 classes 根或某个 lib 中存在；找不到默认警告，`--strict-layout` 失败。
7. 同一个类同时出现在 `BOOT-INF/classes` 与某个 lib 中时告警（类加载遮蔽）。

**`classpath.idx` 生成/重写算法（create 阶段；apply 只校验）**：

```text
oldList   = parseClasspathIndex(index)             # 原行顺序
oldJars   = oldList.map(path -> baseSnapshot.jar(path))
finalJars = all *.jar directly under lib root(s) of effective target
coordinate(jar) = (groupId, artifactId, classifier)
                  # pom.properties 提供 GA；classifier 从文件名按 GAV 解析，歧义即无唯一键

slots = []                                          # 每个旧槽为 path 或 removed old jar
for oldPath in oldList:
    if oldPath in finalJars: slots.add(FINAL(oldPath))
    else:                    slots.add(VACATED(oldJars[oldPath]))

for newPath in finalJars not in oldList:
    matches = VACATED slots whose base jar.coordinate uniquely equals new jar.coordinate
    if matches.size == 1:
        replace that VACATED slot with FINAL(newPath)       # 继承原位置（版本升级）
    elif matches.size > 1:
        fail NAP-CLASSPATH-AMBIGUOUS                      # 不任选
    elif new jar.coordinate is unique among final jars:
        defer to additions
    else:
        fail NAP-CLASSPATH-AMBIGUOUS

additions = unmatched final jars sorted by UTF-8(path)
place additions after the last lib entry (or at end), preserving old relative order
result = slots(non-VACATED) + additions
validate: result is a permutation of finalJars, each once, no classes entry, all paths exist
write lines in canonical format, one per jar
```

匹配必须是**被删除旧 jar 槽位**与新增 jar 的一对一全序：先按 `groupId:artifactId` + classifier 建立候选，若仍不唯一则以文件名去版本启发式仅作消歧；消歧后仍不唯一/零匹配且无法证明无旧版本的纯新增时，拒绝（`NAP-CLASSPATH-AMBIGUOUS`）而不写半正确索引。只在可唯一证明时继承位置。war 的 `lib-provided` 是否进入 classpath 索引按实际样本与 manifest 根确定：若既有索引明确包含某根下的 jar 则新增同根 jar 按同一规则插入；若既有索引不包含该根，则保持不加入；无法从样本确定时拒绝而不是猜测。`create --fix-derived` 允许从 effective target 的最终 lib 集合重建索引（不依赖旧索引），重建输出规范格式并按上述规则确定性排序；默认 `create` 要求输入 target 的索引已经自洽，否则拒绝 `NAP-LAYOUT-INVALID` 并提示 `--fix-derived`。

**`layers.idx` 生成/重写算法（create 阶段；apply 只校验）**：

```text
parse ordered layers: [(name, matcher...)]
matcher = FILE(path) | DIR(prefix ending "/")

removed = base paths absent in target; added = target paths absent in base; renamed = both
for each layer entry:
    drop matchers whose FILE path no longer exists (but keep DIR matcher)
    for removed jar replaced by added jar with unique same coordinate:
        replace the explicit FILE slot in same layer/position with new path
    for added path under an existing DIR matcher:
        covered; do not add an explicit file entry
for each added path not covered and not yet assigned:
    if it replaces a removed explicit file by unique coordinate -> handled above
    else: fail NAP-LAYERS-AMBIGUOUS
validate: layer count/order unchanged; each added/changed path covered by exactly one layer;
          each explicit FILE exists; directory entries end with "/"; no duplicate ownership
write preserving layer order and per-file quoting/indent style detected from input
```

层名与层顺序是定制数据，不按 Boot 默认命名猜测归属。无法判定新文件归属时拒绝并提示 `create --drop-layers`（显式从 effective target 删除 `layers.idx` 并更新 manifest `Spring-Boot-Layers-Index` 属性）；不提供静默覆盖。所有重写结果都作为 effective target 的普通条目差异进入 ops（§5.7）。

### 5.3 Spring Boot WAR

- 根由 manifest 的 `Spring-Boot-Classes` / `Spring-Boot-Lib` 决定，通常 `WEB-INF/classes/`、`WEB-INF/lib/`（可能还有 `WEB-INF/lib-provided/`）。
- 嵌套 jar 同样 STORED；`classpath.idx` 缺省位置仍为 `BOOT-INF/classpath.idx`（或 manifest `Spring-Boot-Classpath-Index` 显式覆盖），只列 jar 不列 classes 根；没有索引文件时不生成。
- **`layers.idx` 仅属于可执行 jar**：war 不支持层索引；war 若出现 `layers.idx` 或声明 `Spring-Boot-Layers-Index`，按 `NAP-LAYOUT-INVALID` 拒绝，不把它当权威层归属自动重写。war 的 `lib-provided` 归属按 §5.2 的证据规则处理，无法确定则拒绝。
- 其他规则与 §5.2 相同。

### 5.4 其他形态

| 形态 | v1 支持 | 说明 |
|---|---|---|
| Plain jar | 是 | 无布局特有规则；任何嵌套归档（`.jar`/`.war`/`.zip`/伪装后缀）按内容判定递归（§3.3、§3.7）。 |
| 任意 ZIP / zip-in-zip | 是 | 只要条目内容是 ZIP 就递归；patch 容器本身是 `.nap`（ZIP 物理形态）但不是 JAR，不要求遵守 Spring Boot loader 约定。 |
| Quarkus uber-jar / nop-cli uber-jar | 是（按 plain jar） | 单 jar，无嵌套 lib 根语义。 |
| Maven 本地仓库集合 | 是（application set） | `--base-dir` + 相对路径；sidecar 由 §7.7 处理。 |
| Spring Boot 可执行 jar/war | 是 | §5.2/§5.3。 |
| Quarkus fast-jar 目录 | **否** | 除 jar 外还有 `quarkus-app-dependencies.txt` 等派生文本；只 patch jar 会留下不一致。明确报不支持，不静默。 |
| 展开目录作为 patch 目标 | 是（目录容器） | 通用解包部署目录作为 `kind: dir` 顶层 artifact（§3.7）；目录内嵌套归档递归 patch。Quarkus fast-jar 目录仍因派生元数据不支持（上行）。 |
| Native image | 否 | 不在 jar 模型内。 |

### 5.5 派生与特殊条目

| 条目 | 默认行为 | 可选 |
|---|---|---|
| `META-INF/MANIFEST.MF` | 内容参与 diff；签名剥离时在 effective target 清理 digest 属性（create），apply 不自动改 | `--strict-layout` |
| `META-INF/*.SF/*.RSA/*.DSA/*.EC` | 见 §5.6 | `create --strip-signatures` |
| `META-INF/INDEX.LIST` | 校验引用；陈旧则警告 | `create --fix-derived` 重建/删除 |
| `META-INF/versions/**` | 普通条目；版本变体未同步时警告 | `--strict-layout` 失败 |
| `META-INF/services/**` | 普通条目 | — |
| `Class-Path` 引用 | 集合内缺失即失败 | `--ignore-class-path` |
| `Bundle-ClassPath` 引用 | 缺失即失败 | `--ignore-bundle-class-path` |
| `module-info.class` | 普通条目 | — |

### 5.6 签名策略

jar 签名是“内容 + manifest 摘要属性”的函数；修改任一条目都可能使签名失效。

| 场景 | `create` 默认 | `create --strip-signatures`（显式） |
|---|---|---|
| 外层/嵌套 jar 无签名文件 | 正常生成 diff | 同左 |
| 有效签名的 base 与有效签名（新签名）的 target | 正常 diff；目标字节是新的有效签名产物 | 不适用（strip 只用于希望去掉签名的目标） |
| target 带签名但校验失败，或 base 有签名且目标内容不再被原签名覆盖 | **拒绝** `NAP-SIGNATURE-BROKEN` | 先在 effective target 删除全部签名相关文件（`*.SF`/`*.RSA`/`*.DSA`/`*.EC`）并清理 manifest 中 digest/signature 属性，再 diff；报告被剥离条目数 |
| 未变化的嵌套 jar 有签名 | 原字节复制，签名保持有效 | 仅当显式作用于该 effective target 时剥离 |

`apply` 不提供签名策略，也不重写内容：它只执行 ops，随后验证结果（若仍有签名文件，`JarFile(verify=true)` 必须通过；若 base 有签名而结果删除了全部签名文件，说明 create 已显式 strip，结果视为无签名目标并告警）。因此对“有签名 base 的普通改包”默认不会生成：`create` 会在默认模式拒绝这种无效 target；要么 target 已重签有效，要么 `--strip-signatures` 生成去签名目标。不提供重签名（`resign`）：需要私钥与签名工具，超出本工具职责。

### 5.7 Layout SPI

`LayoutPolicy` 是布局语义的唯一归属，core 只定义契约：

```text
LayoutPolicy:
    id() -> string
    detect(containerView, manifest) -> boolean
    validate(containerView, diagnostics)        # 只读检查
    planNormalize(baseView, targetView, options) -> effectiveTargetEntries
        # 仅 create --fix-derived/--strip-signatures/--drop-layers；产出新的目标条目集合
    assemble(entrySource, outputOptions)         # 仅 jar build 使用
```

- `plain`：全部方法为 no-op。
- `spring-boot-jar` / `spring-boot-war`：§5.2/§5.3 的检测、校验与 `planNormalize`（索引规范化、去签名等）。
- 未知布局：`unknown`，不猜测；只做通用校验，并在 `--strict-layout` 下拒绝。
- **职责切分**：`apply` 只调用 `detect` + `validate`，不调用 `planNormalize`/`assemble`，不自行改写字节。`create` 可先经 `planNormalize` 形成 effective target，再对 effective target 计算摘要、target.raw 与 ops；`planNormalize` 的所有结果（包括删签名文件、改 manifest、重写 `classpath.idx`/`layers.idx`）都以普通 FILE/NESTED ops 与 blob 表达在清单里。因此 `target.logical`、`targetSet.digest` 与 `--verify=exact` 始终覆盖最终字节；应用时没有“清单之外的自动修复”。

### 5.8 压缩方法（STORED/DEFLATED）与框架约定

压缩方法是**物理属性**，不进入 `containerLogical`，但框架 loader 与 ZIP 规范依赖它，因此作为**写时策略**显式建模，而不是隐式默认：

- **写入方法来自清单**：v2 中每个 `add`/`replace`/`nested` op 带 `method`（`STORED`/`DEFLATED`）；writer 对变化/新增条目严格按该 `method` 写，未变化条目原字节原方法复制。v1 清单无 `method` 时按旧规则推导（`add`=DEFLATED、`replace`=base 方法、`nested` 按 `stored`）。
- **create 如何决定 method**：目标条目实际方法优先——effective target 中该条目是什么方法，清单就声明什么方法（嵌套容器由子 artifact 的 target 字节决定，`nested` 的 method 取父级目标条目的方法）；布局约束必须成立（下表），违反即 `NAP-LAYOUT-INVALID`。`--stored` 强制输出所有顶层条目 STORED（与 `--method` 类选项互斥，`jar build` 同义）。
- **STORED 的 ZIP 规范硬要求**：local file header 必须在数据前写出 uncompressed size、compressed size（=size）与 CRC32，且不得使用 data descriptor；writer 以计数流写两遍（第一遍从暂存文件/blob 流计算 size/CRC，第二遍写出），不把条目整体读进堆。DEFLATED 才允许 data descriptor（本工具仍不写）。加密条目或 method 非 0/8 的条目拒绝 `NAP-LAYOUT-INVALID`。
- **默认（无布局强约束、无显式声明）**：新条目 DEFLATED；但“已是压缩数据”的嵌套归档（任何被识别为 NESTED 的条目）与常见已压缩媒体/归档类型（`.png/.jpg/.jpeg/.gif/.webp/.gz/.tgz/.bz2/.xz/.zst/.7z/.mp3/.mp4/.ogg/.woff/.woff2`）的新增条目默认 STORED（避免二次压缩浪费时间/体积，属默认优化，不是正确性约束；可用配置覆盖）。

**框架约定**（`detect` 产出布局后由 `validate` 检查、writer 遵守）：

| 形态/约定 | 要求 |
|---|---|
| Spring Boot 可执行 jar/war | `Spring-Boot-Lib` 根（缺省 `BOOT-INF/lib`，war 另含 `WEB-INF/lib-provided`）下**直接存在**的嵌套归档条目必须 STORED；适用于 add/replace/nested 全部 op；此约束只约束“外容器中承载 lib jar 的那个条目”，lib jar 内部条目按子 artifact 自己的布局处理（普通 jar，一般 DEFLATED）。`classpath.idx`/`layers.idx`/manifest 索引约定见 §5.2/§5.3。 |
| 嵌套容器在任意层级 | 每个归档节点的 `detect/validate` 独立执行；`zip` 套 `jar` 套 `zip` 的中间层只是普通容器（无 Boot 布局则无强制 STORED）；不得把“外层 Boot 的 lib 约束”错误套用到嵌套内层。 |
| JAR manifest | `META-INF/MANIFEST.MF` 应为第一条（`JarInputStream`/工具约定）；这是 writer 行为，不是逻辑身份的一部分。 |
| 签名 jar | 任何条目被修改/删除都会使原签名失效；被 `nested` 子 artifact 重建的签名嵌套 jar 同样失效，必须由 target 携带新有效签名或显式 `--strip-signatures`；未变化嵌套 jar 原字节复制保持签名有效（§5.6）。 |
| 多版本 jar / OSGi | `META-INF/versions/**` 普通条目；`Bundle-ClassPath`/`Class-Path` 按 §5.5 校验；无额外压缩方法约束。 |
| 任意 ZIP 包装（zip-in-zip、`.ear`、`.nupkg` 等） | 按内容判定为普通 ZIP 容器，无框架布局约束；递归规则同 §3.7。patch 自身是 `.nap`，其 zip 布局不需要也不继承被 patch 目标的 loader 约定。 |
| Quarkus fast-jar 解包目录 | 仍不支持（派生文本元数据）；uber-jar 按 plain jar。 |

---

## 六、生成算法（create）

### 6.1 输入

```text
create --base <jar> --target <jar> -o patch.nap [--force] [--dry-run]
create --base-tree <dir> --target-tree <dir> -o patch.nap [--force] [--dry-run] [--strategy-config <file>]
create --base-dir <dir> --target-dir <dir> -o patch.nap [--dry-run] [...]
```

- `--base-tree/--target-tree`：目录部署模式，生成单个 `kind: dir` 根 artifact（§3.7）；两侧按相同相对路径配对，目录内嵌套归档按 §3.3 内容判定递归；符号链接、越界路径、大小写冲突拒绝；空目录不进入身份。
- `--base-dir/--target-dir`：应用集合（Maven 仓库布局）；两侧按相同的相对路径配对，每个顶层文件/归档是一条顶层 artifact（`id = path = 相对路径`）；符号链接、越界路径、大小写冲突拒绝。
- 单 jar 模式：根 artifact id 固定 `root`，`path` 为输入 base 文件名（target 文件名不同时统一用 base 的文件名作为部署路径）。
- `--strategy-config <file>`：可选 JSON 策略配置（§6.4），仅影响 create/merge 对“嵌套补丁 vs 整体替换/删除”的选择，不写入 patch、apply 不读取。
- `-o` 指向已存在文件时默认拒绝 `NAP-OUTPUT-EXISTS`，`--force` 才允许覆盖（写临时文件后原子替换）；`--dry-run` 不写输出，按同一存在性规则报告是否可写。
- 影响 effective target 的选项只在 `create`/`jar build` 有效：`--fix-derived`、`--strip-signatures`、`--drop-layers`。默认不静默修复目标产物。

### 6.2 构建容器树

对每个输入 artifact：

1. 以 central directory 读取条目（不按顺序解压），建立 `path -> EntryRecord`。
2. 规范化并拒绝重复条目、非法路径、超限条目。
3. 对识别为嵌套归档的条目（内容判定，§3.3）与目录子项中识别为嵌套归档的文件**无条件**递归构建子 artifact 或计入 `dirLogical`；深度超过 `Limits.MAX_DEPTH` 或嵌套内容损坏一律拒绝 `NAP-LIMIT-DEPTH` / `NAP-NESTED-INVALID`，不因 `--no-recursive`、成本预算或实现内部的层数常量降级为普通文件。
4. 计算每个容器的 `containerLogical` 与 `fileRaw`。

整个过程是流式的：条目内容按需解压、摘要、丢弃；只有嵌套子容器需要落地临时文件以便重复读取。

### 6.3 条目级 diff

对 base/target 两个条目映射：

```text
for path in union(base.keys, target.keys):
    b = base[path]; t = target[path]
    if b == null:                         emit add(path, t)
    else if t == null:                    emit remove(path, b)
    else if b.entryLogical != t.entryLogical:
        if both are NESTED:               recurse(path)        # 见 6.4
        else:                             emit replace(path, b, t)
    else if b.entryRaw != t.entryRaw:      # 逻辑相同、字节不同
        emit replace(path, b, t)          # 保留 target 字节，但报告“仅序列化差异”
    else:                                 no-op
```

“逻辑相同、字节不同”的条目仍做 replace，因为 target 的字节是交付物的一部分；若整个 artifact 都只有这类差异，生成器报告 `serialization-only`，ops 仍非空以保留目标字节。若调用方只需要逻辑等价、更小的 patch，可改由 `jar rebuild` 生成规范化产物后再 create。

### 6.4 嵌套决策

对一个两侧都存在的嵌套条目：

```text
childDiff  = generateDiff(innerBase, innerTarget)
childFull  = target.entryRaw                 # 整个嵌套 jar 作为 blob
if serializedCost(childDiff) < serializedCost(childFull):
    emit nested(path, childArtifact)         # 子 artifact 带自己的 ops
else:
    emit replace(path, base, target)         # 整体替换嵌套 jar
```

- `serializedCost` 以实际写入 bundle 的压缩级别估算：diff 为变化 blob 的 deflate 后大小 + manifest 开销；full 为嵌套 jar 原始字节（已压缩，bundle 中几乎不再压缩）。
- 只在一侧存在的嵌套 jar：新增用子 artifact 的全 add（或整体 replace，取小）；删除用 `remove`。
- `--no-recursive`：diff 层面对两侧都存在的嵌套条目直接选择整包 replace（仍使用完整递归摘要做身份比较）；不会改变 §3 的身份计算。

**嵌套更新方式的显式控制（`--strategy-config`）**：默认行为 = `auto`（按 §6.4 成本在 `nested` 子补丁与 `replace` 整包之间选择）。需要精细控制时，create/merge 接受可选 JSON 配置文件（不进入 patch；manifest 中的 `nested`/`replace` op 形态本身就是自描述的“怎么更新”）：

```json
{
  "default": {"strategy": "auto", "delete": "allow"},
  "rules": [
    {"match": "BOOT-INF/lib/*.jar", "strategy": "nested"},
    {"match": "BOOT-INF/lib/*-sources.jar", "strategy": "replace"},
    {"match": "docs/**", "delete": "deny"}
  ]
}
```

- `strategy`：`auto` | `nested`（强制递归子补丁，若结构上不可嵌套则 `NAP-POLICY-VIOLATION`）| `replace`（该嵌套归档整体替换为 blob）| `replace-all`（整个 artifact 用目标 blob，只能匹配该 artifact 根路径）。
- `delete`：`allow`（默认，按 diff 产生 `remove`）| `deny`（匹配路径若将被删除则拒绝 `NAP-POLICY-VIOLATION`）。
- `match` 为该 artifact 内条目路径的 glob；规则按顺序求值，**最后一条匹配生效**；无匹配走 `default`，未给 `default` 时为 `auto/allow`。未知字段或非法值拒绝 `NAP-STRATEGY-INVALID`。
- 优先级：配置规则 > `--no-recursive` / `--prefer-replace-all` 等全局开关 > 默认 auto（配置显式规则覆盖全局开关；全局开关覆盖默认）。
- **删除的表示**：diff 天然对“base 有、target 无”的条目产生 `remove` op（文件、目录内文件、归档内条目、整个嵌套归档均同）；删除嵌套归档内部文件由子 artifact 的 `remove` 表达，删除整个嵌套归档由父 artifact 的 `remove` 表达。没有任何隐式删除；配置 `delete: deny` 是安全门而非改变语义。`replace-all` 是整 artifact 用目标 blob 全量替换（隐含删除所有旧条目），在 `delete: deny` 下不得由配置强制启用（`NAP-POLICY-VIOLATION`）。
- **merge 与配置**：`merge` 同样接受 `--strategy-config`，对合并重 diff 后的最终结果重新决策 op 形态（不保留中间 patch 的 op 形态）；默认 `auto` 重新按成本选择，因此中间 blob 与中间决策不会泄漏进合并输出。

### 6.5 Artifact 级策略

先按 §6.3 得到 diff ops，再与整体替换比较：

```text
diffCost = sum(deflatedSize(targetBlob)) + OP_OVERHEAD * opCount
fullCost = deflatedSize(targetArtifactBytes) + OP_OVERHEAD   # 实际写入 bundle 的估算
if diffCost >= fullCost:
    ops = [replace-all(target)]               # 载荷 blob 为 target.raw
else:
    ops = diffOps
```

`replace-all` 保证 patch 不会显著大于完整 jar；最终 bundle 写出后再复核一次实际大小：

- 若 `patchSize > targetSetUncompressedSize * 1.05`，默认失败并建议直接分发完整产物；`--allow-larger` 才写出。
- 报告每个 artifact 的策略（`diff` / `replace-all` / `serialization-only` / `unchanged`）与节省比例。

### 6.6 清单与 blob 落盘

1. **effective target**：先按 §5.7 检测并校验输入 target；若指定 `--fix-derived`/`--strip-signatures`/`--drop-layers`，在目标副本上生成 effective target 并重新检测、校验；未经请求不修改 target。所有后续摘要针对 effective target。
2. 计算条目级 diff 并按 §6.4/§6.5 选策略，得到 ops。每个承载 blob 的 op 把其 `target.raw` 字节写入临时 blob 文件（同名只写一次；实际载荷字节通过 base/target 的流式读取获得）。
3. **目标 raw 重放**：在 base 的副本上按 `writerProfile` 执行刚生成的 ops（与 apply 同一构造器），得到重放文件和 `replay.raw/logical`。要求 `replay.logical == effectiveTarget.logical`；写入 manifest 的 `artifact.target = {raw: replay.raw, logical: replay.logical}`。若 `replay.raw != effectiveTarget.fileRaw`，仅作报告（`NAP-RAW-NOT-INPUT` 信息级），因为精确契约绑定的是重放输出；若逻辑不等则是生成器错误，失败退出 1。
4. 写 manifest（含重放后的 target.raw、effective target 的布局与集合摘要）到临时文件，做一次 schema/不变量/摘要自校验。
5. 对生成的 patch 执行完整 dry-run apply（§十一，临时目录，外部 base 副本），要求所有 artifact 的 `target.logical` 成立，exact 模式同时比对 `target.raw`。
6. 校验通过后按确定性顺序写出 `.nap`（临时文件 + 原子移动；`-o` 已存在且无 `--force` 拒绝）；失败则删除临时目录，不留下半成品。`--dry-run` 停在临时校验完成，不写 `-o`。

### 6.7 输出报告

文本/JSON 至少包含：artifact 数、操作数、新增/删除/替换条目数、嵌套 artifact 数、blob 数与去重节省、patch 大小、target 总大小、节省比例、每个 artifact 的策略与布局、effective target 是否被修复及修复项、`target.raw` 是否等于输入 target 的原始摘要、告警（签名、多版本、索引重写、Delta 遮蔽）。

---

## 七、应用算法（apply）

### 7.1 输入与输出模式

```text
apply patch.nap --base <jar> --output <jar> [--overwrite] [--verify=logical|exact]
apply patch.nap --base-dir <dir> --output-dir <dir> [--overwrite] [...]
apply patch.nap --base-dir <dir> --in-place [--backup-dir <dir>] [...]
```

- 必须显式给出一种目的地；没有目的地就是用法错误，不默认写入。
- `--output/--output-dir`：非破坏性；默认目标文件/目录必须不存在或为空（目录按集合内目标路径判定），已存在内容只在 `--overwrite` 下允许——此时旧文件同样先备份并纳入 journal，回滚恢复旧文件，不会“删新文件丢旧文件”。
- `--verify` 默认 `logical`；`--verify=exact` 的 base/target 字节附加要求见 §3.5。
- `--in-place`：显式开启；需要 journal、锁、备份，并受 §7.6 的额外限制。
- `--dry-run`：见 §十一；完整预检 + 在目的地之外的临时区完成构建与校验，不在目的地写任何内容。
- 最小规范调用：`apply <patch> --base <jar> --output <jar>` 或 `apply <patch> --base-dir <dir> --output-dir <dir>`；`--base` 与 `--base-dir` 互斥。
- `--base-dir/--output-dir` 的语义由 patch 自描述：清单含单个 `kind: dir` 顶层 artifact 时按**目录容器**（§3.7）处理——baseDir 是解包应用目录（目录内嵌套归档递归物化），`--in-place` 时在持有锁后以暂存树/逐文件备份+journal 提交；清单为 `kind: jar` 顶层或多顶层应用集合时按原语义（目录内按 `path` 定位每个顶层 artifact）。目录模式的 `--overwrite`/`--in-place` 遵守同样的备份与 journal 规则；空目录不做身份、提交后遗留空目录可清理。

### 7.2 单 artifact 状态判定

```text
current = read(artifact.path)                  # 在已持有目的地锁后读取
if current == null:
    if base == null:                         NEW
    else:                                    CONFLICT
else if current.logical == target.logical:
    if mode == exact and current.raw != target.raw:   CONFLICT_EXACT
    else:                                    ALREADY_APPLIED
else if current.logical == base.logical:
    if mode == exact and current.raw != base.raw:     BASE_REBUILT_REJECTED
    else:                                    NEEDS_APPLY
else if current.raw == base.raw:              NEEDS_APPLY          # 快速路径
else:                                        CONFLICT
```

- 全部 `ALREADY_APPLIED`：退出 0，`state=already-applied`，不写。exact 模式下若逻辑相同但 raw 不同，**不能**声称已应用，按 `CONFLICT_EXACT` 退出 1。
- `CONFLICT` / `CONFLICT_EXACT` / `BASE_REBUILT_REJECTED`（最后者仅在 exact 模式出现）：退出 1，列出该 artifact 的条目级差异；`--allow-mixed` 不能绕过 `CONFLICT`，只能绕过“部分已应用、部分待应用”的混合状态。
- 存在 journal：先要求 `recover`，不允许在未恢复的事务上继续。

### 7.3 预检

在写任何东西之前全部完成：

1. patch 结构：§4 的 schema、不变量、版本、未知字段、限额。
2. blob：存在、摘要、大小、总解压量。
3. base：解析路径、存在、摘要匹配（§3.5）、artifact 集合与 `baseSet.digest` 一致。
4. op：路径安全且唯一、嵌套树无环、`replace-all` 独占、父/子摘要交叉一致。
5. 布局：由实际容器检测布局（不信任清单声明）；`validate` 只读通过；声明布局与检测一致；不重写索引或签名。
6. 目的地（真实应用时，在持有锁且取快照之后）：与源不同（in-place 除外）、不是符号链接、不是运行中的 code source、未被锁定、磁盘空间足够（至少目标总大小的估计值）；输出模式的目标存在性符合 §7.1。
7. 信任：按 §8.3 判定是否需要签名或钉定摘要。
8. **锁顺序**：真实应用在首次读取 base 快照之前获取 `<destination-root>/.nop-artifact-patch/apply.lock` 的独占锁，并一直持有到提交完成、回滚完成或进程崩溃；journal 恢复同样先取锁。预检中的 base 读取使用锁内快照，后续重建只读快照，不再读活动 base 文件。锁冲突退出 4 `NAP-DEST-LOCKED`（若有未完成 journal，先退出 3）。dry-run 不创建/获取持久锁，见 §十一。

**路径所有权表（在任何锁/控制面写入、读取 base 快照或创建暂存目录之前建立）**：对一个目的地，枚举全部受管最终路径——每个 artifact 的目标 `finalPath`、每个 artifact 可能拥有的派生 sidecar `finalPath + .sha256/.sha1/.md5`、保留控制面 `.nop-artifact-patch/apply.lock`、`journal-*`、`staging/`、`backup/`。规则：受管最终路径在规范化后两两不同（同一 artifact 的 artifact 路径与其自身派生 sidecar 是不同路径）；任何 artifact/sidecar 都不得等于、位于或成为保留控制面目录的祖先；只有某 artifact 可以拥有以自己 `finalPath` 为前缀的派生 sidecar 路径，任何其他 artifact 或控制面资源不得声明同一路径；在大小写不敏感文件系统上按折叠后路径同样检查。冲突以 `NAP-PATH-RESERVED` / `NAP-PATH-OWNERSHIP-CONFLICT` / `NAP-PATH-COLLISION` 在**取锁前**拒绝；所有权表在取锁后不因读到的 sidecar 是否存在而改变（规划时按“可能拥有”声明全部派生 sidecar 路径），因此不会出现锁文件或 sidecar 路径被 artifact 替换、或两个资源竞争同一 finalPath。任何一项失败都不创建暂存目录或 control 文件；所有权验证通过后才进入取锁、写 journal 阶段。

### 7.4 重建

按 artifact 树的**后序**处理（子 artifact 先于父）：

```text
materialize(artifact):
    if artifact.ops == [replace-all]:
        bytes = blob(artifact.target.raw); verify logical(bytes) == target.logical
        verify blob summary == artifact.target.raw
        return tempFile(bytes)
    base = readBase(artifact)
    writer = openStaging(artifact)          # splice profile
    for entry in base.entries in stable order:
        op = ops[entry.path]
        if op == null:                     writer.copy(entry)          # 内容与元数据保留
        else if op.op == remove:           continue
        else if op.op == replace:          writer.write(op.path, blob(op.target.raw), op.target)
        else if op.op == nested:
            child = materialize(childArtifactOf(op))                   # 已经完成
            verify sha256(child.bytes) == op.target.raw
            verify child.logical == op.target.logical
            writer.writeNested(op.path, child, stored=op.stored)
    for op in ops sorted by path where base lacks path:
        add / nested 同上
    writer.finish()
    verify logical(staging) == artifact.target.logical
    if mode == exact: verify raw(staging) == artifact.target.raw
    return staging
```

写入细节：

- **splice profile**（默认 apply）：稳定顺序 = base 顺序；新条目按 UTF-8 名字序插入。未变化条目保留内容、方法、时间与目录条目；变化/新增条目的压缩方法以清单 `method` 为准（v1 兼容推导见 §5.8），Spring Boot lib 根下的嵌套归档在所有 op 形态（含 `add`）下强制 STORED 并写 size/CRC；时间：变化条目沿用原路径时间、新路径用固定时间。
- **目录 artifact 的物化**：`kind: dir` 由 §7.4 同一后序树驱动——对目录根的 ops 按相对路径在暂存树中 add/replace/remove；`nested` 指向的子归档先物化到暂存文件（或由子 artifact 直接流式产物）再写入树中的对应文件。目录不写压缩方法；未变化文件沿用 base 文件（字节复制/硬链接可选，不改变身份）；权限位：替换/未变化文件保留 base 文件权限，新增文件用默认权限（不根据扩展名猜测可执行位）。暂存树完成后整体原子切换（output 模式）或逐文件提交（in-place 模式，走 journal）。
- **重建后布局复验**：每个归档 artifact 的暂存输出在返回前执行与 create 相同的只读 `validate`（Spring Boot lib STORED、索引引用等）；目录 artifact 对其中嵌套归档的暂存输出同样验证。违反即 `NAP-LAYOUT-INVALID`（退出 4），不得把 DEFLATED 的 lib jar 提交成“逻辑通过但启动失败”的产物。
- **canonical profile**（`jar build` / `jar rebuild --canonical`）：manifest 第一条、其余按名字排序、固定时间、默认无目录项、DEFLATED level 6（`--stored` 时全 STORED）。
- 嵌套 jar 需要 STORED 时，先把子 artifact 落到临时文件，得到 size 与 CRC32，再以 STORED 写入；不在内存中缓存整个 jar。
- 普通 STORED 条目同样需要 size/CRC：对 blob 做一遍计数（blob 在 patch 中可随机访问），再流式写第二遍；不缓冲内容。
- `apply` 没有 `planNormalize` 步骤：布局只校验，派生条目与签名剥离已经作为清单 ops 存在；因此重建结果仍由清单的 target 摘要约束。
- 真实应用的临时文件位于 `<destination-root>/.nop-artifact-patch/staging/<run-id>/`，与目标同文件系统，保证原子移动；该目录只在取得锁后创建并写入 journal。dry-run 临时文件在目的地之外（§十一）。

### 7.5 事务与 journal

跨文件没有真正的原子提交；本设计提供**可恢复事务**：进程崩溃/断电后，`recover` 把集合收敛到全旧或全新。artifact 与 sidecar 都是独立受管资源（managed resource），各自有持久化状态与旧/新摘要。

```mermaid
stateDiagram-v2
    [*] --> Planned
    Planned --> Prepared: 暂存构建/校验完成；旧文件备份已 fsync
    Prepared --> Committing: 将要替换/删除的意图与摘要已 fsync
    Committing --> Committed: 最终位置已是 after（原子替换或移动完成）
    Committed --> [*]
    Planned --> RolledBack: 未开始重命名，清理暂存
    Prepared --> RolledBack: 旧文件未动，清理暂存/备份
    Committing --> RolledBack: 按实际文件摘要恢复 before
    Committed --> RolledBack: 按备份恢复 before（仅未 Finished 的恢复）
```

状态是持久化进展提示，恢复判定**必须同时核对实际文件摘要**，不能只看最后一个状态。

journal 是 `<destination-root>/.nop-artifact-patch/journal-<run-id>.jsonl`。第一行 `header` 记录 run、baseSet/targetSet、资源清单，以及**运行前完整快照 `preSnapshot`**（每个受管最终路径及相邻将被处理的 sidecar：不存在，或该文件的精确字节 SHA-256/大小与可解析时的 Artifact `EntryRef`；`preSnapshotDigest` 是对排序后的路径与状态计算的摘要）。其后每行一个完整资源状态记录：

```text
{run, seq, resourceType:"artifact"|"sidecar", resourceId, finalPath, stagedPath,
 backupPath?, before:DigestState|null, after:DigestState|null, state, checksum}
DigestState = {sha256:Hex64, size:int, entry?:EntryRef}    # entry 仅 artifact 且可解析为 jar 时
```

- `before` 对所有资源记录精确文件状态（overwrite 的旧文件可能不是 jar，仍以 `sha256/size` 完整覆盖）；`after=null` 表示文件应不存在（删除）；sidecar 只有 `sha256/size`，artifact 额外记录 jar raw/logical 供集合校验。
- **journal 不变量**：资源清单只来自已通过 §7.3 路径所有权表的映射，`resourceId` 唯一，`(resourceType, finalPath)` 全局唯一，每个 sidecar 资源绑定其 owner artifact；`preSnapshot` 的 key 集合恰好等于资源清单的最终路径集合，且同一路径不得既是 artifact 又是 sidecar 或控制面路径。恢复读取 journal 时重新校验这些不变量，违反即 `NAP-JOURNAL-INVALID` 退出 3，不执行任何替换。
- `checksum` 是该行除自身外字段的 canonical JSON SHA-256；尾部不完整/校验失败的行在恢复时丢弃，之前已 fsync 的行有效。journal 采用追加写 + fsync；重写同资源状态时追加新行，以 `seq` 最大且校验通过的一行为准。
- **提交协议**：
  1. 取得目的地独占锁，读取 base 快照与**受管最终路径的运行前状态**，计算资源清单（artifact + 将变更的 sidecar）与 `preSnapshot`/`preSnapshotDigest`，写 `header` 和每个资源的 `Planned` 并 fsync。`preSnapshot` 不是补丁的 baseSet：它包含目的地不存在状态、overwrite 前的无关旧文件、sidecar 旧字节状态与 mixed 初始状态。
  2. 按 §7.4 构建全部 artifact；`-o`/`--output` 的新文件也可先在此生成。对每个 artifact 校验 `logical/target`（exact 还校验 raw），写 `Prepared`。对已有旧文件（in-place、overwrite、或存在的 sidecar）先在同文件系统创建备份副本并 fsync，记录 `backupPath`；对新目标 `before=null`。
  3. sidecar 依 §7.7 计算目标字节并在暂存区准备，写各自 `Prepared`。
  4. 对每个资源写 `Committing`（含 before/after 摘要与最终/备份路径）并 fsync，然后执行最终替换：
     - 若支持同文件系统原子 `rename(REPLACE_EXISTING)`：直接 staged→final；否则（如 Windows）先把旧 final 移到 backup 路径，再把 staged 移到 final。两种路径都要 fsync 受影响目录。
     - 完成后核对实际 final 的摘要等于 `after`（artifact 用 raw + logical；sidecar 用 SHA-256），写 `Committed` 并 fsync。
  5. 全部资源 `Committed` 后追加 `Finished` 记录并 fsync；**`Finished` 是提交点，成功事务不再支持事后 `recover --rollback`**。随后删除暂存区、备份、journal，释放锁。若清理过程中崩溃，`recover` 看到有效 `Finished` 后只校验目标集合/target 摘要并继续清理，不执行回滚；清理完成后应用已完全成功。需要长期保留旧版本时由调用方在应用前自行备份，或复制成功后仍存在的 `--backup-dir`（但这不是事务回滚承诺）。
- 顺序固定为：先 artifact（按集合 `id` 排序），后 sidecar（按 `finalPath` 排序）。任何可恢复错误立即停止提交，按 `recover --rollback` 同一算法逆序恢复所有已写/已提交资源，返回 3；不继续下一资源。

### 7.6 恢复与 in-place 限制

`recover --journal <file> [--rollback|--roll-forward] [--dry-run]`（默认先取 journal 所属目的地的锁；dry-run 不取持久锁，见 §十一）。若 journal 已有有效 `Finished` 记录，事务已成功：校验全部资源为 after 后清理残留暂存/备份/journal，返回 0；不做 rollback。以下流程仅适用于**未 Finished** 的未完成事务：

对每个资源，结合记录状态与实际文件摘要决策：

1. `state < Committing`（Planned/Prepared）：final 必须仍等于 before 或按规则不存在；不是则 `NAP-RECOVERY-CONFLICT` 保留证据退出 3。**rollback** 检查/恢复 before、清理 staging/backup。**roll-forward** 仅当 staged 存在且摘要等于 after，或已为 after 时，写 Committing 并继续替换；否则退出 3。
2. `state == Committing`：检测 final、staged、backup 的实际摘要。
   - final 已是 after → 该资源实际已提交；恢复后依据目标决定保留（roll-forward）或从 backup 恢复 before（rollback）。
   - final 仍是 before（或 before=null 且 final 不存在）→ 尚未替换；rollback 清理 staging；roll-forward 在 staged 可校验时完成替换，否则退出 3。
   - final 缺失但 backup 摘要为 before（Windows 移到 backup 后中断）→ rollback 恢复 backup；roll-forward 仅在 staged 可校验时写 final。
   - final 是其他内容 → 永不覆盖；`NAP-RECOVERY-CONFLICT`，退出 3 并保留所有证据。
3. `state == Committed`：验证 final == after；不满足按 #2 的冲突处理。rollback 用 backup 恢复（before=null 则删除 final，仅当 final == after），随后清暂存；roll-forward 保留。

恢复完成校验：

- **rollback**：所有受管资源恢复到运行前状态：每个最终路径的文件字节 SHA-256 与存在性与 header.preSnapshot（即资源 `before`）一致，artifact 在可解析时还要满足记录的 `EntryRef`，每个 sidecar 内容摘要或缺失等于 `before`，所有 staging 清理。**rollback 的验证锚点是 header 中完整 pre-run 快照（含路径不存在状态与 overwrite 的无关旧文件字节摘要），不是补丁的 baseSet**：例如 `--output /new/out.jar` 运行前目的地无文件，回滚验证“out.jar 不存在”；`--overwrite` 恢复旧文件原字节；`--allow-mixed` 恢复到运行前混合状态。额外核对 header.preSnapshotDigest 与逐资源 `before` 一致。
- **roll-forward**：所有 artifact 的集合摘要等于 header.targetSet.digest 且 raw/logical 与资源 `after` 一致；sidecar 等于 `after`；暂存/备份清理。
- 若任一资源无法到达一致终态（磁盘满、权限丢失、文件被外部修改）：不删除 journal/备份/staging，输出 `NAP-RECOVERY-CONFLICT` 或 `NAP-RECOVERY-IO`，退出 3，保持证据供人工处理；该情形不属于进程崩溃恢复保证，但绝不被静默当作成功。恢复流程本身可重复执行（幂等）。

`--in-place` 的额外限制：

1. 目标必须是普通文件，且不是符号链接（`--follow-symlinks` 才解析）。
2. 目标是当前运行工具的 code source，或 `nop-cli` 宿主 jar → 拒绝 `NAP-SELF-PATCH`（`--allow-self-patch` 才继续，且 Windows 上通常仍会被锁）。
3. 在持锁后对每个目标做独占打开探测；被其他进程占用 → 拒绝 `NAP-TARGET-LOCKED`，建议先停止应用。
4. 运行期间备份保存在 `<backup-dir>`（缺省 `<destination-root>/.nop-artifact-patch/backup/<run-id>/`）；`Finished` fsync 后备份与 journal 一起清理，不提供成功后的事务回滚，见 §7.5。
5. 不跟随硬链接、不覆盖目录、不跨文件系统移动（暂存区必须与目标同根）。

跨平台说明：POSIX 的 `apply.lock` 是 advisory，Windows 文件锁会阻止替换；工具在锁内读取并探测，但不能阻止非协作进程改动已打开文件。恢复判定以实际摘要和备份为准，冲突时拒绝覆盖。

### 7.7 Sidecar

对每个目标 artifact 的最终路径，识别相邻的 `<name>.sha256`、`.sha1`、`.md5`（只处理已存在的 sidecar；不凭空虚造新 sidecar）：

| 策略 | 行为 |
|---|---|
| `update`（默认） | 重算对应摘要，保留原文件格式（只替换首个 token；纯哈希文件写小写 hex + 换行）；写出完整 after 字节到暂存区 |
| `keep` | 不进入事务、原样保留，并告警“可能过期” |
| `delete` | 作为受管资源进入事务；`after=null`，提交阶段删除 |

sidecar 的 before 是**原文件完整字节**，由 `Prepared` 阶段的备份保存（`backupPath`）并记录其 SHA-256；因此 `update` 能恢复原格式，`delete` 能恢复被删文件。不能只靠文件名或新 jar 重建旧 sidecar。每个 sidecar 独立经历 `Planned → Prepared → Committing → Committed`（失败回滚同 §7.6），jar 与 sidecar 的不一致窗口由 journal 恢复覆盖。Maven 仓库中的 `_remote.repositories`、`maven-metadata-*.xml` 不触碰。

### 7.8 幂等与部分状态

- 同一 patch 重复应用：全部 `ALREADY_APPLIED` → 退出 0，不写（exact 模式 raw 不同 → `CONFLICT_EXACT` 退出 1，见 §7.2）。
- 一部分已应用、一部分待应用且无 journal：`--allow-mixed` 才继续；否则退出 1 并提示这是上次中断的残留，建议用 journal 恢复或重新部署。`--allow-mixed` 不绕过 `CONFLICT`/exact 错误。
- 存在未完成 journal：任何非 `recover` 的应用命令先退出 3，不继续；`recover --dry-run` 只报告计划。
- 应用后立即重建：对同一 base 与输出 apply 结果再次 `create`，所有顶层 artifact 的 `ops` 应为空数组（空 diff）；外部签名/布局规范化不引入额外差异，作为自校验。

### 7.9 后置校验

对每个输出 artifact：

1. `containerLogical == target.logical`（必须）；`target.raw` 与输出 raw 不一致在 exact 模式为失败，在 logical 模式告警。
2. 若仍有签名文件：用 `JarFile(file, verify=true)` 验证所有条目；失败即回滚。若 base 有签名、输出无任何签名文件，说明补丁已显式去除签名，告警而非失败。
3. 布局只读校验（Spring Boot 索引、manifest 引用、多版本、`Class-Path`、`Bundle-ClassPath`、目标布局与检测一致）；`unknown` 布局在 `--strict-layout` 下拒绝。
4. 无重复条目、无非法路径、manifest（若存在）第一条。

对整个集合：重算 `targetSet.digest`（含顶层部署映射）并比对；校验每个顶层 artifact 的最终路径与集合映射一致。

### 7.10 失败语义

- output 模式：默认不覆盖已有内容；`--overwrite` 时同样先备份旧文件并纳入 journal。失败/崩溃回滚后目标目录不出现半成品或丢旧文件；暂存区与 journal 在成功后清理，失败时保留诊断信息。
- in-place 模式：退出 3，journal 必须保留；在 `recover` 成功前不宣称完成。磁盘耗尽/权限丢失等外部不可恢复故障保持证据并退出 3，不自动删除 journal。
- 任何摘要不匹配都以 `1` 退出；用法错误 `2`；需要恢复/提交中断 `3`；信任/布局策略拒绝 `4`；`--dry-run` 使用同一映射但不写入目的地。

### 7.11 流式与惰性读取契约

**内存上界与容器/条目/载荷大小无关**：任何阶段不得把整个 jar、整个条目、整个 blob 或全部嵌套子容器字节放入堆；常驻内存为 O(条目元数据) + O(清单) + O(流缓冲)，其中元数据是 `路径 → 摘要/大小/方法` 的索引。正常配置下（源码可用 `Files.readAllBytes(Files)` 只允许用于清单、签名信封等有 `MAX_*` 限额的小对象，禁止用于 jar 文件、条目载荷、blob）任何流式路径不得出现 `readAllBytes` 读取容器/载荷。

- **`BlobStore` 抽象**：`exists(digest)`、`size(digest)`、`openStream(digest)`（可重复打开）、`copyTo(digest, OutputStream)`、`verifyOnOpen`。读端以补丁容器的 `ZipFile` 随机访问条目为后端（`blobs/<aa>/<sha>` 直接流式打开）；写端（create/merge）以磁盘上的内容寻址暂存目录为后端（blob 落成暂存文件，不驻留 `byte[]`）。补丁容器读取端对 blob 的 SHA-256/大小校验惰性执行：首次打开时流式校验（或在完整预检中流式全量校验一遍但不保留字节），不被引用的元数据仍按 manifest 规则拒绝。
- **身份扫描流式**：`JarScanner` 逐条目以计数流更新 SHA-256（`scanNested` 将嵌套容器抽到临时文件——磁盘而非堆——扫描后删除）；目录扫描以 `DigestInputStream` 逐文件流式摘要。`EntryRecord` 只存摘要/大小/方法，不存字节。
- **create 流式**：diff 决策只用条目元数据与压缩大小；体积估算用流式 deflate 计数器（或目标条目已知的压缩大小），不为估算把 blob 读进堆。`target.raw` 由流式文件摘要得出；`target.raw` 重放（§3.5/§6.6）以流式输出到暂存文件并在写完成后计算摘要，**不把回放字节留在内存**；嵌套子 artifact 的重放产物以临时文件路径（`Map<path, Path>`）传递给父级，父级流式写入后删除。
- **apply 流式**：`splice` 从 `ZipFile` 输入流逐条拷贝到 `ZipOutputStream`，`replace`/`add` 从 `BlobStore.openStream` 流式写入（替换/新增的 DEFLATED 条目用流式 writer，不预先缓冲）；`nested` 子 artifact 递归物化到临时文件再流式写入父级，父级用 `Map<path, Path>` 而非 `Map<path, byte[]>`。`STORED` 条目按 §7.4 两遍流式（第一遍计算 size/CRC，第二遍写出；若来源本身已带 CRC/size 元数据可直接使用），绝不整体缓冲。
- **补丁容器读写流式**：reader 以 `ZipFile` 随机访问；writer 从 `BlobStore` 流式写入 blob 条目（定义压缩级别；内容寻址去重不变）；manifest 与签名信封在限额内可整体驻留。合并/生成中的 blob 始终由暂存目录承载。
- **目录流式**：`DirScanner` 流式哈希每个文件；`DirSplicer` 以文件拷贝/流式写入暂存树，不读整文件进堆；目录树中的嵌套归档按上述归档流式路径处理。
- **元数据内存**：清单（≤ `MAX_MANIFEST_BYTES`）与条目表（≤ `MAX_ENTRIES`）驻留；若条目数极大，允许将条目表落为磁盘排序索引，格式不变。**验收**：在受限堆（如 `-Xmx256m`）下处理 GB 级容器/单条目（合成或真实大文件）不得 OOM；静态检查生产热路径不得用 `readAllBytes`/`ByteArrayOutputStream` 承载容器或载荷；测试以一次性/慢速流验证惰性打开与校验时机。

---

## 八、安全模型

### 8.1 资产与信任边界

受保护资产：部署产物的完整性与一致性、操作者机器（路径逃逸/解压炸弹）、patch 的真实性、升级的可回滚性。

信任边界：

- **不可信**：patch 文件（manifest、blob、签名信封的字段）、被 patch 的 jar 中的条目名与内容、文件系统上的符号链接/并发写入者。
- **有条件可信**：base jar（只读；内容由摘要校验）、输出目录（受锁保护）、签名公钥（由操作者带外提供）。
- **可信输入**：操作者给出的 `--expect-set-digest`、公钥文件、CLI 选项。

工具不是沙箱：它保证路径、限额、摘要与事务，不保证签名者的意图，也不执行被 patch 的代码。

### 8.2 威胁与缓解

| 编号 | 威胁 | 缓解 | 残余风险 |
|---|---|---|---|
| T1 | 恶意 patch 注入/替换类 | 签名验证；`--expect-set-digest` 钉定最终内容；`--dry-run` + `inspect` | 签名者作恶；操作者未钉定 |
| T2 | 路径逃逸（zip-slip） | 从不按条目名落盘；artifact 路径来自 manifest 但经规范化与根目录 containment；拒绝 `..`/绝对路径/反斜杠 | 目标根内部的合法路径被覆盖（由 artifact 列表与 set 摘要约束） |
| T3 | 解压炸弹 | 计数流；条目数/单条/总量/压缩比/深度限额；不信任 header 大小 | 合法的大 patch 被限额拒绝（可配置） |
| T4 | 重复条目混淆 | patch 与 jar 读取都拒绝重名 | 遗留工具生成的重复条目 jar 无法处理（明确报错） |
| T5 | manifest 炸弹 | 32 MiB、深度 64、只允许整数、拒绝重复键与尾随内容 | 复杂 JSON 的解析 CPU（有界） |
| T6 | blob 替换 | 路径由摘要派生；解压后重算摘要；长度校验 | SHA-256 碰撞（假设不可行） |
| T7 | TOCTOU（base 在读取后被改） | 先取得目的地独占锁，再读取 base 快照；构建、提交均基于快照；不重新读取活动 base | 非协作进程硬改仍由快照隔离保证输入一致；实际替换冲突走恢复 |
| T8 | 自 patch / 运行中 jar | code source 比较；独占打开探测；Windows 锁拒绝 | `--allow-self-patch` 时的用户自担风险 |
| T9 | 降级/回滚攻击 | target set 钉定；artifact 元数据可读；操作者对版本负责 | 工具不做版本策略 |
| T10 | 签名剥离/伪装 | 剥离只在 `create --strip-signatures` 显式发生并成为 ops；apply 只验证剩余签名；patch 签名存在但无公钥默认拒绝 | 用户显式选择 strip 或 `--trust-patch` |
| T11 | 符号链接/硬链接逃逸 | 默认拒绝目标为链接；输出根 containment；暂存与目标同文件系统 | 需要 `--follow-symlinks` 的部署形态 |
| T12 | 进程崩溃导致半状态 | journal 状态机 + 实际摘要核对 + 备份 + 恢复模式；不能收敛时保留证据退出 3 | 外部不可恢复故障（磁盘满/权限）仍需人工，明确不在 G4 保证内 |
| T13 | 合并时混入恶意中间 patch/旧签名冒充 | merge 在实际 base 上顺序应用并验证每一步；最终重新 diff、重算摘要与 target.raw；丢弃输入签名与中间 blob | 操作者需对新合并包签名；未签名按无签名策略处理 |
| T14 | dry-run 误报为“已写入/可提交” | dry-run 不写目的地、不持持久锁；输出 `dryRun:true` 与 `wouldWrite`；真实 apply 在锁内重新完成全部校验 | 读取与真实提交之间的竞态只能由真实 apply 的锁与校验兜底 |

### 8.3 签名与信任锚

签名信封（包内路径为 §4.1 所列的 `patch-signature.json`，canonical JSON；其字节也受 `formatVersion` 约束）：

```json
{
  "algorithm": "Ed25519",
  "format": "nop-artifact-patch-signature",
  "keyId": "<64 位小写 hex>",
  "signature": "<Ed25519 64 字节签名的标准 Base64，带 padding>",
  "version": 1
}
```

- **v1 唯一算法为 Ed25519**（JDK 15+ 内置，RFC 8032），`algorithm` 必须精确为 `"Ed25519"`；未知/其他算法一律拒绝 `NAP-SIGNATURE-ALGORITHM`（不尝试协商或降级）。
- `keyId = lowercaseHex(SHA-256(DER SubjectPublicKeyInfo))`（完整 64 hex）；验证时重算公钥的 `keyId` 必须与信封相等，不等即 `NAP-SIGNATURE-KEY-ID`。公钥文件为 PEM `PUBLIC KEY`（SubjectPublicKeyInfo）；私钥文件为 PEM `PRIVATE KEY`（PKCS#8）。
- 信封对象必须**只有** `algorithm`、`format:"nop-artifact-patch-signature"`、`keyId`、`signature`、`version:1` 五个字段（无 `x-` 扩展）；Base64 为标准字母表、带 `=` padding、解码后恰好 64 字节。
- **被签名输入**覆盖领域分隔符、manifest、全部信封元数据（不含 `signature`）：
  `signedInput = UTF8("nop-artifact-patch-signature-v1") || 0x00 || u32be(len(manifestBytes)) || manifestBytes || canonicalJson(envelopeWithoutSignature)`。
  其中 `envelopeWithoutSignature` 为除去 `signature` 后按 §4.2 规范化的四字段对象；`canonicalJson` 不带结尾换行。任何字段/算法/keyId/version 改动都会使验签失败。
- `sign` 命令：`sign <in.nap> --key <private.pem> -o <signed.nap> [--force] [--dry-run? 不支持]`；保留原 manifest 字节，重写/替换签名信封（同一时间只允许一个信封，不支持多签），输出新包。`create`/`merge` 可给 `--sign-key <private.pem>` 在输出时直接签名（等价于生成后运行 sign）。输入包已有签名时，`create` 重打包不继承；`merge` 不继承。
- 公钥分发不在本工具范围内；文档必须明确“从可信渠道获得公钥”。未签名 patch 不得宣称“防篡改”，只能宣称“内容与带外钉定摘要一致”。

信任判定（按顺序；先检查 patch 是否带签名信封）：

| # | 签名是否存在 | `--verify-key` | 钉定摘要 | 默认结果 | `--require-signature` |
|---|---|---|---|---|---|
| 1 | 有 | 提供 | 任意 | 必须验签成功；失败拒 4 `NAP-SIGNATURE-INVALID`/`NAP-SIGNATURE-KEY-ID`；成功则 `signature=verified` | 同左 |
| 2 | 有 | 未提供 | 任意 | **拒绝 4 `NAP-SIGNATURE-UNVERIFIED`**；只有显式 `--trust-patch` 才按无签名包处理（`signature=ignored` + 警告） | 拒绝 4 |
| 3 | 无 | 任意 | 无 | output 允许（警告 `unsigned`）；`--in-place` 拒绝 4 `NAP-UNTRUSTED-PATCH`；`merge` 允许（但输出未签名，需后续签名） | 拒绝 4 |
| 4 | 无 | 不适用 | 有 | `--expect-set-digest`/`--expect-manifest-digest` 匹配时：output 与 `--in-place` 允许（`pinned`）；不匹配拒 1 `NAP-EXPECT-DIGEST-MISMATCH`。`--require-signature` 仍需签名，拒 4 | 拒绝 4 |

- `--trust-patch` 只把“有签名但无公钥”或“无签名且无钉定”的 in-place 明确降级为操作者承担；它不能绕过验签失败（第 1 行）。
- `--in-place` 在默认情况下需：`--verify-key` 验签成功，或 `--expect-set-digest`/`--expect-manifest-digest` 匹配；二者皆无则需 `--trust-patch`（显著警告）。`--require-signature` 下只有第 1 行可允许 in-place。
- `--expect-set-digest` 钉定 target 内容 + 部署映射（§4.4）；`--expect-manifest-digest` 钉定 canonical manifest 全部声明（含 base、ops、blob 清单）。钉定摘要必须由可信渠道给出。

### 8.4 限额默认值

| 限额 | 默认 |
|---|---|
| patch 文件 | 8 GiB |
| manifest | 32 MiB |
| JSON 深度 | 64 |
| patch 条目数 | 200,000 |
| artifact 数 | 10,000 |
| op 数 | 1,000,000 |
| 单 blob 未压缩 | 1 GiB |
| blob 总未压缩 | 16 GiB |
| 单条目压缩比 | 1000 : 1 |
| 嵌套深度 | 4 |
| 条目路径长度 | 4096 字节 |

限额可由实现配置下调；上调必须显式且记录在帮助文本中。读取端永远使用计数流，不以 header 声明为准。

### 8.5 不承诺

- 不验证签名者的意图或 patch 的业务语义；只验证“内容等于声明的 target”。
- 不防止有权限的操作者做任意修改；journal 与备份是恢复手段，不是审计。
- 不抵御 SHA-256 碰撞或私钥泄露。
- 不隔离被 patch 的代码：应用是否安全运行由应用自身与部署环境决定。
- 不做网络获取，因此不解决 patch 来源的真实性；来源由带外渠道与签名/摘要钉定解决。

---

## 九、CLI 契约

### 9.1 命令树

```text
nop-artifact-patch [global-options] <command>

jar inspect <jar> [--json] [--nested-depth N]
jar build   --layout plain|spring-boot-jar|spring-boot-war
            --classes <dir> [--lib <dir>]... [--resources <dir>]...
            --manifest <file> -o <jar> [--stored] [--keep-directories]
jar rebuild <jar> -o <jar> [--canonical] [--stored]

create  (--base <jar> --target <jar>
        | --base-tree <dir> --target-tree <dir>
        | --base-dir <dir> --target-dir <dir>)
        -o <patch.nap> [--force] [--dry-run] [--no-recursive] [--allow-larger]
        [--strategy-config <file>] [--stored]
        [--fix-derived] [--strip-signatures] [--drop-layers] [--sign-key <pem>]

apply   <patch.nap> (--base <jar> --output <jar>
                    |--base-dir <dir> --output-dir <dir>
                    |--base-dir <dir> --in-place)
        [--verify logical|exact] [--dry-run] [--allow-mixed] [--overwrite]
        [--verify-key <pem>] [--require-signature] [--expect-set-digest <hex>]
        [--expect-manifest-digest <hex>] [--trust-patch]
        [--sidecars update|keep|delete] [--backup-dir <dir>] [--json]

merge   (--base <jar> | --base-dir <dir> | --base-tree <dir>) -o <merged.nap> [--force] [--dry-run]
        [--verify logical|exact] [--strategy-config <file>]
        [--verify-key <pem>] [--trust-patch] [--sign-key <pem>]
        <patch.nap>...                        # 按列出顺序应用

sign    <patch.nap> --key <private.pem> -o <signed.nap> [--force]

verify  <patch.nap> [--base <jar>|--base-dir <dir>] [--verify-key <pem>]
        [--expect-set-digest <hex>] [--expect-manifest-digest <hex>] [--json]
inspect <patch.nap> [--json] [--group-by artifact|extension|nop-layer]
recover --journal <file> [--rollback|--roll-forward] [--dry-run] [--json]
```

`--verify-key` 可重复给出多个可信公钥（`keyId` 唯一匹配）；`--expect-set-digest` 等钉定选项在 `apply`/`verify` 可用；`--sign-key` 仅生成新包时使用（输出到 `-o`，不覆盖输入）。所有 `-o` 目标已存在时没有 `--force` 即拒绝 `NAP-OUTPUT-EXISTS`。

### 9.2 全局选项

`-h/--help`、`-V/--version`、`--json`、`--quiet`、`--verbose`、`--no-color`、`--limit-*`（§8.4 的子集）。

### 9.3 退出码

| 码 | 含义 |
|---|---|
| 0 | 成功（含 `already-applied`） |
| 1 | 校验或运行失败：base/target 不匹配、blob 缺失、IO 错误、布局校验失败 |
| 2 | 用法错误：未知命令/选项、缺少目的地、互斥选项 |
| 3 | 需要恢复：存在未完成 journal，或提交中断 |
| 4 | 策略拒绝：签名/信任不满足、布局不支持、目标被锁或为自 patch |

细节错误用稳定错误码表达（`NAP-*`），退出码只是粗分类。

#### 9.3.1 错误码注册表

代码级 SSOT 为 `nop-artifact-patch-core` 的 `io.nop.artifactpatch.core.ArtifactPatchErrors`；下表与该类必须双向同步（任何一侧新增/改名，同任务内更新另一侧）。错误码前缀统一为 `NAP-`，更名前旧前缀的错误码不做运行时兼容。

| 分组 | 错误码 |
|---|---|
| 条目/容器 intake（§3.3） | `NAP-ENTRY-NAME-INVALID`、`NAP-ENTRY-PATH-UNSAFE`、`NAP-ENTRY-DUPLICATE`、`NAP-NESTED-INVALID` |
| 限额（§8.4） | `NAP-LIMIT-DEPTH`、`NAP-LIMIT-DEPTH-JSON`、`NAP-LIMIT-ENTRY-SIZE`、`NAP-LIMIT-TOTAL-SIZE`、`NAP-LIMIT-RATIO`、`NAP-LIMIT-ENTRY-COUNT`、`NAP-LIMIT-PATH`、`NAP-LIMIT-MANIFEST`、`NAP-LIMIT-PATCH`、`NAP-LIMIT-PATCH-GROWTH`（§6.5 patch 未显著小于 target 时默认拒绝） |
| canonical JSON / schema（§4.2/§4.6） | `NAP-JSON-DUPLICATE-KEY`、`NAP-JSON-NUMBER`（一码覆盖非整数/指数/超 64-bit）、`NAP-JSON-INVALID`、`NAP-SCHEMA-UNKNOWN-FIELD`、`NAP-SCHEMA-INVALID` |
| manifest 不变量（§4.3） | `NAP-MANIFEST-INVARIANT`、`NAP-HEX-INVALID` |
| 路径所有权（§4.3 不变量 2 尾、§7.3） | `NAP-PATH-COLLISION`、`NAP-PATH-RESERVED`、`NAP-PATH-OWNERSHIP-CONFLICT` |
| blob（§4.5） | `NAP-BLOB-MISSING`、`NAP-BLOB-ORPHAN`、`NAP-BLOB-DIGEST-MISMATCH`、`NAP-BLOB-SIZE-MISMATCH` |
| base/target 校验（§3.5） | `NAP-BASE-REBUILT`、`NAP-TARGET-RAW-MISMATCH`、`NAP-WRITER-UNVERIFIABLE`、`NAP-DIGEST-MISMATCH`、`NAP-RAW-DIGEST-MISMATCH`（警告级）、`NAP-RAW-NOT-INPUT`（信息级，§6.6 重放 raw ≠ 输入 target raw 时报告） || 目的地/输出（§6.1、§7.3） | `NAP-OUTPUT-EXISTS`、`NAP-DEST-LOCKED`、`NAP-TARGET-LOCKED`、`NAP-SELF-PATCH`、`NAP-IO-FAILED`（信息级 IO 失败，退出 1） |
| journal / 恢复（§7.5/§7.6） | `NAP-JOURNAL-INVALID`、`NAP-RECOVERY-CONFLICT`、`NAP-RECOVERY-IO` |
| merge（§12） | `NAP-MERGE-CONFLICT`、`NAP-MERGE-MAPPING-CONFLICT` |
| 策略配置（§6.4） | `NAP-POLICY-VIOLATION`、`NAP-STRATEGY-INVALID` |
| 布局（§5.2/§5.3/§5.5） | `NAP-CLASSPATH-AMBIGUOUS`、`NAP-LAYERS-AMBIGUOUS`、`NAP-LAYOUT-INVALID` |
| 签名/信任（§8.3） | `NAP-SIGNATURE-INVALID`、`NAP-SIGNATURE-KEY-ID`、`NAP-SIGNATURE-UNVERIFIED`、`NAP-SIGNATURE-ALGORITHM`、`NAP-SIGNATURE-ENVELOPE`、`NAP-UNTRUSTED-PATCH`、`NAP-EXPECT-DIGEST-MISMATCH` |
| jar 内容签名（§5.6） | `NAP-SIGNATURE-BROKEN` |

### 9.4 JSON 输出

所有命令支持 `--json`；stdout 只输出一个 JSON 文档，日志/进度走 stderr。

```json
{
  "command": "apply",
  "errors": [],
  "ok": true,
  "result": {
    "artifacts": [
      {"id": "root", "state": "applied", "targetLogical": "..."}
    ],
    "targetSet": {"count": 1, "digest": "..."}
  },
  "warnings": [
    {"code": "NAP-RAW-DIGEST-MISMATCH", "message": "content matches; serialization differs"}
  ]
}
```

错误对象：`{"code":"NAP-...","message":"...","artifact":"...","path":"...","expected":"...","actual":"..."}`。`message` 为英文；CLI 文本模式可本地化。

### 9.5 透传规则

`nop-cli` 中是 `CliArtifactPatchCommand`：

- `@CommandLine.Unmatched` 收集全部参数；
- 调用 `NopArtifactPatchMain.run(String[])` 返回 int，**绝不调用 `main` 或 `System.exit`**；
- 不初始化自己的 VFS/IoC；宿主 `nop-cli` 已完成初始化；
- 注册进 `MainCommand.subcommands`（[MainCommand.java:14-40](../../../nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/MainCommand.java)），模式与 `CliFindCommand`/`CliRgCommand` 一致（[nop-find 01-architecture.md:159-187](../nop-find/01-architecture.md)）。

独立 CLI 的 `main` 才允许 `System.exit`，且只由 `main` 调用。

### 9.6 stdout / stderr / 日志

- stdout：人类结果或 `--json` 的单个 JSON 文档；不输出日志。
- stderr：警告、进度、错误消息、`--verbose` 细节。
- 独立 CLI 自带 logback 配置，root 级别 ERROR 且只到 stderr；嵌入 `nop-cli` 时使用宿主的 jboss-logmanager 绑定。
- 不输出 Java 堆栈作为用户消息；`--verbose` 才附带堆栈。

---

## 十、模块边界与契约

### 10.1 模块落位

```text
nop-tools/
  pom.xml                                  # 注册 nop-artifact-patch 子模块组
  nop-artifact-patch/
    pom.xml                                # 聚合父（与 nop-find 同形）
    nop-artifact-patch-core/               # 纯 Java 库：零 Quarkus/IoC/DB 依赖
    nop-artifact-patch-cli/                # 独立 CLI：picocli + core
nop-runner/nop-cli-core/                   # 新增 CliArtifactPatchCommand + 注册 + 依赖 cli
```

- 运行基线 JDK 21（与根 `maven.compiler.release=21` 一致），不引入 FFM；可用 `java.util.zip`、`java.security`、`java.nio`。
- `core` 不依赖 `nop-cli-core`、Quarkus、`nop-core` 的 VFS/IoC；可以使用 `nop-commons` 的摘要/IO 基础或直接 JDK API，避免把 Nop 运行时变为 patch 的读取前提。优先零运行时依赖，便于嵌入构建工具。
- CLI 是自包含可执行 jar（与 `nop-ib`/`nop-find-cli` 一致的独立入口）；它不进入应用发布模块的 runtime classpath。
- `nop-cli-core` 已依赖 `nop-cli` 生态，加 `nop-artifact-patch-cli` 不引入新的重型依赖面（core 纯 JDK）。

### 10.2 core 对外契约

核心对象（名称是契约，不是实现要求）：

| 对象 | 职责 |
|---|---|
| `ArtifactPatchContainerReader` / `PatchContainerWriter` | `.nap` 结构读写、限额、canonical JSON、路径安全 |
| `LogicalDigester` | `nop-jar-logical-v1`：条目与容器逻辑摘要、集合摘要 |
| `JarScanner` | 读取任意 jar 为 ContainerView：规范化、嵌套递归、限额计数 |
| `JarSplicer` | splice/canonical 写入：流式复制、STORED/DEFLATED、时间/顺序策略 |
| `LayoutPolicy` SPI | §5.7；内置 `plain`、`spring-boot-jar`、`spring-boot-war` |
| `PatchCreator` | §6 的 diff、策略选择、bundle 写出 |
| `PatchApplier` | §7 的预检、重建、事务提交、恢复 |
| `PatchVerifier` | 签名、摘要、结构与自校验（只读） |
| `RecoveryJournal` | §7.5 状态机持久化与恢复 |
| `PatchMerger` | §十二：在 base 上顺序应用输入 patch、冲突检测、重 diff 输出 |
| `PatchSigner` | Ed25519 分离签名生成/验证（`sign`） |
| `DryRunPlan` / `DryRunReport` | §十一：只读检查与临时区仿真，返回 wouldWrite/written |

错误模型：核心抛出带稳定错误码的单一异常类型（如 `ArtifactPatchException`），错误码位于 `NAP-*` 命名空间；CLI 映射退出码。禁止静默吞掉 I/O 或校验失败。

### 10.3 与 Nop 工具链的关系

| 工具 | 关系 |
|---|---|
| `nop-cli` | `artifact-patch` 子命令透传；不参与 core。 |
| `nop-ib` | 不依赖；未来可作为“构建产物发布”的消费方（不进入本设计）。 |
| `nop-commons` 摘要/压缩 | 可复用摘要工具；但 patch 格式规范自持，不绑定其内部行为。 |
| `nop-git` | 无关：jar patch 不是 git patch；命名的 “patch” 仅指产物差异包。 |
| `nop-plugin` | 插件缓存的 `.sha256` sidecar 语义可参考（§7.7）；运行时加载不在 scope。 |
| `nop-core` 的 `IZipTool` | v1 不直接在现有 `IZipTool` 上扩展：其 `ZipOptions` 没有压缩方法、size/CRC、canonical 顺序，并且 `JdkZipInput.unzipToDir` 直接按条目名落盘（[JdkZipInput.java:40-51](../../../nop-kernel/nop-core/src/main/java/io/nop/core/resource/zip/JdkZipInput.java#L40-L51)），不满足安全与确定性契约。若后续共享，需先扩充该抽象并审计消费者。 |

### 10.4 测试契约（摘要）

测试分类，作为各波验收门：

1. **身份确定性**：同一内容经重排、重压缩（DEFLATE/STORED）、改时间、增删目录条目后 `containerLogical` 与 `entryLogical` 不变；`--stored` 下 `fileRaw` 不变。
2. **差分正确性**：patch 应用到每个真实样本后，`target.logical` 与 `targetSet.digest` 成立；抽取条目逐项与 target 比较；`apply` 后再 `create` 得空 diff。
3. **安全对抗**：zip-slip、重复条目、zip bomb、超深嵌套、超大 manifest、重复 JSON key、非整数数字、未知关键字段、替换 blob、坏签名、缺公钥、符号链接目标、被锁目标、自 patch。
4. **崩溃恢复**：在 journal 每个转换点注入崩溃后恢复，断言集合等于全旧或全新、sidecar 与 jar 一致。
5. **格式与签名向量**：共享 fixture 套件（合法 plain/nested/replace-all/空 diff/合并样例 + 逐类非法反例）与 canonical 字节/manifest 摘要/签名测试向量，独立实现必须逐字节一致。
6. **合并与 dry-run**：串行链、独立批次、嵌套/不可穿透 replace-all、重复应用幂等、冲突拒绝、中间 blob/旧签名去除；dry-run 在目的地树前后快照完全一致（无 staging/journal/lock/sidecar），结果与真实 apply 一致。

---

## 十一、dry-run 检查契约

### 11.1 支持矩阵

| 命令 | `--dry-run` | 检查与仿真范围 |
|---|---|---|
| `create` | 支持 | 读取 base/target，按选项形成 effective target，计算 diff 与策略，执行 target.raw 重放和完整自校验；不写 `-o`（仍需校验 `-o` 存在性/`--force` 规则并报告）。 |
| `apply` | 支持 | 结构/信任/签名、base 快照匹配、完整重建（含 nested、布局只读校验、签名验证与 exact raw 校验）、sidecar 预测；不写目的地。 |
| `merge` | 支持 | 在临时工作区完整执行所有输入 patch 的顺序合成、冲突检测、重新生成并自校验合并 patch；不写 `-o`。 |
| `recover` | 支持 | 读取 journal 与当前文件实际摘要，输出将执行的 rollback/roll-forward 资源和动作；不写任何文件、不取持久锁。 |
| `verify` / `inspect` / `jar inspect` | 不适用 | 本身只读。 |
| `sign` / `jar build` / `jar rebuild` | 不支持 | 用法错误 `2`（纯生成命令；输入检查用 `jar inspect`/`verify`）。 |

### 11.2 通用语义

1. **零目的地写入**：`--dry-run` 不得写入或创建：base 文件、目标/输出文件或目录、sidecar、journal、锁文件、备份、目的地内的 staging。允许在**目的地之外**的私有临时目录（权限仅当前用户，退出时 finally 清理并删除）完成重建/仿真。不得调用真实提交路径；所有文件替换操作被禁用。
2. **完整检查**：必须执行与真实命令相同的解析、限额、schema、信任判定、签名、摘要、重建、布局校验、exact raw 检查和后置校验；不允许用“只查 manifest 头”的浅检查冒充 dry-run。任何在真实 apply 中会导致 1/3/4 的校验错误，在 dry-run 中返回同一退出码与同一错误码。
3. **目的地预检（只读）**：
   - `apply --dry-run` 读取目的地状态：目标存在性与 `--overwrite` 规则、自 patch、符号链接、是否已有未完成 journal（有则退出 3）、已存在的 `apply.lock` 是否可无阻塞探测到被持有（若锁文件不存在则**不得创建它**；因此无法发现尚未加锁的并发者——这是明确的 TOCTOU 残余风险，真实 apply 在锁内重新校验）。
   - `create`/`merge --dry-run` 检查 `-o` 是否存在/是否需 `--force`，但不创建/覆盖。`recover --dry-run` 不取持久锁、不做恢复。
4. **状态与幂等**：`apply --dry-run` 按 §7.2 预测每个资源的 `already-applied` / `needs-apply` / `new` / `conflict`；若真实执行将全部已应用，则 dry-run 退出 0 并报告 `predictedState=already-applied`。`recover --dry-run` 按 §7.6 的实际摘要判定逻辑输出每资源 rollback/roll-forward 动作；若判定冲突，退出 3 并报告 `NAP-RECOVERY-CONFLICT`，不修改任何文件。`create --dry-run` 输出 patch 大小估算、策略、ops 统计（不写字节）。`merge --dry-run` 输出合并后的 ops/大小估算。
5. **退出码**：复用 §9.3：0 = 完整检查通过且若立即真实执行、目的地保持 dry-run 观测状态时会成功；1 = 校验/状态冲突；2 = 用法；3 = 存在未完成 journal 或恢复计划冲突；4 = 信任/布局策略拒绝。dry-run 成功不是并发安全保证，输出中必须明确 `dryRun:true`。
6. **JSON**：所有支持 dry-run 的命令在 `--json` 输出顶层 `"dryRun": true`；`result.wouldWrite` 为计划动作数组 `[{"path","resourceType","action":"create|replace|delete|update|keep","before","after"}]`；`result.written` 恒为 `[]`；`result.predictedStates` 给出资源预测（apply）。真实执行时 `dryRun:false`，`result.written` 列出实际提交的资源，`wouldWrite` 可省略或等于计划。

### 11.3 验收

- 在包含已存在目标、sidecar、陈旧 lock 文件、在途 journal 的目录树前后做完整快照（文件列表、内容摘要、sidecar、mtime 允许读取 atime 变化）：dry-run 执行后除读访问时间外所有持久文件不变，且不出现 `.nop-artifact-patch` 下任何新文件。
- 对所有错误类别（损坏 blob、坏签名、无公钥、exact raw 不匹配、布局无效、在途 journal、目标锁）dry-run 与真实 apply 返回一致错误码与退出码（锁/并发类在无实际竞争时）。
- dry-run 成功结果与随后真实 apply 的逻辑结果一致（同一 base 与目的地状态），并证明 dry-run 没有绕过校验。

---

## 十二、多 patch 合并（merge）

### 12.1 语义

`merge` 把用户按顺序给出的多个 patch 合成一个等价于“从同一初始 base 依次应用这些 patch”的单 patch。v1 **要求提供实际 base 快照**（`--base <jar>` 或 `--base-dir <dir>`）并最终按实际字节重新 diff；不做无 base 的清单拼接。

```text
merge (--base <jar> | --base-dir <dir>) -o <merged.nap> [--force] [--dry-run]
      [--verify logical|exact] [--verify-key <pem>] [--trust-patch]
      [--sign-key <private.pem>]
      <patch1.nap> <patch2.nap> ...
```

1. 输入按命令行列出的顺序应用；顺序改变是不同语义，不自动排序。每个输入先按 §四校验结构/schema/限额，再按 §8.3 校验签名信任（有签名无 `--verify-key` 默认拒绝，除非 `--trust-patch`；无签名允许但告警）。
2. 把 base 复制到私有工作区。初始集合由 base 决定：单 jar 为根 artifact `root`（`path` 为 base 文件名）；`--base-dir` 为相对路径集合（顶层 `id = 规范化相对路径`，`path` 相同）。不存在自定义 id 映射；映射冲突按 `NAP-MERGE-MAPPING-CONFLICT` 拒绝。
3. 先按 §4.3 不变量 7 校验每个顶层 artifact：`ops:[]` 必须严格满足 `base == target`（raw/logical/layout 全相等，且 base 非 null）；声明了 target 变更却给空 ops 的输入在 schema/不变量校验阶段就被拒绝，绝不当作未触及。然后对每个**非空 ops 顶层 artifact**逐项作为一次状态迁移：
   - 解析当前工作区中该 `id`/`path` 的 artifact（不存在则 null），计算实际 `containerLogical` 与 `fileRaw`。
   - 若当前等于该 artifact 的 `base`（logical 相等；`--verify=exact` 还要求 raw 相等）→ 在私有工作区按 §7.4 应用其 ops，验证结果等于 target（exact 还要求 raw）。新建 artifact（`base:null`）要求当前不存在。
   - 若当前已等于 target（logical；exact 还要求 raw）→ 视为已被前序输入完成，幂等跳过该迁移（报告 `already-applied`），不重复写。
   - 若当前既不等于 base 也不等于 target → 冲突 `NAP-MERGE-CONFLICT`（退出 1，报告 artifact id/path 与三种摘要），**不覆盖**。
   - 已通过不变量校验的顶层 artifact 的 `ops` 为空（base 与 target 完全相同）只是该输入的“未触及”声明：不约束当前状态，也不重置前序输入对它的修改。这是独立批次并集成立的原因。
   - `path` 或 `id` 与工作区/其他输入冲突（同 id 不同 path、同 path 不同 id 且两者都有修改）→ `NAP-MERGE-MAPPING-CONFLICT`。v1 不支持删除整个顶层 artifact；畸形包按 schema 拒绝。
4. 嵌套 artifact 随其父容器变更执行；若前序 patch 对某嵌套条目做了整包 `replace`/`replace-all`，后序 patch 的嵌套迁移基于工作区实际重建后的 jar 验证 base 摘要，合法则继续，否则冲突——不需要也不可能直接拼接两段 ops。
5. 全部输入应用完后，最终工作区即合并目标状态。用 `PatchCreator` 以**原始 base 与最终工作区实际字节**重新计算 effective target 校验、diff、ops、`target.raw` 重放、集合摘要与 blob 集合；不是把输入 ops 拼接。因此：add 后 remove 折叠为净不变、连续 replace 折叠为一次 base→final、`replace-all` 之后可透明地产生新的最终 ops/整包替换、嵌套递归重新择优、未被最终状态引用的中间 blob 全部丢弃、`target.raw` 由最终构造器重新计算。
6. 合并输出是全新 patch：新 canonical manifest、新 `baseSet`（初始 base）与新 `targetSet`（最终工作区）。输入 patch 的签名信封**不复制**（不继承）；若提供 `--sign-key`，在写出前用新 manifest 生成新 Ed25519 签名；否则输出为未签名包并明确告警（调用方应按 §8.3 处理或运行 `sign`）。
7. `--dry-run` 执行上述完整流程并自校验合并包于临时区，但不写 `-o`；输出预估大小、ops 统计与 `wouldWrite`。
8. 写出：目标 `-o` 已存在且无 `--force` 拒绝；临时文件 + 原子移动，失败不留下半成品。

### 12.2 合并场景示例

| 输入（按顺序） | 结果 |
|---|---|
| P1: A→B；P2: B→C | 当前 B 匹配 P2.base → 合并为 A→C。 |
| P1 改 artifact X（Y 未触及）；P2 改 artifact Y（X 未触及）；两者 base 相同 | P1 后 X 变，P2 对 X 无 ops 不约束，Y 匹配其 base 并更新 → 合并为 X、Y 同时更新。 |
| P1: A→B；P2 也是 A→B | P2 的当前 B 等于 target → 幂等跳过，合并仍为 A→B。 |
| P1: A→B；P2: A→C（C≠B） | 当前 B 既不等于 base A 也不等于 target C → `NAP-MERGE-CONFLICT`。 |
| 含嵌套 jar 修改的 P1，含同一嵌套 jar 后续修改的 P2 | 在重建后的中间 jar 上校验 P2 base；合法则最终 diff 生成新的嵌套 ops/整包替换。 |
| 输入带旧签名 | 验签（若给 key/显式信任）后仅使用其声明与载荷；输出不含旧签名。 |

### 12.3 合并包验收

- 任意成功合并的 M 满足：`apply(M, base)` 的逻辑结果等于依次 `apply(P1..Pn, base)` 的最终逻辑结果，且 `targetSet.digest` 等于最终工作区；exact 模式下按 M 的 writerProfile 重放结果等于 M 的 target.raw。
- M 中 `blobs` 不包含仅被中间态引用且最终不需要的载荷；输入签名不出现于 M。
- 冲突测试（重叠改写、同路径不同 id、不同版本链、重复应用、嵌套替换与嵌套修改相交）均按上述错误码拒绝且不写 `-o`。

---

## 十三、拒绝了什么

| 候选方案 | 拒绝理由 |
|---|---|
| 只用整个 jar 的 SHA-256 | 重建/重压缩改变字节，内容相同的 jar 无法匹配；也无法表达条目级差异。 |
| 只用 `containerLogical`，不保留 `fileRaw` | 满足不了精确部署校验，也无法区分“逻辑相同但序列化不同”的升级。 |
| 逐文件 diff 但把嵌套 jar 当不透明文件 | Spring Boot 升级一个类会重写整个嵌套 jar；差异无法收敛，也无法逐个 lib 追踪。 |
| 二进制 delta 算法（bsdiff/zstd patch） | 引入外部算法/格式与跨版本可复现性问题；jar 条目本身已是压缩流。v1 不做；预留 opcode 由 `formatVersion` 演进。 |
| 用 Nop XDSL 作为 patch 清单格式 | `x:extends`/`x:gen-extends` 带来外部资源加载与 XPL 执行语义，对不可信 patch 是攻击面；且强绑定 Nop VFS/IoC。 |
| 复用 `IZipTool` 直接 unzip | 无压缩方法/size/CRC 控制，目录落盘不经路径校验，无法满足安全/确定性契约。 |
| 自动给 jar 重签名 | 需要私钥与外部签名流程，超出工具职责；默认拒绝破坏签名，显式 `strip` 是唯一可选行为。 |
| 修改 manifest `Class-Path`/`Bundle-ClassPath` 指向的路径 | 可能引入不安全的路径或改变已有契约；默认只校验，不自动改写。 |
| 默认 in-place 覆盖 | 无法保证全有或全无；用户需要显式 `--in-place` 并接受 journal/备份语义。 |
| 为 patch 内置 HTTP 下载/仓库解析 | 不解决信任问题，反而扩大攻击面与依赖；由调用方获取 patch 后带外验证摘要。 |
| 支持 Quarkus fast-jar / native image | 没有单一 jar 容器模型；强行只 patch 部分产物会留下不一致。 |
| 依赖 `nop-ib` 的构建模型/模块推断 | patch 的输入是最终产物，不应耦合源码构建图。 |
| 无 base 的纯清单 ops 拼接合并 | 无法验证中间产物真实字节、索引重写或 `replace-all` 之后的最终内容，容易产生不可用包；v1 合并必须给实际 base 并重新 diff/重算 target.raw。 |
| dry-run 只做浅层 manifest 检查 | 不能证明重建结果、布局与签名校验会通过；dry-run 必须在隔离临时区完成全量校验且不写目的地。 |

---

## 十四、风险与开放点

1. **Spring Boot 多版本兼容**：loader 目录与索引格式随 Boot 版本变化；`classpath.idx`/`layers.idx` 规则以官方规范为基线，但仍需真实样本矩阵（仓库现有 Boot 4.1.1、Boot 3.x、可执行 jar 有/无 layers、可执行 war 的 classpath.idx、lib-provided）验收。无法识别的属性组合/索引格式走 `unknown` 或 `NAP-LAYOUT-INVALID`，不猜测、不静默放行。
2. **重放 raw 的可复现边界**：`target.raw` 由本工具 `writerProfile` 从**实际 base 字节 + ops** 重放计算；默认 logical 模式允许 base 为逻辑等价但字节重建的 jar（此时 target.raw 可能不同，只告警），`--verify=exact` 要求 base 字节与声明一致，否则以 `NAP-BASE-REBUILT` 拒绝。跨 JDK 若不要求 exact，仍按 logical 校验；writerProfile 的实现须有跨平台字节测试向量。
3. **签名**：v1 默认拒绝生成破坏已有签名的目标，`create --strip-signatures` 是显式的去签名路径；不重签 jar。patch 自身只支持 Ed25519，密钥管理/公钥分发不在工具范围。
4. **Windows 文件锁与原子替换**：in-place/overwrite 可能因运行中的 JVM 持有 jar 句柄而失败；工具拒绝并提示停止应用。不支持原子 replace 时按“旧→backup，staged→final”两步，中间的缺失窗口由 journal/备份恢复，恢复以实际摘要核对。
5. **大 jar 的吞吐**：SHA-256 与 deflate/copy 两次扫描（STORED 需要 size/CRC）；目标为单 jar GB 级、分钟级，不承诺亚秒；流式与并行条目摘要可后续优化，格式不变。
6. **`classpath.idx` 与 `layers.idx` 的多义性**：无可靠 Maven 坐标或候选不唯一时无法唯一继承槽位/判断层归属；工具拒绝并要求 `create --fix-derived`（重建索引）或 `--drop-layers`（删除层索引），不猜测层名/顺序。war `lib-provided` 的索引归属首先由真实样本确定，未覆盖的变体按 fail-closed 处理。
7. **Delta 覆盖误报**：§5/§10 只报告，不做真实 Delta 合成；如果运行时 Delta 覆盖了被 patch 的路径，应用后的行为可能与预期不同，需发布流程结合报告判断。
8. **限额与合法大包冲突**：默认限额面向常规交付；超限时错误码明确给出触发项与当前值，便于调整，不静默跳过。
9. **合并需要实际 base 且不继承签名**：无 base 不能合并（明确收紧）；合并后的包必须由操作者选择重新签名或按无签名策略分发。独立批次合并仅允许对未触及 artifact 的状态差异保持宽容，被触及 artifact 的状态必须精确匹配 base 或已是 target。
10. **schema/fixture 是线格式冻结前提**：`nop-artifact-patch-manifest.schema.json` 与合法/非法 fixture、canonical/签名测试向量必须在实现前评审锁定；fixture 覆盖不足时不得宣称格式稳定。
11. **内存模型与流式**：实现必须遵守 §7.11——不得以 `byte[]`/内存 Map 承载整个容器、条目载荷、blob 或嵌套子容器；以 `readAllBytes` 读取 jar/载荷的生产路径在 GB 级容器或大单条目下必然 OOM。流式化不改变线格式与身份模型，但要求 `BlobStore`、两遍流式 STORED、临时文件承载嵌套子产物与惰性 blob 校验；验收以受限堆实测与静态门禁为准。

---

## 十五、与现有设计的关系

- [自完备设计](self-contained-design.md)：core 只用 JDK，不引入外部引擎，符合自完备约束。
- [nop-find 架构](../nop-find/01-architecture.md)：CLI 模块/透传子命令/退出码与 stdout 契约的同构先例。
- [nop-cli 与 lint 门禁](../../../docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md)：`nop-cli` 是 Quarkus uber-jar，启动成本高，因此 artifact-patch 以独立自执行 jar 为主入口，`nop-cli artifact-patch` 为便利透传。
- [nop-ib](../nop-incremental-build/05-nop-ib-engine-design.md)：独立工具、零 IoC 的模块化先例；本工具不与其耦合。
- [Delta 定制](../../../docs-for-ai/02-core-guides/delta-customization.md)：Nop 的资源覆盖机制；patch 只做产物级分发，不替代 Delta。
