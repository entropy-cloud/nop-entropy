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
