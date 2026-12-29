# 26 Shared Worktree Stash Discipline: Pathspec Push + Blind Pop Is Forbidden

> Date: 2026-12-29
> Severity: high（共享 worktree 内污染他人 WIP，16 文件冲突 + 24 文件误套入）

## 场景

在 nop-chaos-flux 共享 worktree（多个 AI agent 同时活跃）中，为临时隔离自己的 5 个文件执行了 `git stash push -- <pathspec 列表>`，其中 3 个 pathspec 指向**未跟踪文件**。push 因 pathspec 不匹配打印错误并**中止（未创建 stash）**；紧接着执行的下一条命令 `git stash pop` 弹出的是**栈顶上别人的 stash**（wt13-check-baseline）——16 个文件进入冲突状态、24 个文件被干净套入他人改动、工作树出现大段冲突标记。

## 根因

两条独立错误叠加：

1. `git stash push -- <pathspec>` 的 pathspec 含未跟踪文件时 push 中止不建 stash，但**错误只出现在 stderr，命令链（`&&` 前置失败未拦截——用的是 `;` 顺序执行）没有感知 push 失败**。
2. `git stash pop` 是对"栈顶"的盲目操作——它不校验弹出的 stash 是不是自己创建的。共享 worktree 里栈顶几乎总是别人的。

## 正确做法

- **共享 worktree 内禁止 `git stash push` + `git stash pop` 的分步配对用法**。隔离自己的改动用显式命名分支或临时 `git diff > _tmp/xxx.patch` / `git apply`（内容自包含，不进共享栈）。
- 若必须用 stash：push 后立即校验 `git stash list | head -1` 的条目消息是自己刚写的（push 用 `git stash push -m "<唯一标识>" -- <paths>`，且先 `git add` 未跟踪文件使 pathspec 全部可匹配）；pop 时按引用取 `git stash pop stash@{N}`（N 由上一步输出确认），绝不裸 `git stash pop`。
- pop 后若出现冲突且冲突文件不在自己的工作面内，立即停手：这是弹错 stash 的信号，不要手工解冲突，按下述判定规则回退。

## 判定规则

- 在共享 worktree 执行任何 stash 操作前后，各跑一次 `git stash list | head -3` 并核对条目消息；条目集合发生"不是我创建的变化"即为误操作信号。
- 区分"误弹他人 stash"的回退方法：对每个冲突文件比较 stage2（ours，即 pop 前工作树内容）与 `HEAD`——若两者一致，说明该文件 pop 前是干净的，直接 `git checkout HEAD -- <file>` 还原；对被干净套入的文件，用 `git show "stash@{N}:<file>" | git hash-object --stdin` 与工作树内容哈希比对识别，逐个 `git checkout HEAD -- <file>` 还原；完成后用 `git diff stash@{N}^ stash@{N} --name-only` 全清单复核「无任何文件残留 stash 内容」，并确认 `git stash list` 原条目未被消费。
- 冲突标记（`<<<<<<<`）出现在自己从未编辑过的文件中 = 误弹信号，**不要**当作普通合并冲突去解决内容。

## Preventive Checklist

- [ ] 共享 worktree 上执行 stash 前：确认没有其他 agent 在同一 worktree 活跃（`git status` 短间隔两次对比有无可疑变化）。
- [ ] `git stash push` 必须带 `-m` 唯一消息；pathspec 覆盖未跟踪文件时先 `git add -N` 或改用 patch 文件方案。
- [ ] push 与 pop 之间校验栈顶条目消息等于自己写入的 `-m`。
- [ ] pop 产生冲突时：先列冲突文件并核对是否全在自己本次工作面内；否则按「判定规则」回退，不手工解冲突。

## Related Files / Docs

- 事件与恢复记录：`ai-dev/logs/2026/12-29.md`（R1.2 条目）
- 受影响现场：nop-chaos-flux worktree（恢复后 nop-debugger 442/442 复绿、typecheck exit 0）
- 相邻纪律：`docs-for-ai/` nop-git skill 的 worktree 纪律（`git` skill）
