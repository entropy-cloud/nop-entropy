# nop-jar-patch

Nop 平台的 jar / Spring Boot fat jar 条目级 diff、patch 打包/应用/合并工具（对标 `bsdiff` 思路但面向 jar 条目级）。

## 设计权威

[nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)（规范性）

## 快速使用

```bash
# create: 从 base + target 生成 patch
nop-jar-patch create --base old.jar --target new.jar -o patch.njp

# apply: 将 patch 应用到 base jar
nop-jar-patch apply --patch patch.njp --base old.jar -o new.jar

# merge: 合并多个 patch 为单个
nop-jar-patch merge --base old.jar --patches p1.njp,p2.njp -o merged.njp

# 目录容器（plan 2669 Phase 2，设计 §3.7）：解包应用目录的整体升级
nop-jar-patch create --base-tree old-app/ --target-tree new-app/ -o dir-patch.njp
nop-jar-patch apply --patch dir-patch.njp --base-dir old-app/ --output-dir upgraded/
nop-jar-patch apply --patch dir-patch.njp --base-dir old-app/ --in-place
```

### 目录容器语义（§3.7/§7.4）

- 目录补丁是单个 `kind: dir` 根 artifact（写出仍为 `formatVersion: 1`，v2 读侧兼容不变）。
- 身份按 §3.7 公式（`nop-jar-dir-v1`/`nop-jar-dir-raw-v1`）对树内**每个文件与嵌套归档**递归计算；空目录、时间戳、权限位、属主不进入身份；保留控制面 `.nop-jar-patch/` 亦不进入身份。
- 嵌套归档（内容判定，与后缀无关）变化/新增走 nested 子 artifact 的归档重建路径；`replace-all` 对 dir artifact 一律显式拒绝（`NJP-POLICY-VIOLATION`/`NJP-MANIFEST-INVARIANT`），无静默回落。
- 权限保留：apply 重建/提交时 replace 与未变化文件保留 base 文件 POSIX 权限位（新增文件用默认权限）；非 POSIX 平台（如 Windows）为记录在案的 no-op 裁定。
- 事务语义与归档一致：output 模式整树原子切换；`--in-place` 逐文件经 journal/锁/备份提交，中断后 `recover` 收敛全旧或全新。变更文件的相邻 `.sha256/.sha1/.md5` sidecar 按新内容重算（与 jar 路径同口径：不保留原文件格式，未 journal 化）。

### 压缩方法写时策略（§5.8，plan 2669 Phase 3）

- 清单 v1 写出不携带 `method` 字段（v2 `method` 仅读侧解析，写落盘随 Wave 10 更名首次落地）；压缩方法是物理属性、不进身份，由 writer 在写出时按单一决策函数（`WriteMethods.decideMethod`）决定，create 的 `target.raw` 重放与 apply 重建共用同一函数，逐字节一致。
- 决策顺序：① lib 根强制——Spring Boot 可执行 jar 的 `BOOT-INF/lib`、war 的 `WEB-INF/lib` + `WEB-INF/lib-provided` **直接子级**嵌套归档在 add/replace/nested 全形态下强制 STORED（只约束外容器承载条目，lib jar 内部条目按子 artifact 自身布局）；② nested op 按记录的 `stored` 标志（create 编码父级目标条目实际方法优先）；③ replace 沿用 base 槽位方法；④ add 默认 DEFLATED，已压缩类型（NESTED 识别内容与 `.png/.jpg/.jpeg/.gif/.webp/.gz/.tgz/.bz2/.xz/.zst/.7z/.mp3/.mp4/.ogg/.woff/.woff2`）默认 STORED。未变化条目一律原字节原方法复制。
- 违反布局约束（如 target 中 lib 根嵌套归档非 STORED）create/apply 均报 `NJP-LAYOUT-INVALID`；apply 重建完成后对暂存输出（根 artifact 与嵌套子 artifact）重跑布局 validate 作为提交前安全网。
- STORED 写出为两遍流式：local header 在数据前携带 size、compressed size（=size）与 CRC32，不写 data descriptor；条目 method 非 0/8 在扫描入口即拒绝。
- `create --stored`：强制本次补丁写出的条目（add/replace/nested，根 artifact）STORED；强制决策经既有 v1 op `stored` 字段编码，apply 侧可逐字节复现；未变化条目仍保持原方法。

## 模块

| 模块 | 说明 |
|---|---|
| `nop-jar-patch-core` | 纯 JDK 21 库（scanner/identity/manifest/splice/creator/applier/merge/verify/sign/layout） |
| `nop-jar-patch-cli` | picocli CLI（create/apply/merge 子命令） |

## 已知限制（Wave 7 前临时清单）

- 嵌套 jar 修改链、`replace-all` 不可穿透后续编辑验证由嵌套测试交叉覆盖
- `Recover.roll-forward` 需要真实 staging 文件（applySet 从不写 controlDir staging，Wave 5 集成待补）
- `--ignore-class-path`/`--ignore-bundle-class-path` 豁免开关尚未实装
- apply 侧 `--verify-key`/多公钥参数化尚未实装（TrustPolicy 判定表已就绪）
- 签名生成（`sign` 命令）留 Wave 4 后续；`PatchSigner.signWithKeyPair` API 已就绪
- Windows 断电级 fsync 语义未验证（进程 kill + 状态截断模拟替代）
