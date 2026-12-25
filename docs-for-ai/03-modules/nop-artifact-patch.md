# nop-artifact-patch — jar 条目级 patch 工具

> 定位：对 jar / Spring Boot fat jar / 应用目录做条目级 diff、打包为单个 `.nap` patch、安全可恢复地应用与合并的独立工具（模块 `nop-tools/nop-artifact-patch`）。
> 语义权威：模块 README `nop-tools/nop-artifact-patch/README.md` 与 AI 开发记录区 design 目录下的 nop-artifact-patch 设计文档（规范性）；本页只是最小使用路由，不复制格式与限额口径。

## 命令面（standalone CLI `nop-artifact-patch`）

- CLI 子命令三个：`create`（base+target 或 `--base-tree/--target-tree` 目录模式）、`apply`（含 `--in-place` / `--output-dir`）、`merge`。示例见模块 README「快速使用」。
- `verify` / `recover` / `sign` / `inspect` 是 core API 能力而非独立子命令：verify 在 apply 提交前自动执行（`PatchVerifier`），recover 由事务中断后的 `Recover` 流程收敛全旧或全新，签名经 `PatchSigner` API（sign/verify key），清单检视读 manifest JSON。
- 错误码前缀 `NAP-`（SSOT `ArtifactPatchErrors`，设计 §9.3.1）；退出码 0/1/2/3/4 语义见设计 §九。

## 信任 / 签名与密钥

- 支持 Ed25519 分离签名：签名域 `nop-artifact-patch-signature-v1`，信封格式与 `signedInput` 计算见设计 §八。
- 信任判定经 `TrustPolicy`（摘要 pin / 公钥信任）；apply 侧 `--verify-key` 多公钥参数化尚未实装（见模块 README「已知限制」）。

## dry-run 边界

create/apply/merge/recover 的 dry-run 完成全量预检、信任、重建与后置校验，零目的地写入、不取持久锁、临时文件在目的地之外（设计 §十一）。

## 流式与限额

- 全程流式扫描与重建，有界内存（512MiB 稀疏条目实测 `-Xmx256m` 通过）；布局与压缩方法决策见模块 README「压缩方法写时策略」（§5.8）。
- 策略配置（nested/replace/replace-all、delete deny、`--mode=upgrade`）见模块 README「策略配置与升级包语义」（§6.4）。

## 模块拓扑

`nop-artifact-patch-core`（纯 JDK 21 库）+ `nop-artifact-patch-cli`（picocli 独立 CLI）；nop-cli 透传尚未接线。更名前的旧名（`nop-jar-patch`、format v1、`.njp`）按设计 §4.6 只读兼容，不再写出。
