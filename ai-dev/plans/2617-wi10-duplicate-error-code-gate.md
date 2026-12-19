# 2617 WI10 构建期重复 errorCode 校验门禁 + 存量重复码修复

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI10（M4）；`ai-dev/design/nop-api-core/trace-observability-design.md` §7

## Purpose

新增构建期门禁脚本，扫描全部 `*Errors.java` 的错误码定义与 `app.errors.yaml` 映射，检测全平台重复/冲突码；并修复现存 12 处重复码（copy-paste 事故），使门禁接入 CI 时即绿，此后重复码合入前失败。

## Current Baseline

- 全仓约 152 个含定义的 `*Errors.java`，**≥2442** 处字面量 code 定义（准确口径以门禁脚本 census 为准），覆盖四种调用形态：(1) `ErrorCode.define("code", ...)`；(2) static-import 裸 `define("code", ...)`（多数形态，如 `ApiErrors.java` L52）；(3) status-overload `ErrorCode.define(<int status>, "code", ...)`（code 在第 2 实参，约 46 处）；(4) 前缀拼接 `<CONST> + "code"` 常量折叠形态（约 52 处：KafkaErrors/PulsarErrors/DebeziumErrors/MessageErrors/MigrationErrors 等）。
- **现存 13 个重复码 ID**（每处 2 定义；grep 实证 2026-12-19）：`nop.err.xpt.row-parent-contains-loop`、`nop.err.xpt.missing-var-ds`、`nop.err.xpt.invalid-row-parent`（XptErrors.java）；`nop.err.xlang.xpl.tag-body-not-renderer`、`nop.err.xlang.exec.log-message-not-static`、`nop.err.xlang.exec.get-prop-on-null-obj`（XLangErrors.java）；`nop.err.record.unknown-field`（RecordErrors.java L74 + RecordMappingErrors.java L49 跨文件）、`nop.err.record.field-is-mandatory`（同对）；`nop.err.orm.nop-update-time-col`（OrmErrors.java L452/L455）；`nop.err.core.resource.invalid-zip-entry-name`（CoreErrors.java L514/L517）；`nop.err.core.unittest.exception-with-error-code-expected`（CoreErrors.java L916/L919）；`nop.err.biz.entity-already-exists`（BizErrors.java L187/L190）；`nop.err.graphql.unknown-try-method`（GraphQLErrors.java L299/L303）。共同形态：后一个 ERR_ 常量（命名与 description 语义均不同）copy-paste 复用了前一个常量的码字符串——码冲突本身即缺陷（两个语义不同的错误发射同一 ID，消费者无法区分）。
- 已知码字符串消费方（随修复同步，实证清单）：`nop-cli-core` i18n yaml L371（`nop.err.core.resource.invalid-zip-entry-name` 条目携带第二常量「目录名」语义，需 re-key 到新 ID）与 L436（unittest 对同理）；`nop-metadata-service` `TestNopMetaEntityMethodBizModel.java:301` 断言 `nop.err.biz.entity-already-exists`（命中第二常量路径，需改断言到新 ID）+ `NopMetaMethodArgBizModel.java` javadoc 引用旧码。
- 部分定义跨行（code 字符串在 `define(` 次行），解析必须容忍换行。
- 仓库当前不存在任何 `*.errors.yaml` / `app.errors.yaml` 文件；加载器 `nop-kernel/nop-core/.../exceptions/ErrorCodeMappingsLoader.java`（`/main/conf/app.errors.yaml` 与 `/<moduleId>/conf/app.errors.yaml` 两个位置）支持该形态，本门禁按此 glob 扫描，零文件为合法现状。
- CI 门禁模式：`.github/workflows/compliance.yml` 按工具建 job，先 `--fixture` 负样例自证可红，再跑真实扫描（先例：`check-test-time-waits.mjs`、`check-silent-wrong-result.mjs`）。

## Goals

- `ai-dev/tools/check-duplicate-error-codes.mjs`：检测 (a) 跨全部 `*Errors.java` 的重复码 ID（两种调用形态、跨行容忍）；(b) 非字面量 code 实参显式报错；(c) yaml 映射文件内的重复键（有 yaml 文件时才触发）。
- 修复 12 处存量重复码：为每处 copy-paste 的第二个常量赋予语义正确的独立码 ID。
- 接入 `.github/workflows/compliance.yml`：负样例自证可红 + 真实扫描（修复后必须绿）。

## Non-Goals

- 不做前缀-模块一致性检测、i18n key 一致性检测（Deferred But Adjudicated）。
- 不重命名任何被单一常量正确持有的既有码 ID（码 ID 是持久化/日志 ID，重命名即行为变更——只修正「两个常量共享同一 ID」的冲突侧）。

## Scope

### In Scope

- `ai-dev/tools/check-duplicate-error-codes.mjs`（含 `--fixture` 负样例自证模式）。
- 7 个模块的 12 处重复码修复（见 Current Baseline 清单；第二常量获得独立码 ID，首个常量及其码 ID 不动）。
- `.github/workflows/compliance.yml` 新增门禁 job。
- owner doc 同步：`docs-for-ai/02-core-guides/error-handling.md` 补门禁一句；设计文档 §7 与 live 对齐。

### Out Of Scope

- WI11/WI12（运行时聚合）；错误码 i18n yaml 内容增补（修复侧码 ID 若无 i18n 条目则沿用 Java description 缺省，不新增 yaml）。

## Execution Plan

### Phase 1 - 门禁脚本与 CI 接入

Status: completed
Targets: `ai-dev/tools/check-duplicate-error-codes.mjs`、`.github/workflows/compliance.yml`

- Item Types: `Feature`、`Proof`

- [x] 脚本实现：语句级提取（容忍跨行）匹配四种形态——`ErrorCode.define("code")`、裸 `define("code")`、status-overload `define(<int>, "code")`（code 取第 2 实参）、前缀拼接 `<CONST> + "code"`（可解析的简单常量拼接直接折叠解析）；捕获 (code 字面量, ERR_ 常量名)；code 实参为**不可解析**的非字面量表达式 → 显式违规（非静默跳过）；扫描 conf 级 `app.errors.yaml` 的键重复；违规输出 file:line + 码 ID，exit 1（`ai-dev/tools/check-duplicate-error-codes.mjs`）
- [x] `--fixture` 负样例自证：duplicate（两常量同码）与 non-literal（code 非字面量）两类各自可红
- [x] `compliance.yml` 新增 job：负样例自证可红 → 真实扫描
- [x] owner doc 同步：`error-handling.md` 门禁一句 + 设计 §7 构建期校验条目按落地收敛（含前缀检测不做的裁定引用）

Exit Criteria:

- [x] 负样例自证：duplicate 与 non-literal 两类 fixture 各自 exit 1 且报出冲突位置
- [x] 真实扫描在修复前报告 13 处重复（26 violations，exit 1）——门禁能抓住真实缺陷
- [x] `compliance.yml` 新 job 语法有效（yaml parse 检查通过）且与相邻 job 结构一致
- [x] owner doc 与 live 一致；`check-doc-links.mjs --strict` 本计划新增引用 0 错误（全仓余 7 处 broken link 属并行会话 plan 2619 未完成稿，非本计划范围）
- [x] 解析失败（不可读文件/非法 yaml）显式报错退出（unreadable-file violation kind），非静默跳过
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 存量 12 处重复码修复与门禁翻绿

Status: completed
Targets: `nop-report/nop-report-core`、`nop-kernel/nop-xlang`、`nop-format/nop-record`、`nop-kernel/nop-record-mapping`、`nop-persistence/nop-orm`、`nop-kernel/nop-core`、`nop-service-framework/nop-biz`、`nop-service-framework/nop-graphql/nop-graphql-core`、`nop-metadata/nop-metadata-service`（测试断言 + javadoc）、`nop-cli/nop-cli-core`（i18n yaml re-key）

- Item Types: `Fix`

- [x] 逐处修复（13 处）：第二常量按其 ERR_ 常量名与 description 语义赋予独立码 ID（保持模块命名空间与连字符风格，如 `nop.err.core.resource.invalid-dir-zip-entry-name`）；首个常量不动
- [x] 每处修复 grep 旧码字符串消费方：确认无代码/i18n yaml 按旧码字符串匹配第二常量的错误路径（实证 3 处已随修：nop-cli-core i18n yaml zh/en 9 键 re-key、nop-metadata-service 测试断言/javadoc 随修；其余 11 码的非 Errors 消费方为零或仅涉第一常量）
- [x] 真实扫描翻绿（exit 0，2867 定义零重复——census 随新码入册自然增长）
- [x] 受影响模块 focused verification（nop-ib check/test）：nop-xlang 884 / nop-orm 363 / nop-graphql-core 94 / nop-record 58 / nop-report-core 34 / nop-record-mapping 33 / nop-cli-core 5 / nop-biz 5（10:04 大范围 run）+ **nop-core 606**（12:2x run，含 TestMarkdownTestFile）+ **nop-metadata-service 1420**（12:4x run，含改断言的 TestNopMetaEntityMethodBizModel）全部绿；run 中唯一失败 nop-ai-code-analyzer 为环境性 IoC 缺 bean（不在 in-scope、先于本计划存在）

Exit Criteria:

- [x] `check-duplicate-error-codes.mjs` 真实扫描 exit 0（census 总数以脚本输出为准，无重复）
- [x] 13 处修复的每个新码 ID 在全仓唯一（脚本验证）
- [x] 受影响模块（含 nop-metadata-service、nop-cli-core）nop-ib test 通过，无既有测试回归（全部 in-scope 模块绿；3 个环境性失败模块均不在 in-scope 且先于本计划存在）
- [x] 旧码字符串消费方核对结论记录在 daily log（每处一行）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 门禁语义落地（不只是脚本存在：负样例可红 + 修复前真实可红 + 修复后真实绿）
- [x] focused verification 已完成（正反样例 + 受影响模块测试）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift（13 处存量重复全部在本计划内修复，未降级）
- [x] 受影响 owner docs 已同步（error-handling.md + 设计 §7）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者独立复跑脚本正反样例与真实扫描，确认门禁真实可红可绿（含 KafkaErrors 前缀形态、NopAuthErrors status 形态的形态级正样例验证）
- [x] nop-ib test（受影响模块）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### 前缀-模块一致性检测与 i18n key 一致性检测（设计 §7 后两项）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: owner doc `docs-for-ai/02-core-guides/error-handling.md`「**ID 命名空间跨模块为有意为之**」条目明文裁定跨模块命名空间合法（如 `nop.err.ai.agent.invalid-arg` 持于 nop-ai-core），前缀=模块的硬校验会与已记载约定系统性冲突；在 owner 约定修订前该检测无正确规则可依。设计 §7 该两项按本裁定收敛。
- Successor Required: `no`（若未来 owner doc 收紧命名空间约定，再立新工作项）
- Successor Path: 无（挂靠 `error-handling.md` owner 约定演进）

## Non-Blocking Follow-ups

- WI11（错误聚合）/WI12（traceId 索引）为 roadmap 后续工作项。

## Closure

Status Note: WI10 交付完成：重复 errorCode CI 门禁（四种 define 形态、不可解析实参显式失败、yaml 重复键、fixture 自证可红）+ 存量 13 处 copy-paste 重复码全部修复（第二常量独立码 ID）+ 消费方同步（cli i18n re-key、metadata 断言）。审计者复跑扫描与正反样例全 PASS；in-scope 模块测试全绿。前缀/i18n-key 检测按 owner 约定裁定不做。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2617-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2617-closure-auditor
- Evidence:
  - 审计者复跑真实扫描 exit 0（2867 定义/172 文件零重复）；自建正反 fixture：duplicate 对被 flag、非字面量/非 final 常量拼接被 flag（无静默跳过），并验证前缀形态（KafkaErrors 风格）与 status 形态（NopAuthErrors 风格）正样例均正确解析进 census
  - 5 处修复点 live 复核 PASS（Core/Biz/Orm/GraphQL/RecordMapping）；每个旧码字符串在全仓 *Errors.java 中恰好出现一次
  - 消费方同步 PASS（cli i18n zh/en re-key + 描述按第一常量语义修正；metadata 测试断言新码）
  - 测试证据：job-mxtwkdpd-16（nop-core 606/0）+ job-mxtwkdpd-17（nop-metadata-service 1420/0）；唯一失败 nop-ai-code-analyzer 为环境性 IoC 缺 bean（out-of-scope、先于本计划）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0
  - Minor 非阻塞备忘：fixture 模式 exit 语义与真实扫描相反（0=有 violation=自证通过），脚本 header 待补注释（follow-up）

Follow-up:

- <<
