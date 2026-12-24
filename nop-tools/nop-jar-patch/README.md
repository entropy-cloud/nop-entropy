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
```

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
