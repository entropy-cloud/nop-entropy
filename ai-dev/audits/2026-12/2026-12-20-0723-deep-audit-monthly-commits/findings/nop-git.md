# nop-git 审查结果

## 范围与覆盖
- 读取的 patch 文件：
  - `parts/nop-tools_nop-git.part1.patch`（5469 行，4 次分块**完整读完**；cli 12 个类 + core 的 api 包、JGitRepositoryService、JdkBaseline、Wave4Ops、WorktreeSupport、DefaultGitPolicyEngine）
  - `parts/nop-tools_nop-git.part2.patch`（1299 行，**完整读完**；policy 包其余类、nop-git-ioc、nop-git-server）
  - `html/modules/nop-tools_nop-treesitter.patch`（339 行，**完整读完**；TSTree、compat/TSNode、compat/TSTree、cursor/TreeNavigator）
- 未覆盖/跳过：无。（任务描述提到的 bundle / 子进程调用在 diff 中不存在：nop-git 全部走 JGit 进程内 API，无 `ProcessBuilder`/shell；nop-treesitter 的 Arena 是纯 Java `int[]`，无 FFM/原生内存，故无对应关闭义务。）
- 验证方式：除读源码外，用 `nop-git-cli/target/nop-git-cli.jar`（今天 01:12 构建，堆栈行号与 HEAD 一致）和 jgit 7.7.1 jar 在 `_tmp/review-2026-12-20/scratch-nop-git/` 下做了实测，下文标「实测」的结论均有复现。

## Findings

### [Blocker] F-nop-git-01 策略守卫可被「在子目录执行」完全绕过（无审计、无拒绝）
- 位置：`nop-tools/nop-git/nop-git-core/src/main/java/io/nop/git/policy/GitPolicyLoader.java:39-41`；`.../core/JGitRepositoryService.java:94-95`；`.../cli/GitCompatCli.java:158-160`；`.../ioc/GitIocFactory.java:49-52`
- 证据：
  ```
  // GitPolicyLoader.loadLayers(projectRoot, userFile)
  : projectRoot.resolve(".nop-git").resolve("policy.yaml"));   // 只看传入目录，不向上查找仓库根
  // GitCompatCli.run
  File workDir = dir != null ? dir.getAbsoluteFile() : new File(".").getAbsoluteFile();
  ... DefaultGitPolicyEngine.load(Path.of(GitRequests.canonicalPath(workDir)), err);
  ```
- 问题：项目层 `policy.yaml` 固定按 `<cwd>/.nop-git/policy.yaml` 查找，而 cwd 可以是仓库内任意子目录（AI 工具 `cd` 进模块目录是常态）。在子目录执行时找不到项目层 → `layers.isEmpty()` → 返回 `InactiveEngine`，CLI 守卫与 facade 守卫同时短路：不拦截、不写审计。API 路径 `IGitRepositoryService.open(workDir)`（`JGitRepositoryService.open` 第 94-95 行）与 `GitIocFactory.openRepository` 同理。**实测**：仓库根放 `mode: enforce / default_effect: deny`，根目录 `git worktree list` → `fatal: policy denied` 且有审计行；`cd sub && git worktree list` → 正常输出 exit 0、无审计行；`cd sub && git worktree add ../wt_x`（builtin 中属 review 操作）→ 无人确认直接成功、无审计。即 enforce 策略（含受保护分支 push、review）对任何子目录调用全部失效。
- 建议：在加载策略前先定位仓库根（`RepositoryBuilder.findGitDir(workDir)` → `getWorkTree()`，或向上查找 `.git`），以仓库根作为 `projectRoot`；CLI 与 `open()` 共用同一解析；`GitIocFactory.policyPath` 同样相对仓库根解析。补回归测试：子目录调用必须得到与根目录相同的 verdict 和审计行。

### [Major] F-nop-git-02 `git add <glob>` 静默成功但什么都不暂存
- 位置：`nop-tools/nop-git/nop-git-cli/src/main/java/io/nop/git/cli/AddCommand.java:62`；`.../core/JGitRepositoryService.java:436-451`（`doAdd` → `git.add().addFilepattern(filepattern)`）
- 证据：
  ```
  private static boolean failsPathspecCheck(...) {
      if (pattern.equals(".") || pattern.contains("*"))
          return false;          // 含通配符直接跳过「未匹配」检查
  ```
- 问题：JGit `AddCommand.addFilepattern` 按 pathspec 前缀处理，不支持 git 的 glob/`**`/绝对路径 pathspec。含 `*` 的模式跳过失败检查后调用 `svc.add(pattern)`，结果为空且无异常 → exit 0。**实测**：`git add 'secret.*'`（工作区有未跟踪 `secret.pem`）→ exit 0，`git status` 仍 `?? secret.pem`；绝对路径 add 同样 exit 0 无效果。这正是该类注释里声明要修复的「静默丢失暂存请求」缺陷的另一形态，会误导 AI 认为已暂存。
- 建议：要么自行做 glob 展开（复用 `expandPathspec` 的遍历 + `PathMatcher`）后逐文件 `addFilepattern`，要么对未匹配到任何路径的 pattern 抛 `NopGitException("pathspec '<p>' did not match any files")`。

### [Major] F-nop-git-03 `git mv` 可把文件移出仓库，且非原子、不支持目录目标
- 位置：`nop-tools/nop-git/nop-git-core/src/main/java/io/nop/git/core/Wave4Ops.java:126-136`
- 证据：
  ```
  Files.move(repository.getWorkTree().toPath().resolve(oldPath),
          repository.getWorkTree().toPath().resolve(newPath));
  git.add().addFilepattern(newPath).call();
  git.rm().addFilepattern(oldPath).setCached(true).call();
  ```
- 问题：(1) `oldPath/newPath` 未做 `normalize()` + 仓库根包含性校验，**实测** `git mv a.txt ../outside.txt` → exit 0，文件被移到仓库外，索引显示 `D a.txt`（数据被移出受策略保护的仓库；策略路径规则按「仓库相对」书写，对外部绝对路径不生效）。(2) 不处理「目标是已存在目录」这一最常见的 `git mv f dir/` 用法，**实测** exit 128（`mv failed: .../src`）。(3) 文件移动成功后 `add`/`rm` 若失败不回滚，工作区与索引不一致。(4) 无 `ATOMIC_MOVE`。
- 建议：解析两路径为 `realPath` 并校验 `startsWith(workTree)`；目标为目录时拼 `target/fileName`；先更新索引、失败时把文件移回；补「越界路径抛英文 NopGitException」测试。

### [Major] F-nop-git-04 `git worktree add <path>`（无 `-b`）把新 worktree 挂到主 worktree 的当前分支
- 位置：`nop-tools/nop-git/nop-git-core/src/main/java/io/nop/git/core/WorktreeSupport.java:180-185`
- 证据：
  ```
  String headLine = options.detach()
          ? commitId.name()
          : "ref: refs/heads/" + (checkoutBranch != null ? checkoutBranch
          : currentBranchOrMaster(repository));
  ```
- 问题：`checkoutBranch` 为 null 时回退为主仓库当前分支名，于是在新 worktree 的 admin `HEAD` 写入同一个 `refs/heads/<branch>`。原生 git 明确禁止两个 worktree 检出同一分支。**实测**：`git worktree add ../wt_x` exit 0 后，原生 `git worktree list` 显示 `r [main]` 与 `r/wt_x [main]` 两行同一分支——这是原生 git 拒绝创建的非法状态（原生无 `-b` 时会按目录名自动建新分支）。后续在任一 worktree 的 checkout/commit 行为不可预期。另：第 152 行 `branchCreate` 成功后若后续写 admin/`reset --hard` 失败，分支与 admin 目录残留、无回滚。
- 建议：无 `-b`/`--detach`/具名 commitish 时按原生语义以 `target.getFileName()` 自动建分支（已存在则报错）；用 try/catch 在失败时回滚（删 admin 目录、删新建分支、删 `.git` 指针）。

### [Major] F-nop-git-05 CLI 无兜底异常处理：裸仓库 / 畸形 policy.yaml / 非法数字均打印 Java 堆栈
- 位置：`nop-tools/nop-git/nop-git-cli/src/main/java/io/nop/git/cli/GitCompatCli.java:109`（`run` 仅在 `JdkBaseline` 处 catch）；`.../core/JGitRepositoryService.java:814-820`（`repoPath()`）；`.../cli/LogCommand.java:38`
- 证据：
  ```
  private String repoPath() {
      try {
          return repository.getWorkTree().toPath().toRealPath().toString();   // bare 仓库 getWorkTree() 抛 NoWorkTreeException
  ```
- 问题：类注释承诺「never prints a Java stack trace」，但 `run()` 没有外层 catch。**实测**：(a) `git init --bare` 后 `git -C bare.git status` → `Exception in thread "main" org.eclipse.jgit.errors.NoWorkTreeException` 堆栈（`repoPath()` 在 `guarded` 判活之前就被求值，策略未启用也一样）；(b) `policy.yaml` 写错 `mode: bogus` → `NopGitException` 带堆栈直接冒出（且消息里文件路径重复两遍）；(c) `git log -n abc` → `NumberFormatException` 堆栈。模块自身支持的 `init --bare` 与 `nop-git-server`（服务裸仓库）产生的仓库在 CLI 侧不可用。
- 建议：`run()` 末尾加 `catch (RuntimeException e)` 统一转 `nativeFatal`/`fatal:` 一行文本；`repoPath()` 对 `getWorkTree()==null` 回退 `getDirectory()`；`status()` 等需要工作区的操作在 bare 仓库上抛英文 `NopGitException("this operation must be run in a work tree")`；`-n` 解析失败返回 129。

### [Minor] F-nop-git-06 CLI 守卫与 facade 的 review 批准键不一致，导致重复人工确认
- 位置：`.../policy/DefaultGitPolicyEngine.java:270`；`.../cli/GitCompatCli.java:67`；`.../core/JGitRepositoryService.java:543`
- 证据：
  ```
  String key = request.rawCommand() + "|" + verdict.reason();   // 会话批准缓存键
  // CLI:  command + " " + String.join(" ", args)   → "reset --hard" / "switch -b x"
  // facade: "reset --" + mode + " " + (rev == null ? "" : rev) → "reset --hard " ; "checkout -b x"
  ```
- 问题：CLI 守卫通过（人工输入 yes）后 facade 再次评估同一操作，但 `rawCommand` 不同（尾空格、`switch` vs `checkout`、`push -u origin` vs `push origin `）→ 缓存键不同 → 再次弹出 review 提示；超时后操作被拒。只有走 `NOP_GIT_REVIEW_APPROVED=1` 时才无此问题。
- 建议：批准缓存改用规范化键（`operation|flags|paths|targetBranch|remote|verdict.reason`），或在 CLI 守卫通过后把 facade 请求对象传入以复用同一 `rawCommand`。

### [Minor] F-nop-git-07 `git diff [--] <path>` 静默忽略 pathspec
- 位置：`nop-tools/nop-git/nop-git-cli/src/main/java/io/nop/git/cli/DiffCommand.java:51-52`
- 证据：
  ```
  DiffOptions options = cached ? new DiffOptions(true, null, stat)
          : new DiffOptions(false, rev, stat);      // paths 收集后未使用
  ```
- 问题：`git diff -- file`、`git diff HEAD -- file`、`git diff <rev> <path>` 中 path 被收集进 `paths` 但从未参与过滤，输出整仓 diff 且 exit 0，调用方无法察觉范围被放大；`--cached` 与 `<rev>` 同给时 rev 也被静默丢弃。与模块「no silent noop」原则相悖。
- 建议：按 `StatusCommand.filterByPathspecs` 的做法对 entries/文本做路径过滤；不支持则报 usage 错误（129）。

### [Minor] F-nop-git-08 diff 全量读入工作区文件、未关闭 ObjectReader/TreeWalk
- 位置：`.../core/JGitRepositoryService.java:1165`（`Files.readAllBytes(file.toPath())`）、`:991`（`parser.reset(reader(), treeId)`）、`:804-810`（`detectRenames(ObjectId, AbstractTreeIterator)` 的 `TreeWalk` 未关闭）
- 证据：
  ```
  ObjectLoader loader = repository.open(id);
  return loader.isLarge() ? null : asText(loader.getBytes());   // 对象库一侧有大小保护
  ...
  byte[] bytes = Files.readAllBytes(file.toPath());             // 工作区一侧无任何上限
  ```
- 问题：工作区侧的大文件（GB 级数据文件被修改）会被整体读入内存，`git diff` 可 OOM；`treeParser` 每次 `newObjectReader()` 不关闭；status 路径的 `TreeWalk` 泄漏。
- 建议：工作区侧先 `Files.size()` 判定（超过阈值按二进制/跳过或流式检测）；`reader()` 用 try-with-resources；`detectRenames(ObjectId, …)` 关闭 `TreeWalk`。

### [Minor] F-nop-git-09 `expandPathspec` 每次 `add` 全树遍历，且审计行写入全部路径
- 位置：`.../core/JGitRepositoryService.java:432-458`
- 证据：
  ```
  try (var stream = Files.walk(rootPath)) {
      stream.filter(Files::isRegularFile)
          .filter(p -> !p.startsWith(rootPath.resolve(".git")))   // 过滤发生在遍历之后
  ```
- 问题：(1) 无论策略是否启用都执行，`Files.walk` 会进入 `.git`、`node_modules`、build 产物目录后再过滤，大仓库中每次 `git add <单文件>` 都是 O(仓库文件数)；工作区内任一不可读目录抛 `IOException` 会让所有 add 失败。(2) `git add .` 时请求对象携带仓库内全部路径，审计 JSON 行无界膨胀。(3) `else if (prefix.endsWith("/"))` 分支恒真，`rel.startsWith(prefix 去掉斜杠)` 会把 `src` 误匹配到 `srcfoo/bar`，可能触发错误的路径拒绝。
- 建议：仅当策略活跃且存在 path 规则时才展开；遍历时用 `FileVisitor` 提前跳过 `.git` 与被忽略目录；审计行对 paths 做数量截断并记录 `pathsTruncated`。

### [Minor] F-nop-git-10 Wave4Ops 若干语义偏差
- 位置：`.../core/Wave4Ops.java:118-125`（`rm`）、`:249-254`（`push`）、`:322`（merge 策略）、`:354-377`（`cherryPick`）
- 证据：
  ```
  static void rm(Repository repository, String path, boolean cached, boolean force) {
      git.rm().addFilepattern(path).setCached(cached).call();      // force 未使用
  ...
  repository.getConfig().setString("branch", branch, "remote", remote);   // 在 cmd.call() 之前保存
  ...
  .setStrategy(MergeStrategy.RESOLVE)                                 // 原生默认为 ort/recursive
  ...
  return new NopGitCommit(newHead.getName(), ..., List.of());        // parentIds 恒空；FAILED 状态返回 null
  ```
- 问题：`git rm -f` 对已修改文件会失败（`force` 被忽略）；push 被远端拒绝时上游配置已写入；criss-cross 历史下 RESOLVE 策略产生假冲突；`cherry-pick` 失败（非 CONFLICTING）时 CLI 无输出 exit 0（静默失败），返回的 commit `parentIds` 恒为空，`unused` 参数为死参数。
- 建议：`rm` 透传 `setUpdateIndexedWriter`/自行校验；push 成功后再写上游；使用 `MergeStrategy.RECURSIVE`；cherryPick 对 `FAILED` 抛异常并填充真实父提交、删除死参数。

### [Minor] F-nop-git-11 策略引擎共享状态与审计健壮性
- 位置：`.../policy/DefaultGitPolicyEngine.java:32-35`、`:362-367`、`.../core/JGitRepositoryService.java:803`
- 证据：
  ```
  private final java.util.Set<String> approvedRequests = new java.util.HashSet<>();
  private final java.util.Map<String, String> reviewSources = new java.util.HashMap<>();
  ...
  policy.audit(request, verdict, "ok");     // 操作已执行完成后才写审计
  ```
- 问题：(1) 引擎实例被「CLI 与 facade 共享」且 IoC 场景可能被多线程复用，`approvedRequests/reviewSources` 是非线程安全集合；(2) `escape()` 只处理 `\ " \n \r`，其他控制字符（0x01-0x1F）会写出非法 JSON；(3) 审计写失败（磁盘满/目录只读）在操作成功后抛异常，CLI 报 exit 128 但仓库状态已改变；(4) `reviewTimeoutSeconds` 解析 `(Number).intValue()` 对 YAML 中非数字字符串抛 ClassCastException（被 `load` 包装，消息晦涩）。
- 建议：改用 `ConcurrentHashMap.newKeySet()`/`ConcurrentHashMap`；按 JSON 规范转义 `<0x20`；审计失败降级为 stderr 警告或改为「先写 pending 再落定」；加载时显式类型校验。

### [Minor] F-nop-git-12 `rev-parse --is-inside-work-tree` 在 bare 仓库恒输出 true
- 位置：`nop-tools/nop-git/nop-git-cli/src/main/java/io/nop/git/cli/RevParseCommand.java:53`
- 证据：
  ```
  // native prints true inside a worktree, false in a bare repo
  ctx.out().println("true");
  ```
- 问题：注释承认 bare 应为 false，实现无条件打印 true（且当前 bare 仓库在 `openRepo` 后的其他路径会先抛异常，被 F-05 掩盖）。
- 建议：`repository.getWorkTree() != null ? "true" : "false"`。

### [Minor] F-nop-git-13 路径规范化不解析符号链接，与接口文档矛盾
- 位置：`.../policy/GitRequests.java:180-192`；`.../policy/IGitOperationRequest.java:18-19`
- 证据：
  ```
  // symlinks are not resolved because rule authors write repository-relative globs
  Path absolute = base.resolve(path).normalize();
  // IGitOperationRequest: paths canonicalized (symlink/.. resolution) before matching.
  ```
- 问题：`deny_paths: ["secrets/**"]` 下，通过指向 `secrets` 的符号链接目录（`link/key.pem`）或 `..` 已被处理但符号链接未处理的形式访问，路径规则不匹配。另：`:main` 形式的删除 refspec 在 `allow_direct_push: true`、`allow_delete: false` 时不会被标记 `--delete`（`GitRequests.refspec` 仅识别前导 `+`）。
- 建议：对已存在路径做 `toRealPath()` 后再相对化；refspec 源为空时追加 `--delete` 规范标志。

### [Minor] F-nop-treesitter-01 TSTree 以 public 访问器暴露内部可变缓存，缓存上限论证不成立
- 位置：`nop-tools/nop-treesitter/src/main/java/io/nop/treesitter/TSTree.java:60-83`；`.../cursor/TreeNavigator.java:386-394`
- 证据：
  ```
  public java.util.concurrent.ConcurrentHashMap<Integer, int[]> childTables() { ... }
  public java.util.concurrent.ConcurrentHashMap<Integer, int[]> hiddenCounts() { ... }
  ...
  tree.hiddenCounts().compute(nodeId, (ignored, arr) -> { ... arr[slot] = count; return arr; });
  ```
- 问题：(1) 两个 `public` 方法把内部缓存以可变 Map 暴露给任意调用方（可被清空或投毒），属于过度暴露，且把缓存实现钉进公共 API；(2) 注释称「stays bounded by the few wide nodes」，实际门槛只看单个节点槽数 ≥16，宽节点数量没有上限，缓存随树规模线性增长且生命周期与树相同；(3) `cacheHiddenCount` 在 `compute` 之外对已发布数组做普通写（读者用 `>=0` 哨兵判断，结果正确但有数据竞争，依赖 int 写原子性）。树本身不可变、`adopt` 后 arena 无其他写者（已核对 `TSTree.copy` 是唯一发布前分配点），因此缓存**正确性**无问题；`compat/TSTree.lineIndex()` 的 DCL + volatile 发布正确，二分查找与原线性扫描语义一致（含负偏移边界）。
- 建议：两个访问器降为 package-private，并在 `cursor` 包内通过包内接口访问；若需限制内存，按树节点总数设缓存总槽数上限；`cacheHiddenCount` 用 `compute` 内新建数组替换而非原地改写。

### [Nit] F-nop-git-14 格式/注释类
- 位置与要点：
  - `nop-git-cli/.../package-info.java:3`：注释仍是「Wave 1 占位…在 plan 2577（Wave 2）落地」，已过时且含 plan 编号。
  - `JGitRepositoryService.java`、`Wave4Commands.java` 等：大量行内全限定类名（`io.nop.git.policy.DefaultGitPolicyEngine`、`org.eclipse.jgit.storage.file.FileBasedConfig`）替代 import；`Wave4Ops.java:14-15` import 未按字母序。
  - `JGitRepositoryService.java:733-746`（`toCommit`）：`commitTime` 取提交者时间却配合作者时区偏移，与记录文档「commit time in the commit's own zone offset」不完全一致。
  - `GitOutputFormatter.quotePath`：非 BMP 字符按两个 UTF-16 代理分别八进制转义，原生 git 输出 UTF-8 字节八进制。
  - `GitPolicyConfig.java:187`：`default_effect` 非法值在加载时不校验，多层合并时才抛 `IllegalArgumentException`（无文件上下文）。
  - `NopGitHttpServer.java:98`：bearer token 用 `String.equals` 比较，非常量时间（loopback 默认下风险低）。
  - `Wave4Commands.clone`：`from.getName().replace(".git", "")` 会替换所有出现位置（如 `a.git.git`）。

## 已核对无问题项
- 命令注入：无 shell/子进程路径，全部 JGit API；分支名、ref、路径不会拼进命令行。`--nop-git-internal*` 前缀参数在所有命令入口被剥离，不会漏入业务参数。
- CLI 策略守卫别名归一（`switch`→`checkout`、`worktree <sub>`→`worktree-<sub>`）、push refspec 前导 `+`→`--force`、`--force-with-lease`→`--force`、无 refspec 时以当前分支作为受保护分支判定目标（facade 侧）：逐项核对逻辑成立；`branch -d/-D`、`push --delete/-d`、`push --all`、`commit --amend` 等未实现选项均以 129 拒绝而非静默执行。
- 合并后操作集合互斥（allow−deny−review）、`leastPrivilege`、`stricterEffect`、observe 模式不拦截但审计：逻辑正确。
- YAML 加载使用 SnakeYAML 2.x 默认构造器，无任意类型实例化。
- HTTP 服务：默认绑定 127.0.0.1，仓库名拒绝 `..` 与 `/`（无路径穿越），`RepositoryCache.FileKey` 打开、token 过滤器先于 GitServlet；`ProtectedBranchPreReceiveHook` 对 heads/tags 的删除、非快进、直接推送拒绝，`resolve` 失败时 fail-closed。
- worktree remove：删除前校验 `.git` 回指与 admin 目录一致，`walkFileTree` 默认不跟随符号链接；prune 仅删 admin 目录。
- 错误处理约定：模块级 `NopGitException`（英文消息），diff 中无裸 `new RuntimeException`；未触及 `_` 前缀生成文件；无 IoC `@Inject private`/Spring 注解；导入分组符合 `io.nop → jakarta → 第三方 → java`。
- `Git.close()` 对底层 `Repository` 的影响已实测：`new Git(repo)` 后 `close()` 不影响后续使用，`status→commit` 等多步命令正常。
- nop-treesitter：`SubtreeArena` 为纯 Java 数组结构，无原生内存需释放；新增缓存基于不可变树，键为 arena 节点 id，`copy/adopt` 后无写者；`TreeNavigator` 缓存路径与扫描路径的 alias/extra/structural-index 记账一致。
- 测试：nop-git 各子模块共 13 个测试类（含 ArchitecturePillarTest 等）；缺口是「子目录调用下策略生效」回归测试（见 F-01）。

## 统计
- Blocker: 1, Major: 4, Minor: 9, Nit: 1
