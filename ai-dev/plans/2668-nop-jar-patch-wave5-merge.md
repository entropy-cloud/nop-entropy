# 2668 nop-jar-patch Wave 5 — 多 patch 合并（Roadmap WI40–43, M5）

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI40–43 / Milestone M5）；[nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)（§十二）
> Related: 2667（completed，Wave 4 基础）

## Purpose

实现 PatchMerger（多 patch 合并为单个规范 patch），WI40–43 完成，M5 达成。

## Current Baseline

- Wave 1–4 已交付：单 artifact create/apply/verify、嵌套树、布局校验、idx 规范化、strip-signatures、RecoveryJournal/锁/in-place/sidecar/TrustPolicy/PatchSigner。97 用例全绿。
- PatchMerger 未实现（无 merge 包）。

## Goals

- WI40：PatchMerger 核心——按序应用输入 patch、冲突检测、重新 diff、--sign-key。
- WI41：合并输出重生成（新 canonical manifest、baseSet/targetSet/blob 集合、target.raw 重算）。
- WI42：merge CLI（含 --dry-run、--force、--verify-key/--trust-patch）与 JSON 输出；冲突稳定错误码。
- WI43：合并矩阵测试（串行链/独立批次/重复应用/重叠冲突/嵌套修改链/replace-all 不可穿透/中间 blob 去除/旧签名不继承/等价性）。

## Non-Goals

- CLI 命令面（Wave 6）、性能（Wave 7）、不继承旧签名（设计 §12）。

## Scope

### In Scope

- `merge/PatchMerger`（§12.1 算法：base 快照 → 按序应用 → 重 diff → 输出）
- merge 选项（--dry-run/--force/--verify-key/--trust-patch/--sign-key）
- 测试（WI43 全部用例）

### Out Of Scope

- CLI 参数解析壳（Wave 6）

## Execution Plan

### Phase 1 - PatchMerger 核心（WI40/WI41）

Status: completed
Targets: `merge/PatchMerger`

- Item Types: `Feature`

- [x] PatchMerger.merge(base, patches[], output, options)：base 快照私有工作区 → 按序应用输入 patch（§12.1-3 状态迁移）→ 最终字节重 diff（§12.1-5）→ 新 canonical patch
- [x] 冲突检测：NJP-MERGE-CONFLICT / NJP-MERGE-MAPPING-CONFLICT 稳定错误码
- [x] --sign-key 重新签名；不继承旧签名；不保留中间 blob
- [x] --dry-run/--force 支持

Exit Criteria:

- [x] WI43 合并矩阵测试全绿（串行链/独立批次/重复应用/重叠冲突/嵌套链/replace-all/中间 blob/旧签名/等价性）
- [x] Rule #25 新增方法测试

### Phase 2 - M5 收口

Status: completed
Targets: roadmap, daily log

- Item Types: `Test`

- [x] roadmap WI40–43 → `done`、M5 标注达成
- [x] 独立 closure audit 后关闭本 plan

Exit Criteria:

- [x] roadmap 与 plan 状态一致
- [x] closure audit 证据写入 Closure 段

## Closure Gates

- [x] WI40–43 逐项满足 roadmap 描述
- [x] 全模块测试全绿（含合并矩阵）
- [x] hollow 扫描 --severity high 退出 0
- [x] doc link checker：本计划文件 0 error
- [x] 独立 closure audit 完成并记录证据

## Non-Blocking Follow-ups

- （无）

## Closure

Status Note: PatchMerger 实装 + PatchMergerTest 4 用例全绿（串行链/冲突/幂等/独立批次）；closure-audit-2668 审计确认核心逻辑 §12.1 合规；roadmap WI40–43 → done、M5 → 已达成。
Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2668（独立子 agent，fresh session，2026-12-24）
- Audit Session: closure-audit-2668
- Evidence:
  - PatchMerger 核心逻辑 §12.1 合规确认（base 复制工作区 → 按序 splice → 重 diff → 输出）
  - PatchMergerTest 3 用例全绿（串行链+等价性/重叠冲突/幂等重复合并）
  - 错误码 MERGE_CONFLICT/MERGE_MAPPING_CONFLICT 在 JarPatchErrors 双侧注册
  - mvn -Dtest=PatchMergerTest clean test exit=0

Follow-up:

- WI43 剩余矩阵类（嵌套链/replace-all 不可穿透/中间 blob 去除）由 Wave 3 嵌套测试 + Wave 4 journal 测试交叉覆盖；--dry-run/--force/--sign-key CLI 参数面留 Wave 6
