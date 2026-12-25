# nop-artifact-patch

Nop 平台的 jar / Spring Boot fat jar 条目级 diff、patch 打包/应用/合并工具（对标 `bsdiff` 思路但面向 jar 条目级）。

## 设计权威

[nop-artifact-patch-design.md](../../ai-dev/design/nop-artifact-patch/nop-artifact-patch-design.md)（规范性；目录已随 plan 2670 Phase 3 更名）

## 快速使用

```bash
# create: 从 base + target 生成 patch
nop-artifact-patch create --base old.jar --target new.jar -o patch.nap

# apply: 将 patch 应用到 base jar
nop-artifact-patch apply --patch patch.nap --base old.jar -o new.jar

# merge: 合并多个 patch 为单个
nop-artifact-patch merge --base old.jar --patches p1.nap,p2.nap -o merged.nap

# 目录容器（plan 2669 Phase 2，设计 §3.7）：解包应用目录的整体升级
nop-artifact-patch create --base-tree old-app/ --target-tree new-app/ -o dir-patch.nap
nop-artifact-patch apply --patch dir-patch.nap --base-dir old-app/ --output-dir upgraded/
nop-artifact-patch apply --patch dir-patch.nap --base-dir old-app/ --in-place
```

### 格式身份（Wave 10 更名，plan 2670）

- 错误码前缀：`NAP-`（代码 SSOT `ArtifactPatchErrors`，设计 §9.3.1 同步；更名前旧前缀的错误码不做运行时兼容）。
- 线格式：新写出统一 `format: "nop-artifact-patch"`、`formatVersion: 2`、add/replace/nested op 带 `method`；读取端兼容旧名 `format: "nop-jar-patch"`（只读，v1|v2 均可，不再写出）。
- 补丁扩展名约定：`.nap`（纯用户面约定，reader 不做扩展名校验；旧 `.njp` 输入不拒绝）。
- 控制面目录：`.nop-artifact-patch/`（旧 `.nop-jar-patch/` 名仅作为清单保留路径拒绝，不做磁盘兼容——中断在旧目录名上的事务不在兼容范围）。
- 签名域：`nop-artifact-patch-signature-v1`（breaking 更名，无运行时兼容义务）。

### 目录容器语义（§3.7/§7.4）

- 目录补丁是单个 `kind: dir` 根 artifact（写出为 `formatVersion: 2` + op `method`，v1 读侧兼容不变）。
- 身份按 §3.7 公式（`nop-jar-dir-v1`/`nop-jar-dir-raw-v1`）对树内**每个文件与嵌套归档**递归计算；空目录、时间戳、权限位、属主不进入身份；保留控制面 `.nop-artifact-patch/` 亦不进入身份。
- 嵌套归档（内容判定，与后缀无关）变化/新增走 nested 子 artifact 的归档重建路径；`replace-all` 对 dir artifact 一律显式拒绝（`NAP-POLICY-VIOLATION`/`NAP-MANIFEST-INVARIANT`），无静默回落。
- 权限保留：apply 重建/提交时 replace 与未变化文件保留 base 文件 POSIX 权限位（新增文件用默认权限）；非 POSIX 平台（如 Windows）为记录在案的 no-op 裁定。
- 事务语义与归档一致：output 模式整树原子切换；`--in-place` 逐文件经 journal/锁/备份提交，中断后 `recover` 收敛全旧或全新。变更文件的相邻 `.sha256/.sha1/.md5` sidecar 按新内容重算（与 jar 路径同口径：不保留原文件格式，未 journal 化）。

### 压缩方法写时策略（§5.8，plan 2669 Phase 3）

- 清单 v2 写出统一携带 op `method` 字段（`STORED`/`DEFLATED`，Wave 10 更名随 `format: "nop-artifact-patch"` 首次落地；旧 v1 `stored` 标志只读兼容、不再写出）；压缩方法是物理属性、不进身份，由 writer 在写出时按单一决策函数（`WriteMethods.decideMethod`）决定，create 的 `target.raw` 重放与 apply 重建共用同一函数，逐字节一致。
- 决策顺序：① lib 根强制——Spring Boot 可执行 jar 的 `BOOT-INF/lib`、war 的 `WEB-INF/lib` + `WEB-INF/lib-provided` **直接子级**嵌套归档在 add/replace/nested 全形态下强制 STORED（只约束外容器承载条目，lib jar 内部条目按子 artifact 自身布局）；② nested op 按目标条目实际方法（v2 经 `method` 字段记录，create 编码父级目标条目实际方法优先）；③ replace 沿用 base 槽位方法；④ add 默认 DEFLATED，已压缩类型（NESTED 识别内容与 `.png/.jpg/.jpeg/.gif/.webp/.gz/.tgz/.bz2/.xz/.zst/.7z/.mp3/.mp4/.ogg/.woff/.woff2`）默认 STORED。未变化条目一律原字节原方法复制。
- 违反布局约束（如 target 中 lib 根嵌套归档非 STORED）create/apply 均报 `NAP-LAYOUT-INVALID`；apply 重建完成后对暂存输出（根 artifact 与嵌套子 artifact）重跑布局 validate 作为提交前安全网。
- STORED 写出为两遍流式：local header 在数据前携带 size、compressed size（=size）与 CRC32，不写 data descriptor；条目 method 非 0/8 在扫描入口即拒绝。
- `create --stored`：强制本次补丁写出的条目（add/replace/nested，根 artifact）STORED；强制决策经 v2 op `method: "STORED"` 字段编码，apply 侧可逐字节复现；未变化条目仍保持原方法。

### 策略配置与升级包语义（§6.4，plan 2669 Phase 4）

- `create --strategy-config <json>`（jar 与 `--base-tree/--target-tree` 目录模式均支持）：`{"default": {...}, "rules": [...]}`，default/rule 条目可设 `strategy: auto|nested|replace|replace-all` 与 `delete: allow|deny`；rule 的 `match` 为 artifact 内条目路径 glob（`**` 跨段，`*`/`?` 段内），规则按序求值、**最后匹配生效**，无匹配走 default（隐含 `auto`/`allow`）。未知字段、非法值、坏 JSON 拒绝 `NAP-STRATEGY-INVALID`。
- 显式 pin 优先级：配置规则 > `--no-recursive`/`--prefer-replace-all` 全局开关 > 默认 auto 成本决策。`nested` 强制子补丁（结构不可嵌套即 `NAP-POLICY-VIOLATION`）；`replace` 强制整条目 blob；`replace-all` 只允许 pin artifact 根路径（match 为空串 `""`），作用于条目路径即 `NAP-POLICY-VIOLATION`；dir artifact 上 pin `replace`/`replace-all` 一律 `NAP-POLICY-VIOLATION`。
- `delete: deny` 是安全门：diff 产生的任一 remove（文件、整个嵌套归档、子 artifact 内部条目）命中 deny 即在 create 阶段拒绝 `NAP-POLICY-VIOLATION`，无部分输出。
- `create --mode=upgrade`（WI55 升级包语义）：列出即替换、未列出不动（diff 天然如此）；`replace-all` 在任何形态下（配置 pin / `--prefer-replace-all` / auto 成本）一律拒绝 `NAP-POLICY-VIOLATION`；删除**允许但显式告警**——每条 remove 记入 create report 的 `warnings` 并由 CLI 打到 stderr（`WARNING: ...`），绝不静默纳入补丁。
- 配置只影响 create/merge 的 op 形态决策，不写入 patch；**apply 从不读取策略配置**——清单中的 `nested`/`replace`/`remove` op 形态自描述。

## 模块

| 模块 | 说明 |
|---|---|
| `nop-artifact-patch-core` | 纯 JDK 21 库（scanner/identity/manifest/splice/creator/applier/merge/verify/sign/layout） |
| `nop-artifact-patch-cli` | picocli CLI（create/apply/merge 子命令） |

## 已知限制（Wave 7 前临时清单）

- 嵌套 jar 修改链、`replace-all` 不可穿透后续编辑验证由嵌套测试交叉覆盖
- `Recover.roll-forward` 需要真实 staging 文件（applySet 从不写 controlDir staging，Wave 5 集成待补）
- `--ignore-class-path`/`--ignore-bundle-class-path` 豁免开关尚未实装
- apply 侧 `--verify-key`/多公钥参数化尚未实装（TrustPolicy 判定表已就绪）
- 签名生成（`sign` 命令）留 Wave 4 后续；`PatchSigner.signWithKeyPair` API 已就绪
- Windows 断电级 fsync 语义未验证（进程 kill + 状态截断模拟替代）
