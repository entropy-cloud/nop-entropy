# 2026-11-30 nop-ib 编译范围漏掉未跟踪新文件（服务侧 `scopeExpanded: 2` ↔ CLI `+222` 漂移）

## Problem

- cobol-simulator 工作树有 100+ 个未提交新增文件；`Storage.java`（已修改）调用拆分出的
  `StorageAssembler.java`（untracked 新文件）。
- 直接 CLI `ib check --paths …/storage/Storage.java` → `scope expanded: +222 working-tree file(s)`，
  编译通过。
- `ib-run check --paths …/storage/Storage.java --json` → `"scopeExpanded": 2`，javac 报假错
  `找不到符号 方法 ofScoped`（服务侧变为 `scopeExpanded: 6` 后仍报同类假错）。
- 两个通道走同一条 `CompileCommand.runCompile`、同一份 `.nop-ib/source-snapshot.json`，
  却得出不同范围。

## Diagnostic Method

- 先按「服务侧 git 采集只取 modified / 服务侧与 CLI 基线不同 / 服务侧裁剪算法更窄」三个假设查：
  快照实现（`SourceSnapshot`）已"去 git 化"，服务与 CLI 不经过 `GitChanges`；HTTP 层只把 args
  原样拼成 `[cmd, --json, …]` 交给 `NopIbMain.run`，**不存在服务侧特有范围算法**——三个假设全部排除。
- 直接证据 1：`.nop-ib/jobs/job-128.log` 的 payload 为 `"scopeExpanded":2` 且
  `failedModule:"cobol-interp"`；同一时刻快照里 `StorageAssembler.java` 记录 `{length:22434, mtimeMs:1796032850000, hash:706772…}`
  与磁盘 stat **完全一致** → 被 stat 预滤判为干净。为什么"从未编译过的新文件"会被记录成干净？
- 直接证据 2：`SourceSnapshot.scan` 在 `old == null`（未记录）时按"首跑无快照 = 全量重扫、逐个 hash 一次后落盘"
  处理——即**任何一次 `check`（哪怕只编译 2 个文件）都会把整棵树记为干净基线**；若该文件此前被记过
  再被改动（或被其它并发构建复基准），范围就取决于"谁先写过快照"。
- 直接证据 3：CLI 侧之所以"多出 222 个"，是因为一次性进程启动时快照记录与实际字节已不相等，
  mtime 预滤失效 → 全树重 hash → 脏集=全树；服务侧引擎在同一个快照上叠加了别人的落盘 → 脏集=2。
  同一棵树、不同快照历史 → 不同范围，这正是 owner 报告的漂移形态。
- 被排除：`-implicit:none`/`-sourcepath` 本身不是缺陷（是 javac 正确语义）；模型 stale 也不是（payload 中
  `fallback.required:false`）。

## Root Cause

1. **快照语义把"未记录"等同于"有基线"**：首次见到未记录文件即视为干净，落盘点又发生在成功编译
   之后——于是"改动尚未编译"的文件可被静默分级，变更集不是工作树内容的纯函数。
2. **范围缺乏引用补洞**：`--paths` 分支只有"命中模块 + 一层依赖模块的快照脏集"，没有源码级
   `import` 引用闭包；一旦快照把被引用的新文件判干净，javac（`-implicit:none`）就无法拾取它，
   产生"找不到符号"假错。两个通道只是在该洞上呈现不同快照历史。

## Fix

- `SourceSnapshot`：删除集按分级处理——记录哈希 = 当前字节（曾编译）才移出变更集；不一致（未编译）
  继续上报一次并在下一次成功落盘时分级（收敛性有测试钉）；`scan` 新增 `Entry.equalBytes` 与
  `pin`（服务侧/写侧显式复基准的单一入口）；删除集按扫描源根判定（不再按 module basedir 前缀）。
- `CompileCommand.expandScopeToWorkingTree`：新增 **源码级引用闭包**（`referenceClosure`/
  `passiveOnly`/`moduleSources`/`maskLiteralsAndComments`）——解析命中文件的 `import a.b.*` /
  `import a.b.Type`（遮蔽注释与字面量；仅出现在 import 行的类型视为被动、不拉文件），纳入同模块内
  被引用包的源文件，并在新纳入文件上做不动点扩展；结果并入 `scopeExpanded` 口径。
- `Commands.status`：无 `model.json` 时不再 `engine.model()` 抛异常（`ServeCommand` 的 status
  曾因此返回 exit=1；`TestServeCommand` 在干净 master 上同样红，属既有缺陷，同批修复）。
- `package-ib.sh` 的 `ib-run` 模板：空数组不再直接展开（`ARGS_TEXT` 单一字符串化点），修复
  `ib-run status` 零参时报 `ARGS[*]: unbound variable`（bash 3.2 + `set -u`）。
- （端到端复验中暴露的连带缺陷，同批修复）① `ib-run --json` 的 stdout 契约被打破：终态快照
  经临时文件传入，旧代码 `sys.stdout.write(sys.argv[1])` 打印的是**文件路径**而非内容，且
  `python3 - <file>` 会话回显路径——`--json` 调用方拿到的是路径字符串。改为读文件后输出原文。
  ② **绝对路径 `--paths` 归一化失效**：`Path.resolve(absolute)` 保留绝对参数，`relativize`
  抛异常后旧代码保留原始绝对串，`moduleForPath` 必然 miss → 范围塌缩为字面路径（实测
  `scopeExpanded` 出现 972，编译失败）。改为"绝对且位于 repo 根下 → 转 repo 相对，否则原样"。
  ③ `scopeExpanded` 改为**恒输出**（0 也输出）——它是跨通道比对的契约字段，缺失本身就是 bug。

## Tests

- `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestCompileScopeExpansion.java`
  - `uncommittedNewSiblingIsInScope`：命中文件 `import` 同模块内一个**从未记录**的新包 → 必须进范围。
  - `scopedScopeAgreesWithWholeReactorScan`：scoped 范围必须是裸 reactor 脏集的超集。
  - `ungradedEntryConvergesAfterOneSave`：未编译改动上报一次，落盘后 scoped 与 reactor 扫描一起收敛为空。
  - `absolutePathResolvesLikeRelative`：绝对 `--paths` 与相对形式同范围。
  - `scopeExpandedIsAlwaysReported`：干净 scoped 运行也输出 `scopeExpanded:0`。
  - 既有 7 钉在无 javac/无 git 夹具下继续通过（编译钉改为对 `runCompile` 范围输出 + 成功落盘点断言）。
- `io.nop.ib.cli.TestServeCommand`：无 `model.json` 的仓库上 status 不再抛异常（红→绿）。

## Affected Files

- `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/SourceSnapshot.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java`
- `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/Commands.java`
- `nop-tools/nop-ib/bin/package-ib.sh`（`ib-run` 模板：空数组展开 + `--json` stdout）
- `nop-tools/nop-ib/bin/README.md`、`ai-dev/design/nop-incremental-build/12-compile-scope-consistency-design.md`

## Notes For Future Refactors

- 不变式：**同一工作树 + 同一快照 ⇒ 同一编译范围**，且范围 ⊇ 引用闭包。任何"把某文件记为干净"的
  新写路径都必须走 `SourceSnapshot.pin` 或成功落盘点，禁止在扫描期顺手持久化。
- 不要把"未记录"重新当作"有基线"：那会让范围重新依赖进程历史。
- `referenceClosure` 按包目录扩大，宁宽勿窄；若后续要收窄，必须保留"被调用/被提及的具名类型"可达性。
