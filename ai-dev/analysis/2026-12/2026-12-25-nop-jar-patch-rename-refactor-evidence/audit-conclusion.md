# 2670 Phase 4 nop-refactor 证据审计结论（WI68）

Date: 2026-12-25。Auditor: plan2670-executor-p4（independent re-parse of every archived RefactorResult, not a trust of the Phase 1 README tables）。

## Audit method

对目录内全部 `*apply*.json` 重新解析（每个文件为 nop-refactor CLI 运行日志 + 内嵌 RefactorResult JSON；JSON 载荷自首个独立 `{` 行起）：

- 校验 `edits` 非空（rewrite 固定点 pass 除外，见下）
- 校验 `verification.parseOk == true`
- rename 项校验 `verification.symbolIntact == true`
- 逐条审核 `nonApplied` 条目（含 reason/path/detail）

## Per-file results

### rename-1..9（9 个 nop-refactor rename apply）— 全部 PASS

| file | edits | parseOk | symbolIntact | nonApplied |
|---|---|---|---|---|
| rename-1-NopJarPatchMain.apply.json | 16 | true | true | 0 |
| rename-2-NopJarPatchMainTest.apply.json | 1 | true | true | 0 |
| rename-3-JarPatchErrors.apply.json | 307 | true | true | 0 |
| rename-4-JarPatchException.apply.json | 384 | true | true | 0 |
| rename-5-JarPatchContainerReader.apply.json | 90 | true | true | 0 |
| rename-6..9-OwnershipTable nested (Abstract/Collision/Reserved/Ownership) | 4/3/3/4 | true | true | 0 |

### rewrite-package.*（机械改写 passes）— PASS

- 全部有效 RefactorResult passes `parseOk=true`；`symbolIntact` 为 null 属预期（该字段是 rename face 专属，rewrite face 恒 null）。
- pass 1（apply.json）edits=446；后续逐文件 edits：apply2=4（2 files）、apply3=54（21 files，conflict 4）、apply4=2（1）、apply5=0（固定点）、apply6=18（7 files，conflict 1）、apply7=1（1）、apply8=0（固定点）、apply11=3（3）、apply12=0（固定点）、apply15=8（4）、apply17=3（3）。编号缺口 apply9/10/13/14 为未归档的 scratch/失败尝试；apply16 与 rewrite-ctors 为仅日志（无 RefactorResult JSON）的规则 pattern 编译失败尝试，均已闭环（见下）。
- nonApplied 逐项审核结论：
  - **OUT_OF_SCOPE（43）**：同一批非 Java 目标（json=48, bin=2, sha256=8, md=2, der=4, class=151, exec=2, lst=8, dumpstream=2, txt=40，detail 原文在 nonApplied[0].path="(skipped targets)"）在每轮重复报告——rewrite face 对非 Java 扩展按设计跳过，非漏改；`class` 文件属构建产物，`txt/json` 属 fixtures/文档非符号面。豁免成立。
  - **CONFLICT（pass1=12, apply3=4, apply6=1）**：Phase 1 README 已逐行核对 planned-diff 加/删行数（446/446）证明为「短前缀规则已改写同字节且替换文本相同」的良性重叠，无静默漏改；最终 `git grep io\.nop\.jarpatch -- nop-tools` = 0 独立佐证收敛。
  - CONFLICT 计数逐轮下降至固定点，无新增，无未收敛项。

### 已知失败但已闭环的尝试（非静默跳过）

- `rewrite-ctors.apply.json` + `.err`（2199B；日志文件，无 RefactorResult JSON）：ctor 规则 pattern 编译失败（`private JarPatchErrors()` 非法 pattern）——9 处构造器声明按 Phase 1 README capability gap #4 手工修正并留档，不属「本可由 nop-refactor 完成却手工做」的静默旁路（工具自身拒绝该 face，README 引 tool 拒绝原文）。
- `rewrite-package.apply16.json` + `.err`（2397B；日志文件，无 RefactorResult JSON）：含 FQN 链的 lit-site 规则 pattern 编译失败——同 site 由 apply17（edits=3, parseOk=true）以拆分规则完成，闭环。

## Capability gaps（承 Phase 1 README，coordinator 关注面不变）

1. 通用限定名前缀改写不可表达 → per-site literal rules（9 sites）。
2. rename face 对 FQN.MEMBER mention / nested-type import fail-closed → 9 文件手工前置规范化。
3. rename 不移动文件 → 目录 git mv 手工。
4. 类型改名不改构造器声明 → 9 处构造器 + 1 处 bare nested-type use 手工。
5. 本机无 nop-cli/GraphQL host → standalone NopRefactorCli + _tmp bootstrap launcher。

## Conclusion

**PASS**：9 个 rename apply（edits 非空、parseOk=true、symbolIntact=true、nonApplied=0）+ rewrite 全部 passes（parseOk=true、nonApplied 全部为已分类的 OUT_OF_SCOPE/良性 CONFLICT、固定点收敛）+ 2 个已闭环的失败尝试均有留档与手工 fallback 记录。无静默漏改证据。
