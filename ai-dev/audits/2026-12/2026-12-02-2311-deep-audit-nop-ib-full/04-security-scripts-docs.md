# 维度 13/18/19：安全、分发脚本与文档-代码一致性（第 1 轮初审）

> 审计模块：`nop-tools/nop-ib`
> 审计日期：2026-12-02
> 覆盖维度：安全与命令边界（13）、文档-代码一致性（18）、命名与术语一致性（19）

---

### [SEC-01] `ib-run --json` 输出临时文件路径而非 JSON 正文，且连带破坏 `ib-run-dev`

- **文件**：`nop-tools/nop-ib/bin/package-ib.sh:301-312`（及 `ib-run-dev` 侧 `410-424`）
- **证据片段**：
  ```python
  WANT_JSON="$WANT_JSON" python3 - "$RESP_FILE" "$CODE" <<'PY'
  import json, os, sys
  with open(sys.argv[1], encoding="utf-8") as f:
      d = json.loads(f.read())
  ...
  if os.environ.get("WANT_JSON") == "1":
      sys.stdout.write(sys.argv[1])
  ```
- **严重程度**：P0
- **现状**：`ib-run` 将终态响应写入 `$RESP_FILE` 并作为 `sys.argv[1]` 传给内嵌 Python，但在 `WANT_JSON == "1"` 分支直接把 `sys.argv[1]`（即临时文件路径 `/tmp/ib-run-resp.XXXXXX`）写到 stdout，而不是写入文件内容 `raw`；且 `ib-run` 退出时 `trap 'rm -f "$RESP_FILE"' EXIT` 会立刻删除该文件。
- **风险**：所有依赖 `ib-run ... --json` 解析 stdout JSON 的自动化脚本和 AI 调用全部失败；`ib-run-dev`（411-416 行）调用 `ib-run ... classpath --format argfile --json --quiet` 后对 stdout 执行 `json.loads`，必然抛出 `JSONDecodeError` 导致 Spring 免打包启动完全不可用。
- **建议**：在 Python 中将 `raw = f.read()` 保存并在 `WANT_JSON == "1"` 时 `sys.stdout.write(raw)`（必要时补换行）。同时将 `ib-run-dev:414` 改为通过 stdin 管道读取 `$OUT`，避免大 payload 触发 `E2BIG`。
- **信心水平**：确定
- **误报排除**：已完整核对 `package-ib.sh:300-312`，`sys.argv[1]` 明确为 `$RESP_FILE` 路径，无任何二次赋值。
- **复核状态**：待复核

---

### [SEC-02] `ClasspathCommand --out` 允许通过 HTTP 接口写任意路径文件，且 argfile 转义存在注入/破坏缺陷

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ClasspathCommand.java:75-80,102-125`
- **证据片段**：
  ```java
  if ("argfile".equals(format)) {
      Path target = argFile != null ? argFile : Path.of("target", "nop-ib", module.getArtifactId() + ".args");
      if (!target.isAbsolute())
          target = engine.getRepoRoot().resolve(target);
      writeArgFile(target, joined);
  ```
  ```java
  for (int i = 0; i < classpath.length(); i++) {
      char c = classpath.charAt(i);
      if (c == '\\') {
          boolean special = i + 1 < classpath.length()
                  && (classpath.charAt(i + 1) == '\\' || classpath.charAt(i + 1) == '"');
          sb.append(special ? "\\\\" : "\\");
      } else if (c == '"') {
          sb.append("\\\"");
      } else {
          sb.append(c);
      }
  }
  ```
- **严重程度**：P1
- **现状**：(1) `classpath` 已在 `ServiceCore.ALLOWED_CMDS` 开放给 HTTP `POST /v1/run`，但 `--out` 接受任意绝对路径或 `../` 相对路径，直接创建目录并覆写文件，未校验位于 `repoRoot` 内；(2) `writeArgFile` 未拒绝 `\n`/`\r`，且若 `classpath` 末尾为 `\` 不会双写转义，导致吞掉闭合引号 `"`。
- **风险**：本机任意进程或误配置脚本可通过 `127.0.0.1:8188/v1/run` 覆写用户任意文件；特殊字符或尾部反斜杠会破坏 argfile 语法。
- **建议**：校验 `target.toAbsolutePath().normalize().startsWith(engine.getRepoRoot().toAbsolutePath().normalize())`，越界返回 exit 3；`writeArgFile` 拒绝 `\n`/`\r` 并正确转义连续/末尾反斜杠。
- **信心水平**：确定
- **误报排除**：已核对 `NopIbMain.java:173-174` 与 `ServiceCore.java:41-48`，`--out` 原样透传无前置校验。
- **复核状态**：待复核

---

### [SEC-03] `MvnCommand` 白名单校验可被带值参数绕过，且误拒合法 `-pl module` 语法

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/MvnCommand.java:117-130`
- **证据片段**：
  ```java
  List<String> goals = new ArrayList<>();
  for (String arg : mvnArgs) {
      if (arg.startsWith("-") || arg.startsWith(":"))
          continue; // flags and -pl reactor selectors are not goals
      if (!isWhitelistedGoal(arg)) {
          err.println("usage error: mvn goal '" + arg + "' is not whitelisted for the "
                  + "service passthrough (allowed: " + ALLOWED_DESC
                  + "); run it manually outside nop-ib if really needed");
          return Commands.EXIT_USAGE;
      }
      goals.add(arg);
  }
  ```
- **严重程度**：P1
- **现状**：(1) 任何 `-` 开头 token 无条件跳过，`-f=/evil/pom.xml` / `--file=` / `-s=` + 空 `goals` 可绕过白名单执行恶意 POM 的 `<defaultGoal>`；(2) 非 `-` 非 `:` token 一律当 goal，导致合法 `-pl nop-core` 或 `-T 1C` 被误拒。
- **风险**：白名单可绕过执行任意插件/目标，同时破坏标准 Maven `-pl <moduleDir>`、`-T 1C` 用法。
- **建议**：显式禁止 `-f`/`--file`/`-s`/`--settings`/`-gs`/`--global-settings`（含 `=` 与紧贴形式）；要求 `goals` 非空；正确消费带值标志（`-pl`/`-T`/`-P` 等）的后续参数后再做 goal 白名单校验。
- **信心水平**：确定
- **误报排除**：已核对 `NopIbMain.java:91-104`，无其他前置过滤层。
- **复核状态**：待复核

---

### [SEC-04] `ib-run` 通过 `IFS=" "` 拼接再 `shlex.split` 破坏含空格/引号/反斜杠的参数

- **文件**：`nop-tools/nop-ib/bin/package-ib.sh:168-178`
- **证据片段**：
  ```bash
  PAYLOAD="$(CMD="$CMD" PROJECT_DIR="$PROJECT_DIR" ARGS="$(IFS=" "; echo "${ARGS[*]}")" python3 - <<'PY'
  import json, os, shlex
  args = shlex.split(os.environ["ARGS"]) if os.environ["ARGS"].strip() else []
  print(json.dumps({
      "projectDir": os.environ["PROJECT_DIR"],
      "cmd": os.environ["CMD"],
      "args": args,
      "wait": False,
  }))
  PY
  )"
  ```
- **严重程度**：P1
- **现状**：先将 `${ARGS[*]}` 用空格拍平再交给 POSIX `shlex.split` 重切分。
- **风险**：含空格路径被拆断、含引号参数抛 `ValueError`、Windows 风格反斜杠路径被当转义符吃掉。
- **建议**：直接通过 `python3 - "${ARGS[@]}"` 的 `sys.argv[1:]` 传递数组（注意 bash 3.2 空数组兼容），彻底移除 `shlex.split`。
- **信心水平**：确定
- **误报排除**：直接核对源码确认。
- **复核状态**：待复核

---

### [SEC-05] `TaskRunner` 先 `readAllBytes()` 再 `waitFor(TIMEOUT)` 导致超时看门狗失效，且硬编码 `:` 与未校验 `exec.script` 越界

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:87-103,121-132`
- **证据片段**：
  ```java
  List<String> cmd = buildCommand(task, cp.entries().stream()
          .map(e -> repoRoot.resolve(e).toString())
          .reduce((a, b) -> a + ":" + b).orElse(""), moduleDir);
  ...
  Process process = pb.start();
  byte[] stderr;
  try (var errStream = process.getErrorStream()) {
      stderr = errStream.readAllBytes();
  }
  boolean finished = process.waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
  ```
- **严重程度**：P1
- **现状**：(1) `errStream.readAllBytes()` 同步阻塞到 EOF，子进程挂起不关 stderr 时 `waitFor(TIMEOUT)` 永远不会触发；(2) classpath 拼接硬编码 `":"`（Windows 下失效）；(3) `exec.script` 未校验是否越出 `repoRoot`。
- **风险**：挂起的代码生成子进程会永久卡死整个项目的串行构建队列；Windows 平台 codegen task 完全不可用；恶意或误配 `nop-ib.tasks.json` 可引用仓库外脚本。
- **建议**：异步排空 stderr（或重定向到临时文件）并注册进 `ProcessTracker` 后再 `waitFor(TIMEOUT)`；改用 `File.pathSeparator`；校验 `exec.script` 在 `repoRoot` 内。
- **信心水平**：确定
- **误报排除**：确认第 95–103 行纯同步顺序调用，无外部超时线程。
- **复核状态**：待复核

---

### [SEC-06] `CleanCommand.deleteTree` 未校验 `outputDir`/`testOutputDir` 位于 `repoRoot` 内

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CleanCommand.java:98-105,138-154`
- **证据片段**：
  ```java
  for (String moduleId : moduleIds) {
      IbModule module = model.module(moduleId);
      try {
          long bytes = deleteTree(model.resolve(module.getOutputDir()).toPath());
          bytes += deleteTree(model.resolve(module.getTestOutputDir()).toPath());
  ```
- **严重程度**：P2
- **现状**：递归删除 `outputDir` / `testOutputDir` 前未检查路径是否严格位于 `repoRoot` 内部（且不等于 `repoRoot` 或模块根目录）。
- **风险**：异常 `outputDirectory` 配置或被篡改的 `model.json` 会导致误删仓库外目录或源码树。
- **建议**：在 `deleteTree` 前增加严格的 `repoRoot` 子路径校验，越界则拒绝并报错。
- **信心水平**：确定
- **误报排除**：核对全文确认无 containment 检查。
- **复核状态**：待复核

---

### [SEC-07] `ib-run-dev` 存在 `$MODULE` 路径穿越，`stop.sh`/`ib-run-dev` 存在 PID 复用误杀，`start.sh` 未对含空格的 `NOP_IB_MAVEN` 引述

- **文件**：`nop-tools/nop-ib/bin/package-ib.sh:57-59,94-103,369-390`
- **证据片段**：
  ```bash
  if [ -n "${NOP_IB_MAVEN:-}" ]; then
      export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Dnop.ib.maven=$NOP_IB_MAVEN"
  fi
  ...
  STATE="$REPO/_tmp/nop-ib/dev/$MODULE"
  ```
- **严重程度**：P2
- **现状**：(1) `ib-run-dev` 未拒绝含 `..` 或 `/` 开头的 `$MODULE`；(2) `stop.sh`/`ib-run-dev` kill 前未校验 PID 对应进程命令；(3) `start.sh` 拼 `JAVA_TOOL_OPTIONS` 未处理空格。
- **风险**：路径穿越、PID 复用误杀、含空格 Maven 路径导致服务起不来。
- **建议**：校验 `$MODULE` 合法性；kill 前用 `ps -p "$PID" -o args=` 验证进程身份；`start.sh` 直接作为 `java` 参数传递 `"-Dnop.ib.maven=$NOP_IB_MAVEN"`。
- **信心水平**：确定
- **误报排除**：已核对 `package-ib.sh` 全文。
- **复核状态**：待复核

---

### [DOC-01] `--no-cache` 参数在 `NopIbMain` 中为空分支，导致文档承诺的绕过缓存行为静默失效

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java:126,159-164`、`docs-for-ai/02-core-guides/incremental-build.md:55`
- **证据片段**：
  ```java
  boolean useCache = true;
  ...
      } else if ("--cache".equals(arg)) {
          // accepted for backward compatibility (cache is the default now)
      } else if ("--no-cache".equals(arg)) {
          // run-always: skip the green-result cache entirely (see TestCacheStore)
      } else if ("--force".equals(arg)) {
          forceRun = true;
  ```
- **严重程度**：P1
- **现状**：`--no-cache` 匹配分支只有注释没有代码，`useCache` 始终保持 `true`。
- **风险**：调用方显式传 `--no-cache` 绕过缓存盲区时，依然静默命中缓存返回假绿。
- **建议**：在 `NopIbMain.java:162` 补上 `useCache = false;` 并新增单元测试覆盖。
- **信心水平**：确定
- **误报排除**：核对 `NopIbMain.java:126-165` 确认 `useCache` 从未被赋为 `false`。
- **复核状态**：待复核

---

### [DOC-02] `GET /v1/jobs?projectDir=...` 在 README 中已文档化，但 `ServeHttp` 未解析该参数且返回 400

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:458-483`、`nop-tools/nop-ib/bin/README.md:111`
- **证据片段**：
  ```java
  String projectDir = null;
  ...
  if (query != null)
      for (String pair : query.split("&")) {
          if (pair.startsWith("limit=")) {
              ...
          } else if (pair.startsWith("state=")) {
              ...
          } else if (!pair.isEmpty()) {
              reply(ex, 400, Map.of("error", "unsupported query parameter: "
                      + pair + " (supported: limit, state)"));
              return;
          }
      }
  reply(ex, 200, Map.of("jobs", core.recentJobs(limit, state, projectDir)));
  ```
- **严重程度**：P2
- **现状**：`ServeHttp.handleJobs` 声明了 `projectDir` 并传给 `core.recentJobs`，却漏写了 `projectDir=` 的 query 解析分支，导致返回 HTTP 400。
- **风险**：按文档按项目过滤历史任务的调用方稳定收到 400 错误。
- **建议**：补齐 `projectDir=` 的 URL 解码与解析分支，并更新 `/v1/help` 与错误提示文案。
- **信心水平**：确定
- **误报排除**：核对全文确认 `projectDir` 恒为 `null`。
- **复核状态**：待复核

---

### [DOC-03] `ServeHttp.handleHelp()` 重复写入 `tasksDeclaration` 与 `onboarding` 键

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:198-213`
- **证据片段**：
  ```java
  m.put("tasksDeclaration", Map.of(...));
  m.put("onboarding", List.of("cd <project root> && <dist>/bin/ib model refresh && ..."));
  m.put("tasksDeclaration", Map.of(...));
  m.put("onboarding", List.of("cd <project root> && <dist>/bin/ib model refresh && ..."));
  ```
- **严重程度**：P3
- **现状**：两个键被完全重复写入，且 `onboarding` 仍指导直用 `bin/ib`（与 `AGENTS.md` / `incremental-build.md` 口径冲突）。
- **风险**：维护冗余且误导接入方绕过服务队列。
- **建议**：删除重复块并将 `onboarding` 改为 `ib-run` / `POST /v1/run`。
- **信心水平**：确定
- **误报排除**：逐行对比确认。
- **复核状态**：待复核

---

### [DOC-04] `nop-tools/nop-ib/bin/README.md` 与 live code 存在 4 处契约漂移

- **文件**：`nop-tools/nop-ib/bin/README.md:25,58,66,174`
- **证据片段**：
  ```markdown
  ~/nop-ib/bin/stop.sh      # 停止（SIGTERM，2 秒不退升级 SIGKILL）
  - **长轮询**：`GET /v1/job/{id}?waitMs=N&logTail=N`。`waitMs` clamp [0,60000]...
  - `cmd` 白名单：`status | plan | compile | test | check | model | clean | mvn`
  `test-cache.json`（opt-in `--cache` 的模块级绿结果缓存）
  ```
- **严重程度**：P2
- **现状**：(1) `stop.sh` 实际等待 10s 非 2s；(2) `waitMs` 实际 clamp `[0,300000]` 缺省 60000；(3) `cmd` 白名单漏列 `classpath`；(4) 测试缓存已默认开启非 opt-in。
- **风险**：分发给各项目的 `~/nop-ib/README.md` 与实际行为不一致，误导调用方。
- **建议**：同步修正 4 处文档并与代码重新打包。
- **信心水平**：确定
- **误报排除**：逐项与源码对拍确认。
- **复核状态**：待复核

---

### [DOC-05] `docs-for-ai/02-core-guides/incremental-build.md` 对 `ib-run` 提交模式描述过时

- **文件**：`docs-for-ai/02-core-guides/incremental-build.md:20`、`nop-tools/nop-ib/bin/package-ib.sh:175,243`
- **证据片段**：
  ```markdown
  它内部完成：health 预检（不可达时提示 `start.sh`）→ JSON 组装（args 经 shell 安全引述）→ `POST /v1/run wait=true`
  ```
- **严重程度**：P3
- **现状**：文档仍写 `wait=true`，实际 `ib-run` 发送 `wait=false` 并轮询 `/v1/job/{id}?waitMs=0`。
- **风险**：排查超时和进度行为时产生误解。
- **建议**：更新 owner doc 描述为异步提交 + 轮询。
- **信心水平**：确定
- **误报排除**：核对 `package-ib.sh` 确认。
- **复核状态**：待复核

---

### [DOC-06] `ai-dev/design/nop-incremental-build/README.md` 严重过时且 06 号文档描述系复制粘贴错误

- **文件**：`ai-dev/design/nop-incremental-build/README.md:3,27,53-62`
- **证据片段**：
  ```markdown
  > 状态：草案。... 是否立项属人工决策（见 Vision G1）
  | 7 | [06-junit-worker-reuse-and-generalization-design.md](...) | ... | 引擎形态（一次性 CLI + `serve`，非 Maven 扩展）...
  ## 开工前置
  本设计**尚不具备开工条件**。
  ```
- **严重程度**：P2
- **现状**：(1) 06 号文档摘要复制粘贴了 05 号内容；(2) 状态仍写“草案/尚不具备开工条件/唯一有 design 无 roadmap 的”，严重落后于已落地现状。
- **风险**：误导新介入开发者和 AI 对设计目录的认知。
- **建议**：更新 README 状态、移除过时“开工前置”节、修正 06 号摘要。
- **信心水平**：确定
- **误报排除**：逐字对比确认。
- **复核状态**：待复核
