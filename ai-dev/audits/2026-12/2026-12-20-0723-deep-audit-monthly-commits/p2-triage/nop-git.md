# P2 Minor 批量核查台账 — nop-git（批次 nop-git，2026-12-21）

统计：共 9 条 — fixed 9（其中 F-nop-treesitter-01 缓存总槽数上限子项 skip，F-07 核心侧 pathspec 过滤按备选方案改 usage 错误）| test 4 个新测试类 16 用例全绿 + 既有回归 89 用例全绿 | skip 0 | already-fixed 0 | concurrency-analysis（并入 F-11 处置说明）

**验证 job id**（nop-ib `test -pl`）：新测试 nop-git-core job-mxv73wn0-567（GitPolicyTriageTest 7/7、JGitRepositoryServiceTriageTest 4/4）、nop-git-cli job-mxv73wn0-572（CliTriageTest 3/3）、nop-treesitter job-mxv73wn0-576（TSTreeCacheAccessTest 2/2）；既有回归 job-mxv73wn0-581（GitPolicyEngineTest 14、GitPolicyBypassTest 8、GitPolicySubdirOpenTest 3）与 job-mxv73wn0-585（CliPolicyTest 11、CliParityTest 46、CliOpsSemantics2650Test 7）——全部 0 failed。

### F-nop-git-06 CLI 守卫与 facade 的 review 批准键不一致
- 判定：fixed
- 处置：批准缓存键改为规范化键 `operation|flags|verdict.reason()`（`DefaultGitPolicyEngine.approvalKey`，audit 的 reviewSources 查找同步改用该键）；facade 侧补齐 CLI 侧的 flag 集使键一致：`checkout` create 时加 `-b`、`push` setUpstream 时加 `-u`（`JGitRepositoryService.checkout/push`）。paths 不入键（facade 展开 pathspec、CLI 保留字面参数，纳入会重新弹提示）。
- 验证：GitPolicyTriageTest#reviewApprovalMatchesAcrossRawCommandSpellings

### F-nop-git-07 `git diff [--] <path>` 静默忽略 pathspec
- 判定：fixed
- 处置：按台账备选方案落地「不支持则报 usage 错误」：`DiffCommand` 对非空 paths 返回 exit 129 并输出 error 行；`--cached` + `<rev>` 同给也返回 129（原先 rev 被静默丢弃）。顺带修复 `--` 分隔符后首参被误判为 rev 的解析 bug。核心 diff 做路径过滤（改 DiffOptions 加 paths 字段）成本/风险更高，记遗留。
- 验证：CliTriageTest#diffPathspecIsUsageError / #diffCachedWithRevIsUsageError

### F-nop-git-08 diff 全量读入工作区文件、未关闭 ObjectReader/TreeWalk
- 判定：fixed
- 处置：`JGitRepositoryService`：工作区侧读入前 `Files.size()` 判定，>16MB（`MAX_WORKTREE_DIFF_BYTES`）按 binary 处理（与对象库侧 isLarge 保护对齐）；`treeParser` 的 ObjectReader 改 try-with-resources；`detectRenames(ObjectId,…)` 的 TreeWalk 改 try-with-resources。
- 验证：JGitRepositoryServiceTriageTest#largeWorktreeFileDiffReportsBinary（17MB 文本文件报 binary、0/0 行数）

### F-nop-git-09 expandPathspec 全树遍历 + 审计路径无界 + prefix 误匹配
- 判定：fixed
- 处置：(1) `JGitRepositoryService.add` 仅当 policy 活跃且 `hasPathRules()`（`IGitPolicyEngine` 新 default 方法，`DefaultGitPolicyEngine` 返回 `!config.pathRules().isEmpty()`）才展开；展开改 `Files.walkFileTree` + `preVisitDirectory` 提前剪掉 `.git`、`visitFileFailed` 跳过不可读项（不再全树炸 IOException）。(2) 审计行 paths 截断到 50 条并记 `pathsTruncated`（`DefaultGitPolicyEngine.audit`）。(3) 修复恒真 else-if：`rel.equals(filepattern)` 精确匹配，`src` 不再命中 `srcfoo/bar`。
- 验证：JGitRepositoryServiceTriageTest#pathspecExpansionDoesNotMatchSiblingPrefix（deny srcfoo/** 下 add src 不再被误拒）；hasPathRulesReflectsConfiguration

### F-nop-git-10 Wave4Ops 若干语义偏差
- 判定：fixed
- 处置：`Wave4Ops`：(1) `rm` force 时绕过 JGit RmCommand 的未提交修改检查（先 cached 删索引再删工作区文件）；(2) push 上游配置移到 `cmd.call()` 且远端拒绝检查全部通过之后写入；(3) merge 策略 `RESOLVE`→`RECURSIVE`；(4) `cherryPick` 去掉死参数 `Consumer`（唯一调用方 `JGitRepositoryService.cherryPick` 同步），FAILED（newHead==null）抛 `NopGitException` 而非静默返回 null，返回 commit 填充真实 parentIds。
- 验证：JGitRepositoryServiceTriageTest#rmForceRemovesModifiedFile / #cherryPickFailsLoudlyAndFillsParents（merge 策略与 push 上游顺序为行为级修改，无本地远端 fixture，未单独建测）

### F-nop-git-11 策略引擎共享状态与审计健壮性
- 判定：fixed（第 (4) 子项按豁免精神修复为显式诊断，非异常语义问题）
- 处置：`DefaultGitPolicyEngine`：(1) `approvedRequests`/`reviewSources` 改 `ConcurrentHashMap.newKeySet()`/`ConcurrentHashMap`（引擎 CLI+facade 共享实例，确实可被并发触达）；(2) `escape()` 补齐 `<0x20` 控制字符 → `\uXXXX`；(3) 审计写失败降级为 reviewOut（stderr）warning，不再在操作完成后抛异常；(4) `GitPolicyLoader` 对 `review_timeout_seconds` 显式类型校验，非数字字符串抛带字段名的 NopGitException。
- 验证：GitPolicyTriageTest#auditEscapesControlCharacters / #auditWriteFailureDegradesToWarning / #reviewTimeoutRejectsNonNumericString

### F-nop-git-12 `rev-parse --is-inside-work-tree` bare 恒 true
- 判定：fixed
- 处置：`IGitRepositoryService` 增加 `isBare()`（实现：`repository.isBare()`），`RevParseCommand` 输出 `svc.isBare() ? "false" : "true"`。
- 验证：CliTriageTest#revParseInsideWorkTreeBareVsNormal（bare→false、worktree→true）

### F-nop-git-13 路径规范化不解析符号链接 + `:main` 删除 refspec 未标 --delete
- 判定：fixed
- 处置：`GitRequests.canonicalize` 对磁盘上已存在的路径 `toRealPath()` 后再相对化（不存在路径保留逻辑形式）；`Builder.refspec` 对 `:<target>`（src 为空、dst 非空）追加 canonical `--delete` flag 并记录目标分支。`evaluateBranch` 的 push `--delete` 分支此前只查 operation=="branch"，push 删除保护分支由 `allow_direct_push`+targetBranch 路径覆盖（现状语义已可拦截，未额外改引擎）。
- 验证：GitPolicyTriageTest#canonicalizeResolvesSymlinksForExistingPaths / #refspecColonTargetMarksDelete

### F-nop-treesitter-01 TSTree 暴露内部可变缓存
- 判定：fixed（第 (2) 缓存上限子项 skip：上限需全局槽数预算与淘汰策略，成本远超收益——缓存槽数受 `CACHE_MIN_SLOTS>=16` 门槛约束，单个树的宽节点数量与树规模同阶且随树生命周期结束释放；已在 `TreeNavigator` javadoc 注明依赖关系）
- 处置：`TSTree` 两个 `public ConcurrentHashMap` 访问器降为 private，改为窄接口 `childTable/cacheChildTable(int,int[])`、`hiddenCount/updateHiddenCount(int,int,int)`（跨包无法 package-private，窄化后调用方不能再清空/投毒整个 map，且 map 实现移出公共 API）；`TreeNavigator.cacheHiddenCount` 改经 `updateHiddenCount` 的 compute 内 fresh 数组替换，不再原地改写已发布数组。`compat/TSTree.lineIndex()` 的 DCL 核查确认无问题，未改。
- 验证：TSTreeCacheAccessTest#hiddenCountFillReplacesInsteadOfMutating / #childTableCachePublishesFirstWinner

---

遗留 / 冲突：
- 共享 reactor 多次被并行批次的 in-flight 文件打断（nop-graphql-core TestGraphQLWebServiceTraceScope、nop-observability TraceScope、nop-wf-core、nop-dao、nop-benchmark-stream maven-delegate 等均为他批次临时态，非本批次模块）；nop-git-core/cli、nop-treesitter 最终编译+测试均确认通过。
- F-07 核心侧 pathspec 真过滤（需 DiffOptions 加 paths 字段）、F-10 merge 策略/push 上游顺序的专项 fixture（需本地 bare 远端）未建，记 watch-only。
- F-11 并发分析：引擎实例由 CLI 守卫与 facade 在同一进程共享，IoC 场景（nop-git-ioc policyPath 注入单例 bean）可被多线程并发触达 → 集合改并发安全的修复为真实必要，非过修。
- git status：本批次未 commit（共享 worktree 纪律），改动 11 个文件（nop-git 9、nop-treesitter 2）+ 新增测试 4 个。
