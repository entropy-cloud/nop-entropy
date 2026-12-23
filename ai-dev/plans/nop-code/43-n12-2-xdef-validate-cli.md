# 43 N12.2 — nop-code xdef 离线校验命令

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: roadmap M12 N12.2（M9 场景 B 合规缺口回灌，`ai-dev/audits/2026-12/m9-acceptance-report.md`）
> Related: plan `42-n12-1-content-search-cli.md`、`41-n9-m9-acceptance-execution.md`

## Purpose

补齐 M9 场景 B 合规缺口：开发产物（ORM/WF/batch 等 XML）在离线 package 时**不做 xdef 校验**（两 arm 均产出 schema 违规 XML 且 BUILD SUCCESS）。本计划为 nop-code CLI 新增 `validate` 命令——对指定 XML 文件按其 `x:schema` 指向的 xdef 做离线结构校验，输出违规明细与 exit code，使开发/agent 自检平台合规。

## Current Baseline

- CLI 入口 `NopCodeRootCommand`（picocli）；`CliCommandSupport.resolveProjectPath` 共享 helper（plan 42）；exit 约定 0/1/2。
- xlang 校验机制（M9 场景 B 评分中实证可用）：xdef 定义于 `_vfs/nop/schema/**`（orm/orm.xdef、wf/wf.xdef、task/batch.xdef 等）；XDSL 校验链 = XNode parse → IXDefinition → 结构校验（`DslModelParser`/`SchemaLoader`/`XDslValidator` 家族，`TestRuleDslModelLoading`/plan 38 xdef 测试为使用先例）。
- 场景 B 实证违规形态：batch.xdef 根级 `<listener>` 不存在、`@BizModel` 前缀违规（Java 注解面，本命令不覆盖）、orm/wf 良性形态。

## Goals

- `validate` 命令：`validate --files <f1,f2,...> [--format json|text]`——逐文件：parse XNode → 读 `x:schema` 属性 → 经 xlang 校验链加载并校验 → 输出 per-file 结果（valid / violations[message+line]）；全部 valid → exit 0，任一违规 → exit 1，文件缺失/无 x:schema → 显式失败（exit 1，非静默）。
- focused tests：合法 orm/wf fixture 通过；缺根元素/未知子元素/缺必填属性 fixture 显式违规；无 `x:schema` 显式失败；批量混合文件 exit code 语义。
- 真实仓库冒烟：对 `_tmp/m9-scenario-b/arm1/arm2` 的产物校验（复现场景 B 发现的违规被命令捕获）。

## Non-Goals

- 不做 Java 注解面校验（@BizModel 前缀等——非 xdef 范畴，M9 报告已单列）。
- 不修改 xlang 校验器本身。

## Scope

### In Scope

- `nop-code-cli` `ValidateCommand` + 注册 + focused tests（CodeCliTestSupport harness）。
- 真实仓库冒烟存档；roadmap N12.2 勾选（coordinator）；daily log；closure audit。

### Out Of Scope

- Java 注解合规校验、xdef 内容修改、GraphQL 面。

## Execution Plan

### Phase 1 - validate 命令 + tests

Status: completed
Targets: `nop-code-cli` src/main + src/test

- Item Types: `Feature`

- [x] `ValidateCommand`：`--files` 逗号分隔 + `--format`；校验链沿 xlang 公共 API（评审已定锚，执行期确认）：`XNodeParser.instance().parseFromText(loc, text)` → 读 `x:schema` 属性 → `SchemaLoader.loadXDefinition(schemaPath)` → `SchemaLoader.validateNode(node, xdef.getRootNode(), true)`（`io.nop.xlang.xmeta.SchemaLoader`，内部走 `XDslValidator` + `XDefConstraintValidator`，fail-fast 抛 `NopException`，不复制校验逻辑、复用平台 xdef 资源）；violation 输出含文件、位置、消息；exit 语义同 plan 42 约定（全 valid 0 / 违规或缺失 1）。依赖已就绪：nop-code-cli → nop-code-service → nop-code-core → nop-xlang → nop-xdefs（shaded jar 自带 `_vfs/nop/schema`，无 pom 改动）。注意：nop-runner/nop-cli-core 已有 `CliValidateCommand`（loadComponentModel 路线，非本命令复用对象）。
- [x] 测试需 VFS/容器引导：`TestValidateCommand` 仿 `TestIndexCommandContainer` 继承 `JunitAutoTestCase`（localDb 即可），内部仍走 `CodeCliTestSupport.execute` argv 面。fixture 选用最简真实 xdef：`/nop/schema/validator.xdef`。
- [x] focused tests：合法 fixture 通过 + 三类违规 fixture 显式失败 + 无 x:schema 显式失败 + 混合批量 exit code。

Exit Criteria:

- [x] 命令注册且 focused tests 全绿
- [x] 真实仓库冒烟：场景 B 产物违规被捕获（arm1 batch `<listener>`）在档
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 收口验证

Status: completed

- Item Types: `Proof`

- [x] cli 全包回归 + hollow 0；独立 closure audit APPROVED；`check-plan-checklist --strict` 退出码 0；roadmap N12.2 → done（coordinator）

Exit Criteria:

- [x] 回归全绿 + hollow 0
- [x] audit APPROVED + evidence 回填

## Closure Gates

- [x] validate 命令落地且复用平台 xdef 资源（无校验逻辑复制）
- [x] focused tests + 真实仓库冒烟（场景 B 违规捕获）在档
- [x] 独立子 agent closure-audit APPROVED + evidence（见 Closure 段）
- [x] `check-plan-checklist --strict` 退出码 0

## Deferred But Adjudicated

### Java 注解合规校验

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 注解面非 xdef 范畴（M9 报告已单列），需独立设计
- Successor Required: `no`

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan43（独立 fresh-session 子 agent，未参与实施；impl = impl-plan43 独立子 agent）
- Audit Session: auditor-plan43
- Evidence:
  - R-audit-1 APPROVED（一轮通过；impl 由 impl-plan43 独立子 agent 完成，审计独立复跑全部证据）：ValidateCommand 复用平台校验链（SchemaLoader.loadXDefinition + validateNode，零校验逻辑复制）；4 个新 ERR code 全 NopException 无 raw RuntimeException/空 catch；TestValidateCommand 6/6；cli 全包 262 测试唯一失败为预存 invalidPathArgumentMapsToUsageExitCode（NUL-in-path 未匹配参数 → usage 29 行 stderr，与本计划无关，stash 对照验证）；打包 jar 冒烟复现（valid exit 0 / bogus-child exit 1 undefined-child-node / mixed 逐文件判定 / text 格式）。
  - Gate 5 附注：checklist strict 在证据回填本框后 exit 0（同一编辑内完成，已执行）。
  - Watch-only：roadmap M12 表 N12.1/N12.2 共行 markdown 格式缺陷（HEAD 预存，本次一并修复）。
  - Deferred：Java 注解合规校验（非 xdef 范畴）——诚实裁定。
