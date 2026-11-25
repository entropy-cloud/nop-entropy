# nop-ib 编译范围与工作区变更集一致性设计

**范围**：`nop-tools/nop-ib`（`SourceSnapshot`（新）、`CompileCommand.runCompile`、`TestCommand` 预编译）
**状态**：active
**来源**：2026-11-25 graph-ir 会话实测缺陷（当日 log「nop-ib 三个实测缺陷」第 4 项的精确定性）＋ owner 指令：变更检测不得依赖 git

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与当日 log。

---

## 一、问题定性

`compile/test/check --paths <files>` 的初衷是**缩小范围以加速**，但现状把两个不同的面一起收窄了：

1. **编译覆盖面**（哪些源文件被编译）
2. **派发选择面**（哪些测试被选中执行）

`--paths` 现状把两者都收窄为精确的文件列表（`CompileCommand.runCompile`：`paths 非空 → changed = paths`）。工作区里**同模块的其他已修改源**不进编译，测试派发却照常执行，跑在**陈旧字节码**上：

- 陈旧主类与新测试 **ABI 兼容** → 测试绿，但验证的是旧行为——**静默假绿**；
- ABI 不兼容 → `NoSuchMethodError` 红——可见但误导（2026-11-25 会话实测两种都发生了）。

这不是「增量编译判定错误」——javac 与判定本身都正确。缺陷在**变更集入口**：ib 以 `git diff`（`GitChanges`）作为脏源的唯一事实源，两个层面都不成立：

1. **正确性层**：编译范围被 `--paths` 机械裁剪后，图算法拿到的输入不完整——图算得没错，输入错了。
2. **依赖层（owner 裁定）**：变更检测**不应依赖 git**。git 不可移植（非 git 目录/测试夹具/嵌入式形态直接失效），且 git 做的事（扫描文件、算 hash）ib 自己做反而更快更可控——无需解析 VCG 语义，无需子进程，无需提交纪律这个无关前提。

## 二、设计契约

### 2.1 变更检测入口：SourceSnapshot（自维护脏状态）

ib 维护一份**源码快照缓存**（`.nop-ib/source-snapshot.json`），以三级过滤识别脏文件：

```
对每个关注的源目录（受影响模块的 main+test 源根）：
  1. stat 预滤：length 与 mtimeMs 均与快照一致 → 干净，跳过（零 IO 读）
  2. 内容确认：stat 变化的文件读内容做 FastHash（xxHash 族，已有 util）
     hash 相同 → mtime 漂移假阳性，更新快照 stat，仍算干净
     hash 不同 → 脏，更新快照
  3. 快照有、磁盘无 → 删除（喂既有 I4 删除清扫）
首跑无快照 → 全部 suspect，逐个 hash 一次后落盘（本仓 ~万级文件，秒级）
快照损坏 → 视为不存在，全量重扫（诚实重建）
```

对比 git：无子进程、无 VCS 语义假设、非 git 目录一等公民可用；预滤后实际 hash 的文件数 = 真正被碰过的文件，均摊成本低于 `git status`（后者每次全树扫描对象库）。残差风险与 Gradle/Bazel 同类：length+mtime 同时不变但内容变化（mtime 粒度内两次写入）极罕见，且只影响下一次检测窗口，记为 watch-only。

### 2.2 编译覆盖面 ≠ 派发选择面

```
编译范围 = --paths ∪ { 快照脏 *.java : 属于 --paths 命中模块 }
```

- `--paths` 收窄**测试派发选择面**——调用方说「只跑这些文件相关的测试」，ib 遵守；
- **编译覆盖面**永远是脏集与调用方路径的并集——正确性前提（测试跑在当前源码产物上）不可被显式窄范围打破。

`-pl` 语义不变（模块全源集）。**裸命令（无 paths 无 -pl）的变更集 = 快照脏全集**——与原 git diff 语义对齐但更完整（外部构建、非提交形态的修改都在内）。

### 2.3 透明度

- 反馈 JSON：compile payload 增加 `scopeExpanded`（--paths 分支新增编译文件数）；
- 人类可读行：`[nop-ib] scope expanded: +N file(s) beyond --paths`；
- 快照状态可查：`explain` 输出快照文件数与上次落盘时间（防「快照到底新鲜吗」黑盒）。

不新增开关：扩展与快照都是正确性前提，不是可选项。

### 2.4 修一点，两处生效

`test/check` 预编译与 `compile` 共用 `CompileCommand.runCompile`——脏检测在 runCompile 内做一次，两条命令同时获得契约。`TestCommand` 自身的测试选择 plan 仍用调用方原始 paths（选择面不被扩大）。快照落盘点唯一：`runCompile` 成功收尾（编译失败不落盘——脏状态必须存活到下一次成功编译）。

### 2.5 与既有不变量的关系

- **I2（产物缺失→状态失效）**：本契约是其前置补全——I2 管「产物在不在」，本契约管「产物新不新（相对工作区）」。
- **差分重跑（I1）**：本契约消除「新鲜 fork 里跑陈旧主类」这一差分重跑无法防护的假绿形态。
- **hard constraint 2（模型过期=回退）**：同级——「工作区变更未进编译范围=范围不一致」是正确性前提，不可降级为 advisory。
- **GitChanges 退役**：`CompileCommand`/`TestCommand` 的变更入口全部切换为 SourceSnapshot；`GitChanges` 类保留但降级为 `plan --changed` 等显式 diff 需求的辅助面（调用点见 §四），不再作为正确性前提。

## 三、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 继续以 git diff 为唯一脏源 | 不可移植（夹具/嵌入式失效）；HEAD 对比度量的是提交纪律而非源码↔产物真实性；子进程+全树扫描比 stat 预滤慢 |
| `--paths` 保持字面语义，文档警告用户自行传全 | 正确性不能依赖调用方记忆；AI 调用方（主要用户）恰是最容易只传测试文件的一方 |
| 文件系统 watch（inotify/FSEvents）常驻监听 | 服务外的一次性 CLI 形态装不上；watch 的生命周期管理与多 agent 并发复杂度高；stat 预滤已把成本降到不需要 watch 的量级——升级为 watch 是后续优化项不是前提 |
| 检测到范围外修改直接 fail-fast | 破坏合法快速语法验证用例；扩展成本可控 |
| 每文件全量内容 hash（无预滤） | stat 预滤把 hash 成本从 O(全部源) 降到 O(被碰过的源)；FastHash 本身极快，但预滤免费 |

## 四、验证面

1. **假绿正反例钉**：临时目录（无 git！）两个主源；修改第二个；`compile --paths <第一个>` —— 第二个 class 必须被重编（索引 contentHash 变化）；反馈含 `scopeExpanded`。
2. **脏检测独立钉**：修改内容但保持 length+mtime 不变（还原 stat）→ 仍被 hash 检出为脏。
3. **mtime 漂移钉**：touch 不改内容 → 不算脏（hash 确认）。
4. **删除钉**：删源文件 → I4 清扫移除 class 产物。
5. **选择面不扩大钉**：`test --paths <A 测试>`，B 源的测试不被选中。
6. **快照损坏钉**：破坏快照文件 → 全量重扫，命令仍成功。
7. 全量 `nop-ib` 测试绿。
