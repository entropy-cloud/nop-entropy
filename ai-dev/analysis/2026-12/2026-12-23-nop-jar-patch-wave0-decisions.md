# nop-jar-patch Wave 0 裁定记录（Roadmap WI3–9 + G3 启动实测推迟裁定）

> Status: resolved
> Date: 2026-12-23
> Scope: nop-jar-patch Wave 0 G1–G5 裁定确认与模块/CLI 契约确认
> Conclusion: 设计 D1–D14（§3–§12）全部口径经证据核对后**确认**，无需修订设计文本；两处首次实证的口径补充说明（Boot ≥3.2 恒含 layers.idx、war 默认无 classpath.idx）与设计文本一致，不构成修订。

## Context

- Wave 0 硬前置：G1–G5 与线格式 schema/fixture 未裁定前不写持久化格式代码（roadmap Dependencies & Notes）。
- 设计权威：[nop-jar-patch-design.md](../../design/nop-jar-patch/nop-jar-patch-design.md)；证据：[census 报告](2026-12-23-nop-jar-patch-artifact-census.md)（下称 census，F1–F6 为其发现编号）。
- 本文性质是时效性裁定记录；裁定结论的规范表达以设计文档为准（本文不复制完整口径，只记录「确认 + 证据锚点」）。

## M0 与 G3 启动条款的口径裁定（消除与 roadmap G3 判定标准的分歧）

- roadmap G3 判定标准含「Boot 3.x/4.x 真实样本 `java -jar` 启动并响应」，该实测在 Wave 3 WI30 交付。
- **裁定**：M0 仅要求 G1–G5 的裁定文本与格式/schema/fixture 契约定稿；启动实测属 Wave 3。为提前消险，Wave 0 已对 `boot411-jar-default.jar` 与 layers 剥离样本完成 `java -jar` 冒烟启动（`/health` 200，见 census §样本集），但这不替代 Wave 3 WI30 的 patch 应用后启动实测（O1）。

## WI3 — G1 身份与格式：确认

- 设计锚点：§3.1 三摘要、§3.2 `nop-jar-logical-v1` 摘要算法、§3.3 规范化前置条件、§3.5 `target.raw` 重放定义、§4.3 不变量 1–7、§4.4 `setDigest` 含 `id/path/kind/layout`。
- 证据：D2 内禀递归不受选项影响的口径自洽（census F4 uber-jar 无嵌套、F1/F3 嵌套 STORED 一致）；`target.raw` 为重放输出而非输入 target 摘要（§3.5 明确定义）；schema 1.0 与 fixture 契约由 WI10（plan 2663）接手冻结。
- 结论：**确认，无修订**。

## WI4 — G2 信任：确认

- 设计锚点：§8.3 信任判定表 4 行（签名存在无公钥默认拒绝 4；`--trust-patch` 仅降级第 2/3 行；`--expect-set-digest` 钉内容+部署映射；`--expect-manifest-digest` 钉 canonical manifest；Ed25519 signedInput = domain-sep + manifest + envelope-without-signature）。
- 证据：判定表与 roadmap G2 各正反例一一对应；`keyId = SHA-256(SPKI DER)` 可由 JDK 内置 Ed25519 实现（JDK 21 基线可用）直接满足；重签语义（`sign` 重写信封、create/merge 不继承）在 §8.3/§12.1-6 闭合。
- 结论：**确认，无修订**。

## WI5 — G3 布局：确认（附两处实证补充）

- 设计锚点：§5.2（检测、classpath.idx/layers.idx 算法、STORED 不变量）、§5.3（war）、§5.7（create 规范化 / apply 只读校验切分）。
- census 证据：F1（Boot 4.1.1 jar 索引文本与格式 `- "path"`、application 层显式列索引自身）、F2（Boot ≥3.2 恒含 layers.idx → `--drop-layers` 是删除条目而非阻止生成；无 layers 样本需后处理剥离）、F3（war 默认无 classpath.idx → §5.3「没有索引文件时不生成」是常态而非例外；lib-provided 归属由样本证实为 `WEB-INF/lib-provided/`，证据规则可执行）。
- 结论：**确认，无修订**。F2/F3 作为 WI30 测试矩阵的构造输入记录在案。

## WI6 — G4 事务：确认

- 设计锚点：§7.3-8（锁先于 base 快照、路径所有权表取锁前建立）、§7.5（journal header 含 preSnapshot 全量状态/preSnapshotDigest；资源级 Planned/Prepared/Committing/Committed/Finished；fsync + 尾行丢弃 + checksum；Finished 终态不 rollback）、§7.6（rollback 锚点是 preSnapshot 不是 baseSet；不可恢复退出 3 保证据）、§7.7（sidecar 独立受管资源、原字节备份）、Windows 两步替换（§7.5-4 / §十四-4）。
- 证据：状态机与 roadmap G4「每个转换点中断后收敛全旧/全新、jar 与 sidecar 一致」逐点对应；Windows 样本环境（本 census 在 Windows 上真实构建/删除/替换文件）确认两步替换路径必要性。
- 结论：**确认，无修订**。

## WI7 — G5 merge：确认

- 设计锚点：§12.1-1..8（必须实际 base、命令行顺序、空 ops ⇔ base==target 前置不变量、当前=base 应用 / =target 幂等跳过 / 否则 `NJP-MERGE-CONFLICT`、映射冲突 `NJP-MERGE-MAPPING-CONFLICT`、最终按实际字节重 diff、丢弃中间 blob 与输入签名）。
- 证据：§12.2 场景表覆盖 roadmap G5 全部用例；与 §4.3 不变量 7 的衔接闭合（空 ops 声明不约束当前状态）。
- 结论：**确认，无修订**。

## WI8 — G5 dry-run：确认

- 设计锚点：§11.1 支持矩阵、§11.2 六条通用语义（零目的地写入含锁/journal/staging/备份；完整检查深度与真实一致；只读预检；TOCTOU 残余风险明示；退出码复用 §9.3；JSON `dryRun/wouldWrite/written`）。
- 证据：支持矩阵覆盖 create/apply/merge/recover；`sign`/`jar build` 明确不支持 dry-run（用法 2）；§11.3 验收标准可直接转测试断言。
- 结论：**确认，无修订**。

## WI9 — 模块与 CLI 契约：确认

- 设计锚点：§10.1 模块落位（`nop-tools/nop-jar-patch/{pom,nop-jar-patch-core,nop-jar-patch-cli}`）、§10.2 core 对象契约、§9.1 命令树（create/apply/merge/sign/verify/inspect/recover/jar inspect/build/rebuild）、§9.3 退出码 0/1/2/3/4、§9.5 `nop-cli` 透传（`@Unmatched` + `run()`，绝不 `System.exit`）。
- 证据：先例核对——`nop-tools` 聚合目录模式（nop-find/nop-rg/nop-ib 同形，已由 census F5 构建路径实证）；`MainCommand.java` 注册点与 nop-find 架构引用有效；core 零依赖约束与 §10.1 JDK 21 基线一致。
- 结论：**确认，无修订**。

## 否决/未采纳项

- 无新增否决：§十三的拒绝清单经证据复核后全部维持。

## Conclusion

- G1–G5 与模块/CLI 契约全部裁定为「确认」，设计文档无需修订；M0 开工门的裁决部分闭合，剩余由 plan 2663（fixture 锁定）与 roadmap 状态收口完成。
- 后续工作：Wave 1（roadmap WI11+）；fixture 计划见 `ai-dev/plans/2663-nop-jar-patch-fixtures-and-vectors.md`。

## References

- [census 报告](2026-12-23-nop-jar-patch-artifact-census.md)
- [2662 Wave 0 计划](../../plans/2662-nop-jar-patch-wave0-evidence-and-decisions.md)
- [2663 fixtures 计划](../../plans/2663-nop-jar-patch-fixtures-and-vectors.md)
