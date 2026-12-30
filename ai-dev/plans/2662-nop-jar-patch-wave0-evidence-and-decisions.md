# 2662 nop-jar-patch Wave 0 — 裁定与证据（Roadmap WI 1–10, M0）

> Plan Status: draft
> Last Reviewed: 2026-12-23
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI 1–10 / Milestone M0）；[nop-artifact-patch-design.md](../design/nop-artifact-patch/nop-artifact-patch-design.md)（规范性）
> Related: 后续 Wave 1+ 计划（未创建）

## Purpose

完成 roadmap Wave 0 全部 10 个工作项：真实产物普查证据（WI1）、差异体积实测与 O1 阈值裁定（WI2）、G1–G5 与模块/CLI 契约的裁定确认（WI3–9）、线格式 fixture 计划评审锁定（WI10），使 M0 开工门通过，解锁 Wave 1。

## Current Baseline

- roadmap `ai-dev/backlog/nop-jar-patch-roadmap.md` 全部条目为 `todo`；`ai-dev/plans/` 与 `ai-dev/analysis/` 下无 jar-patch 相关文件。
- 设计权威已存在：`ai-dev/design/nop-artifact-patch/nop-artifact-patch-design.md`（D1–D14 决议 + §3–§12 全部口径）与 `nop-artifact-patch-manifest.schema.json`（157 行）。
- 本仓库内无任何 `nop-jar-patch` 代码（`nop-tools/` 下无该目录）。
- 本机 `~/.m2/repository` 已有 org.springframework.boot:spring-boot 3.4.11 / 4.0.5 / 4.0.8 / 4.1.1；Maven Central 网络可达；`nop-runner/nop-cli/target/nop-cli-2.0.0-BETA.1.jar`（Quarkus uber-jar, ~54 MB）已构建；`nop-find` 未构建产物 jar。
- 设计中的裁定（WI3–9）在多数点已有明确口径；Wave 0 的性质是**用真实证据确认**这些口径成立（或在证据矛盾时修订设计），而不是新设计。

## Goals

- WI1：产出一个真实产物普查证据报告（`ai-dev/analysis/<执行日>-nop-jar-patch-artifact-census.md`），覆盖：Spring Boot 可执行 jar/war（Boot 4.1.1 与 3.x）、plain jar、Quarkus uber-jar（nop-cli）、nop-find 条目数/嵌套层数/压缩方法/签名/classpath.idx 与 layers.idx 实际文本/大小分布；引用 Spring Boot 官方规范 URL。
- WI2：对 3 个真实升级场景（替换一个依赖 / 升级 Spring Boot 版本 / 内部类修改）测得 diff patch vs 完整 target 的大小与耗时，把 O1“显著小于”阈值写入报告。
- WI3–9：逐条对 G1 身份/格式、G2 信任、G3 布局、G4 事务、G5 合并+dry-run、模块与 CLI 契约出裁定记录：每条列出设计对应章节、普查/实测证据、结论（确认 / 需修订设计）；确认结论集中在裁定报告 `ai-dev/analysis/<执行日>-nop-jar-patch-wave0-decisions.md`。
- 显式裁定（消除与 roadmap G3 判定标准的口径分歧）：G3 中「Boot 3.x/4.x 真实样本 `java -jar` 启动并响应」属 Wave 3 WI30 交付；M0 仅锁定 G1–G5 的裁定文本与证据，不含启动实测。
- WI10：共享 fixtures 计划文档（合法/非法 fixture 清单 + canonical 字节/manifest 摘要/Ed25519 签名测试向量的整理方案）评审锁定，作为线格式冻结证据。
- M0：roadmap WI1–10 状态改 `done`，M0 标记达成。

## Non-Goals

- 不写任何 `nop-jar-patch` 产品代码（Wave 1 起才开始）。
- 不修改 `nop-core` zip 抽象、`nop-cli-core` 注册点（Wave 6）。
- 不冻结 manifest 二进制 fixture 本身（WI10 只锁定 fixture 计划与向量整理方案；实际 fixture 文件随 Wave 1 WI16 入库）。
- 不做性能基线（WI49，Wave 7）。

## Scope

### In Scope

- `_tmp/jar-patch-samples/` 下构建/采集真实样本（Boot 3.x 与 4.1.1 可执行 jar/war、plain jar、nop-cli uber-jar、nop-find）。
- `ai-dev/analysis/` 下 2 份时效性报告（census + decisions）与 1 份 fixtures 计划（`ai-dev/plans/` 或 analysis，见 Phase 4 裁定）。
- roadmap `Work Items` 状态块与 daily log 更新。
- 如证据与设计矛盾：修订 `ai-dev/design/nop-artifact-patch/nop-artifact-patch-design.md` 对应章节（Decision 变更属设计层）。

### Out Of Scope

- Wave 1–7 全部实现与测试。
- `docs-for-ai/` 使用文档（Wave 6 WI48）。

## Execution Plan

### Phase 1 - 真实样本采集与普查（WI1）

Status: completed
Targets: `_tmp/jar-patch-samples/`, `ai-dev/analysis/<执行日>-nop-jar-patch-artifact-census.md`

- Item Types: `Proof`

- [x] 构建/采集样本集：Boot 4.1.1 可执行 jar（有 layers + 无 layers 各一）、Boot 3.4.11 可执行 jar、Boot 可执行 war（含 lib-provided 变体与不含变体）、plain jar、Quarkus uber-jar（nop-cli 2.0.0-BETA.1）；样本来源为 `_tmp/jar-patch-samples/sample-app/` 最小 Spring Boot 工程（`spring-boot-starter-web` + jackson-databind + provided tomcat，`sample.packaging` 属性切换 jar/war），war 变体由 provided-scope tomcat 落入 `WEB-INF/lib-provided` 天然产生（无 layers 变体因 Boot ≥3.2 恒写 layers.idx 改为后处理剥离，见 census F2）
- [x] 尝试构建 nop-find（nop-ib 或 Maven）并记录结果；若构建受阻，受阻原因与降级裁定必须写入 decisions 报告（不得预设为 non-blocking）（JDK 25 mvn 构建成功，thin jar，三 jar 分别普查；非阻塞、无降级）
- [x] 用只读脚本（PowerShell/JDK jar 工具）对每样本普查：条目数、嵌套层数、压缩方法分布、签名文件、`classpath.idx`/`layers.idx` 实际文本（有/无）、大小分布、STORED 嵌套 jar 校验（`_tmp/jar-patch-samples/census.java`，输出 13 份存 `census/*.txt`）
- [x] 撰写 census 报告（含官方规范链接与样本清单、复现命令），放 `ai-dev/analysis/`，Status 标注按 analysis 写作指南（resolved）

Exit Criteria:

- [x] census 报告覆盖 roadmap WI1 列出的全部样本类型与字段，缺项需注明原因（war+layers 非法组合以构造样本验证拒绝语义留 Wave 3）
- [x] 每个样本可由报告中命令复现（含 Boot 版本、插件配置）
- [x] `ai-dev/logs/2026/12-23.md` 已记录（扁平 MM-DD 结构）

### Phase 2 - 差异体积实测与 O1 阈值（WI2）

Status: completed
Targets: `ai-dev/analysis/<执行日>-nop-jar-patch-artifact-census.md` 的 `## diff-measured` 小节

- Item Types: `Proof`

- [x] 场景 A：替换一个依赖版本（snakeyaml 2.6→2.5）重建 Boot 4.1.1 jar，用条目级 diff（`_tmp/jar-patch-samples/difftool.java`）估算 patch 体积 vs 完整 fat jar
- [x] 场景 B：Boot 3.4.11 → 4.1.1 全量升级同类测量
- [x] 场景 C：单内部类修改（BOOT-INF/classes 下一个 class）同类测量
- [x] 依据三组数据裁定 O1 阈值并写入报告（1.55% / 99.78% / 0.02%；阈值裁定为单 lib 场景 ≤5%）

Exit Criteria:

- [x] 报告含 3 场景的 patch/target 大小与耗时数值表
- [x] O1 阈值有明确数值与理由（如 patch ≤ target 的 X% 且为裁定值非拍脑袋）
- [x] daily log 已更新

### Phase 3 - G1–G5 与模块/CLI 裁定确认（WI3–9）

Status: completed
Targets: `ai-dev/analysis/<执行日>-nop-jar-patch-wave0-decisions.md`,（如需修订）`ai-dev/design/nop-artifact-patch/nop-artifact-patch-design.md`

- Item Types: `Decision`

- [x] WI3（G1）：对照 §3/§4.3/§4.4 确认身份/格式口径，含 `target.raw` 重放定义、`setDigest` 含部署映射、schema 1.0 契约
- [x] WI4（G2）：对照 §8.3 确认信任判定表、Ed25519 签名输入、keyId、`--expect-set-digest`/`--expect-manifest-digest`、重签语义
- [x] WI5（G3）：对照 §5.2/§5.3 确认 classpath.idx/layers.idx 规则与 war `lib-provided` 证据规则，引用 census 实际文本佐证
- [x] WI6（G4）：对照 §7.5/§7.6 确认锁/journal/状态机/preSnapshot/备份/Windows 两步替换
- [x] WI7（G5 merge）：对照 §12 确认 merge 语义（实际 base、顺序、幂等跳过、冲突码、重 diff、不继承签名）
- [x] WI8（G5 dry-run）：对照 §11 确认零写入边界、临时区、JSON 契约、TOCTOU 残余风险
- [x] WI9：对照 §9/§10 确认模块落位、nop-cli 透传、退出码、sign/merge 子命令归属
- [x] 每条裁定给出“确认 / 修订”结论；任何修订在同任务内落到设计文档并 grep 一致性检查（全部确认，零修订）

Exit Criteria:

- [x] decisions 报告逐条对应 WI3–9，每条含设计章节引用 + 证据（census/实测/官方规范）+ 结论
- [x] 无“确认”与设计文本矛盾未处理的项；如有修订，设计文档 diff 在 git 中可见且一致性 grep 通过（无修订发生）
- [x] daily log 已更新

### Phase 4 - 线格式 fixtures 计划锁定（WI10）

Status: completed
Targets: `ai-dev/plans/2663-nop-jar-patch-fixtures-and-vectors.md`（独立文件，作为 Wave 1 WI16 的上游契约文档）

- Item Types: `Decision`

- [x] 整理 manifest 合法 fixture 清单：plain add/remove/replace、nested、replace-all、空 diff、合并样例、空 base 新增、serialization-only
- [x] 整理逐类非法 fixture 清单：zip-slip、重复条目、炸弹、超深嵌套、超大 manifest、重复 key、非整数、未知关键字段、bad hex、path 碰撞、保留控制面、空 ops 矛盾、孤儿嵌套、长嵌套 id 等（roadmap WI16 语料全列）
- [x] 定义 canonical 字节/manifest 摘要/Ed25519 签名测试向量的生成与存放约定（目录、命名、生成脚本入口）
- [x] 计划经独立子 agent 评审锁定（无 Blocker）

Exit Criteria:

- [x] fixtures 计划覆盖 roadmap WI16 全部对抗语料类目与 WI10 全部合法类目
- [x] 评审证据（子 agent 结论）记录在计划文件或 daily log（plan 2663 Closure Audit Evidence：plan-reviewer-2663，M1/M2 已修复、m1–m5 已采纳）
- [x] daily log 已更新

### Phase 5 - M0 收口

Status: completed
Targets: `ai-dev/backlog/nop-jar-patch-roadmap.md`, `ai-dev/logs/`

- Item Types: `Follow-up`

- [x] roadmap WI1–10 状态改 `done`、M0 标注达成（已改，见 roadmap Wave 0 块）
- [x] 本 plan 走独立 closure audit 后关闭（closure-audit-2662，结论 PASS：无 Blocker/Major，2 Minor 已在收口修复）

Exit Criteria:

- [x] roadmap 状态块与本 plan 状态一致
- [x] 独立子 agent closure audit 通过并记录证据
- [x] daily log 收口条目已写

## Closure Gates

- [x] WI1–10 逐项有交付物路径且内容满足 roadmap 描述
- [x] census/decisions/fixtures 三份文档互相引用一致，无 SSOT 违规新增（状态只在 roadmap 更新）
- [x] 设计文档如被修订，修订处与裁定报告一致（本计划未修订设计：裁定为全确认，该门空成立）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`：本计划新增/修改的文件 0 error（仓库存量 6 error 属既有债务——e2e/flux-test/runbook 旧文档，不在本 plan scope，不因本 plan 修复或降级）
- [x] `node ai-dev/tools/scan-doc-redundancy.mjs` 门禁不新增命中（如命中需 `--update` 收缩基线）（实测退出 0）
- [x] 独立 closure audit 完成并写入本 plan Closure 段
- [x] No build verification required：本计划无产品代码变更（证据脚本位于 `_tmp/`，不入 reactor）

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- （空：nop-find 构建受阻情形已升格为 Phase 1 显式步骤 + decisions 报告裁定，不再作为 follow-up 预设）

## Closure

Status Note: Wave 0 全部交付物（census + decisions + fixtures 计划 + roadmap 状态收口）经独立 closure audit（closure-audit-2662）核对通过：WI1–10 交付物真实存在、三份文档互引一致、门禁声明实测复核为真、deferred 分类诚实。audit 的 2 个 Minor（Phase 1 两项 checklist 漏勾、冒烟启动证据锚点缺失）已在本收口修复（勾选完成 + census 补 `/health 200` 证据行）。
Completed: 2026-12-23

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2662（独立子 agent，fresh session，2026-12-23）
- Evidence:
  - Exit Criteria 逐条 PASS（census 覆盖 WI1 全样本/字段、diff-measured 三场景数值、decisions 对应 WI3–9 + G3 推迟裁定、2663 覆盖 WI16 语料、roadmap 状态一致、daily log 收口、门禁复跑）
  - Anti-hollow 抽查 PASS：`_tmp/jar-patch-samples/` 13 产物 + 13 份 census 输出 + 2 个脚本真实存在；5%/1.55%/99.78%/0.02% 数值五处一致
  - Deferred 分类诚实：G3 推迟为三处同口径显式裁定，无 in-scope 硬项藏匿
  - 结论：无 Blocker/Major；2 Minor 修复后可关闭
  - `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 见本日 daily log 记录的退出码

Follow-up:

- no remaining plan-owned work（Wave 1+ 由 roadmap WI11+ 与后续计划承接）
