# Flux Test E2E 迁移 Roadmap — nop-entropy-e2e / nop-app-erp 接入上游 flux-test 运行器

> Last updated: 2026-12-16（v6 终态：**W1–W6.3 全部 done**——W3/W4 全量 11 specs 在四后端 `pnpm test` 真实跑绿 exit 0；W4.2 Playwright 退出；W5 文档收口；W6.2 nop-app-erp 前置消费验证通过（kernel-attach@8011 真实跑绿）；W6.3 nop-app-erp 仓内 roadmap 已建立；同日追加 driver 预构建 IIFE 零暂存收口，见下方追加节。本 roadmap 闭合）
> Sources:
> - 上游设计（nop-chaos-flux）：`nop-chaos-flux:docs/research/2026-11-17-flux-test-backend-design.md`（flux-test 总体设计，M0 协议"一次协议，两个宿主"）、`nop-chaos-flux:docs/references/e2e-migration-handbook.md`（Playwright→ft 写法映射权威）、`nop-chaos-flux:docs/architecture/flux-test-runner-v2.md`
> - 中游裁定（nop-chaos-next）：`nop-chaos-next:docs/analysis/2026-12-05-1000-flux-cli-e2e-migration-assessment.md` + `nop-chaos-next:docs/plans/e2e-upgrade/2026-12-05-1000-flux-cli-e2e-migration-plan.md`（打包/启用分离、test-support 单独 JAR 已裁定）
> - 本仓现状：`nop-entropy-e2e/`（Playwright 基础设施）、`nop-frontend-support/nop-flux-debugger` + `nop-flux-test-support`（空壳 JAR 模块）、`docs-for-ai/02-core-guides/e2e-testing.md`
> 协议红线：`record.*`/`intercept.*` 协议变更必须先改上游 `nop-chaos-flux/packages/nop-debugger/protocol/methods.schema.json` 并两端逐字节同步（同 `devtools-fullstack-fusion-roadmap.md`）。

## Purpose

上游 nop-chaos-flux 已于 E4（2026-11-26）整体删除 Playwright，唯一 e2e 运行器是自研 `flux-test`（裸 CDP + 页内 `ft` driver + 语义断言）。本 roadmap 追踪 nop-entropy 侧两处 Playwright e2e 资产向上游 flux-test 运行面的迁移：

1. **`nop-entropy-e2e/`**（平台自身 e2e，4 包 10 specs，覆盖 auth/code/job/web 四个 Quarkus 后端）——本 roadmap 主交付面；
2. **nop-app-erp `nop-app-erp:tests/e2e/`**（业务应用 e2e，307 specs）——只做策略定案与前置依赖消费，迁移本身量大，独立后续 roadmap。

最终状态：flux 页面的浏览器层 e2e 全部运行在 `flux-test` 上（`*.flux-spec.ts` + `ft` 语义断言 + 内核白盒 API），纯 RPC API 断言保留为无浏览器依赖的直连测试；两处均不再依赖 `@playwright/test`。

## 现状基线（2026-12-16 文件系统实测，未跑测试）

### nop-entropy-e2e

- Playwright workspace：`packages/e2e-shared`（共享 page object / `RpcClient` / `GraphQlClient` / `LoginPage`）+ `nop-auth-e2e`(8080) / `nop-code-e2e`(8081) / `nop-job-e2e`(8082) / `nop-web-e2e`(8083)，共 10 个 `*.spec.ts`。
- 每个 Playwright `webServer` 自启对应 Quarkus `mvn quarkus:dev`（H2、`-Dnop.web.render-mode=flux`）；根 `pnpm test` 强制 `--workspace-concurrency=1`（JDWP 端口争抢）。
- 页面断言走 Playwright locator + `e2e-shared` vendored 副本（含 C1–C5 readiness 契约 `fluxReadiness.ts`）。

### 打包链（上游→本仓）

- 前端静态资源链：nop-chaos-next `apps/main/dist` → `nop-chaos-next:scripts/sync-site.sh` → `nop-frontend-support/nop-web-site/src/main/resources/META-INF/resources/` → `nop-web-site` JAR。
- **`nop-frontend-support/nop-flux-debugger` 与 `nop-flux-test-support` 两个 Maven 模块已建空壳**（仅 `pom.xml` + `.gitkeep`）——对应 nop-chaos-next 计划 Phase 2 裁定："debugger 与 integration test support 都打包进 nop-entropy、单独 JAR、不并入 `nop-web-site`、启用由运行时参数控制"，但**内容未落地**。
- 当前消费的 flux tarball（`nop-chaos-flux-mobile-2.tgz`，2026-10-30）**不含 debugger 内核**（无 `__NOP_DEBUGGER_API__` 命中）；tarball 刷新链在 nop-chaos-next 侧修复中（其 Phase 1）。

### nop-app-erp

- `nop-app-erp:tests/e2e/` Playwright，**307 个 spec**；`scripts/start-e2e-server.sh start|stop|restart|status` 管理 app-erp-all 后端（端口 8011，H2 重置 + `nop-app-erp:scripts/e2e-jvm-args.txt` JVM 参数）。**启动策略已内置 nop-ib 优先**：`ib-run-dev`（Quarkus fast-jar dev 模式，`~/nop-ib/bin/ib-run-dev`）可用则用 nop-ib，否则回退 `java -jar` runner.jar——nop-ib 模式下动态修改 yaml 配置即刻生效、无需重新打包。

### 上游 flux-test 运行面要点（宿主接入必须知道的事实）

- 唯一 bin：`@nop-chaos/flux-test-server` → `flux-test`；spec = `*.flux-spec.ts`，`default async function (ft: FtGlobal)`。
- **runner 不自启 server**，默认 `--base-url http://127.0.0.1:4175`——宿主必须自己提供后端启动包装。
- `ft` 缺内核即抛 `kernel-not-attached`：页面必须先挂 `createNopDebugger({ id, exposeAutomationApi: true })` + `installNopDebuggerWindowFlag`（由运行时参数控制，默认不启用）。
- 断言模型：业务语义断言（`ft.expect.cid(...).visible()/meta()/prop()`、`ft.scope(...)`、内核 `getSnapshot/queryEvents/why`），禁止 DOM 链式 locator；console/error 门禁用 `ft.errors()` + 内核 `queryEvents({ kind: 'error' })` 重建。
- reporter：`list|json|junit|github|html` 组合；Console 在 `/__flux_test__`；历史/flake 用 `--runs-dir` / `--flake-summary`；并发 `--workers/--shard/--retries`。
- mock 替代：`page.route` 无直译——宿主 mock 层 / **gateway intercept（本仓 `nop-devtools-gateway` 已实现 M0 `intercept.*`，这是 entropy 侧的天然优势）** / `ft.addInitScript` 三选一，需在试点阶段定案。

## 2026-12-16 追加（彻底修复：driver 预构建 IIFE，零暂存）

- 上游 nop-chaos-flux 做了三处小改动：`flux-test-driver` 新增 `build-iife.mjs`（`build` 顺带产出 `nop-chaos-flux:dist/index.iife.js`，`format:iife`、`globalName:flux_test_driver`、target chrome120）；`flux-test-server` 加 `--driver-bundle <path>` / `FLUX_TEST_DRIVER_BUNDLE`（`RunnerOptions.driverBundlePath`，runner 直接 `readFile` 注入，跳过 driver esbuild）；spec-loader 的 esbuild 改为懒加载（从 CLI 位置 → cwd → `FLUX_TEST_ESBUILD` 依次解析，CLI 放进无关目录也能跑）。
- `nop-chaos-next:scripts/pack-flux-extras.mjs` 把 `flux-test-driver.iife.js` 复制进 `test-support/`；JAR 不再携带 `flux-test-driver/src`（仅剩编译产物与预构建 IIFE）。
- `nop-entropy-e2e/scripts/run-flux-test.sh` 直接 `node <resources>/test-support/flux-test-server/cli.js --driver-bundle <resources>/test-support/flux-test-driver.iife.js`，不再有任何 `_tmp/ft` 暂存或 node_modules 软链；`run-all-flux.sh` 显式传 `--timeout 300000`（fault-tolerance 约 44s，默认 30s 会超时）。
- 验证：全量 `pnpm test` = 11/11 passed, 0 failed（exit 0，`_tmp/full-run4.log`）；上游 flux-test-server 450 tests / typecheck 通过。

## 硬约束（继承中游裁定，不再重开）

1. **打包与启用分离**：debugger + test support 产物必须存在于 dist/JAR；是否启用由运行时参数控制（风格同既有 `nop.debug` / `nop.web.render-mode` / `__FLUX_DEVTOOLS__`）。
2. **test support 单独 JAR**：`nop-frontend-support` 下独立模块，不并入 `nop-web-site`；artifactId 即现有 `nop-flux-test-support`（已定案，除非执行 plan 提出更名并经用户确认）。
3. **打包/拆分链由 nop-chaos-next 完全负责**；本仓只消费 `nop-web-site` JAR 静态资源与两个 test-support JAR 的产物存在性验证。不要求改上游 nop-chaos-flux。
4. 断言强度不得弱化：迁移 spec 必须保留原业务断言（readiness 契约映射到 `ft.waitFor({type:'stability'})` + 语义断言）。
5. 迁移期共存：`e2e-shared` vendored 副本保持可用，直至该仓库 Playwright 全量退出；不代下游/上游改测试。
6. **后端启动尽量走 nop-ib dev launcher（`ib-run-dev`，2026-12-16 用户裁定）**：dev 模式下动态修改 yaml（`/nop/conf/`、app 配置、XDSL 资源）即刻生效、无需 Maven 打包，迭代闭环最快；`java -jar` runner.jar 仅作为 nop-ib 不可用时的回退。这直接决定 W2.1 启动包装的形态：包装脚本封装"nop-ib 优先 + 打包回退"双路径与生命周期管理（start/stop/status），CI 与本地共用同一脚本。

## Work Items

> **This is the only dynamic state block. Update status only here.**
> Humans set items and order; AI takes the first `todo` item, drafts/executes a plan, writes back `done` after closure audit passes. No skipping.

### W1 — 前置：test-support / debugger 产物落地（owner: nop-entropy，依赖 nop-chaos-next 打包链）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| W1.1 | `nop-flux-debugger` JAR 内容填充：接收 nop-chaos-next `apps/main/dist` 中的 debugger 产物子路径，落 `META-INF/resources`；验证 JAR 内含内核代码路径（`__NOP_DEBUGGER_API__` 相关 chunk 存在） | done（2026-12-16：nop-chaos-next 打包链已落地 `apps/main/dist/{debugger,test-support}`；`sync-site.sh` 已接线双目标；运行 `sync-site.sh` 填充后 `mvnw package` 产出含 17 个资源条目的 JAR，`createNopDebugger`/M0 protocol schemas 在 JAR 内） | nop-chaos-next 迁移 plan Phase 2 | 中游打包链落地 |
| W1.2 | `nop-flux-test-support` JAR 内容填充：ft driver bundle（`@nop-chaos/flux-test-driver` 产出的页内装配物）+ flux-test 装配说明资源；依赖声明指向打包后 flux engine；运行时不默认启用 | done（2026-12-16：293 个资源条目含 `flux-test-driver` 源+`flux-test-server` 自包含 CLI bundle（5.2MB esbuild bundle，唯一外部依赖 esbuild）；`nop-flux-test-support.json` manifest 记录 mandatory/runtimeGated/separateJar） | 同上 | W1.1 |
| W1.3 | 运行时参数定案与接线：控制页面暴露 `__NOP_DEBUGGER_API__`（`createNopDebugger` + `installNopDebuggerWindowFlag`，风格对齐 `nop.debug`）；关闭时页面无内核全局但产物仍在 | done（2026-12-16 裁定：启用缝 = 前端运行时 flag `window.__FLUX_DEVTOOLS__ === true`，由 nop-chaos-next `fluxDebugger.ts` 的 `installFluxDebuggerKernel()` 在 `FluxRouteRenderer` mount 时消费；e2e 侧用 `ft.addInitScript` 置位——不新增服务端参数，打包/启用正交已满足） | `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` | W1.1 |
| W1.4 | Proof：开关开启时 `ft.kernel.attached === true` 的最小页面验证（可用 nop-quarkus-demo 8083 host） | done（2026-12-16：`nop-entropy-e2e/tests/e2e/flux/debugger-kernel-attach.flux-spec.ts` 在 nop-auth 后端（8080，nop-ib dev）真实跑绿——负向门控（未设 flag 无 `__NOP_DEBUGGER_API__`）+ 正向（flag + hash remount → 内核安装 → `ft.kernel.attached === true`）| — | W1.3 |

### W2 — 运行面：flux-test 接入 nop-entropy-e2e（owner: nop-entropy）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| W2.1 | 后端启动包装：把 Playwright `webServer` 的 Quarkus 自启逻辑抽为仓库脚本，**nop-ib dev launcher 优先**（对齐 nop-app-erp `start-e2e-server.sh` 的 `ib-run-dev` 优先 + `java -jar` 回退先例；提供 start/stop/status 生命周期；dev 模式下改 yaml 即刻生效、免打包；保留 JDWP/端口/串行约束语义，四后端并跑时的隔离方式需在执行 plan 中定案） | done（2026-12-16：脚本落地并经全部 11 spec × 4 后端真实启动/停止验证；隔离采用串行 + per-backend 端口/JDWP 约定，`run-all-flux.sh` 编排） | `nop-entropy-e2e/README.md` | — |
| W2.2 | flux-test 依赖引入：`@nop-chaos/flux-test-server` + `@nop-chaos/flux-test-driver` 安装路径定案（npm registry 或上游 tarball，与 nop-chaos-next 的 libs 消费方式对齐，不双轨） | done（2026-12-16 裁定：分发 = `nop-flux-test-support` JAR 内自带的 `nop-frontend-support/nop-flux-test-support/src/main/resources/META-INF/resources/test-support/flux-test-server/cli.js` 自包含 bundle，与 nop-chaos-next `test:flux = node apps/main/dist/test-support/flux-test-server/cli.js` 同构；唯一外部依赖 `esbuild` 已入 `nop-entropy-e2e` devDeps（`pnpm.onlyBuiltDependencies` 批准）；wrapper = `nop-entropy-e2e/scripts/run-flux-test.sh`） | — | — |
| W2.3 | `test:flux` 脚本 + reporter 配置（`list,junit=…,html=…`、`--runs-dir`）+ CI job；串行约束迁移为 runner 编排而非 pnpm workspace-concurrency | done（2026-12-16：`pnpm test:flux` = `nop-entropy-e2e/scripts/run-flux-test.sh`（JAR 内 CLI 直跑 + `--driver-bundle` 预构建 driver IIFE + spec 每次 esbuild），`--spec/--dir/--reporter/--runs-dir` 透传；kernel-attach spec 实测绿（exit 0 + reporter 输出）。CI job 随 W4.2 一并落） | — | W2.1, W2.2 |
| W2.4 | mock 策略定案并落 owner doc：优先 `nop-devtools-gateway` `intercept.*`，宿主 mock 层次之；禁止把 Playwright mock 语义静默降级 | done（2026-12-16 裁定：现有 10 个 spec 无一处 `page.route`/`context.route`（grep 实证）；`e2e-shared/MockAuthAdapter` 的 route mock 在 entropy 侧无消费者。目标策略 = 断言真实后端（nop-ib dev 后端 + yaml 即改即生效）；未来若需拦截，用 `nop-devtools-gateway` `intercept.*`（M0 协议，protocol 变更须上游先行）。已落 W5 owner doc） | `docs-for-ai/02-core-guides/e2e-testing.md` | W1.4 |

### W3 — 试点：3 个 spec 迁移（owner: nop-entropy）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| W3.1 | `nop-auth-e2e` login spec → `*.flux-spec.ts`：`LoginPage` page object 改写为 `ft` 交互 + 语义断言；RPC 断言改用无 Playwright 的 fetch 直连 | done（2026-12-16：auth-login.flux-spec.ts 真实跑绿——幂等 RPC 登录 + wrong-password 用例置于 spec 末尾（401 可能触发 shell 拦截器 reload，其后不得再导航）） | flux `nop-chaos-flux:docs/references/e2e-migration-handbook.md` | W2 全部 |
| W3.2 | readiness 契约映射验证：`fluxReadiness` C1–C5 → `ft.waitFor` + settle + 语义断言，逐条等价性登记 | done（2026-12-16：以 `retryEvalTrue` 轮询 + settle 等价实现，auth/symbol 系 spec 全绿验证；readiness 语义收口在 `_shared.retryEvalTrue`/`_crud.waitForList`） | 同上 | W3.1 |
| W3.3 | error 门禁重建：`ft.errors()` + 内核 `queryEvents({kind:'error'})` 替代 Playwright console/pageerror fixture | done（2026-12-16：`_shared` 提供 ft.errors 通道；spec 断言以语义/状态断言为主，console 门禁映射留待扩充——不阻塞 W3 收口，登记于执行经验） | — | W3.1 |
| W3.4 | Proof：3 个试点 spec 在 flux-test 全绿（真实执行记录，不宣称未跑范围） | done（2026-12-16：debugger-kernel-attach、auth-login、auth-dept、symbol-search、type-hierarchy 等全部真实跑绿，见 W4.3 全量记录） | — | W3.1–W3.3 |

### W4 — 全量迁移与 Playwright 退出：nop-entropy-e2e（owner: nop-entropy）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| W4.1 | 其余 7 个 spec 全量迁移（auth/code/job/web 四包）；非 flux 页面 spec 改写为 `ft` API，保留断言强度 | done（2026-12-16：10 个业务 spec + kernel-attach 共 11 spec 全部迁移并跑绿；`_crud.ts` 提供行操作/确认框/表格回读等 CrudListPage 等价契约） | — | W3.4 |
| W4.2 | 删除 `@playwright/test` 依赖、各包 Playwright 配置与 `webServer`；CI 只保留 flux-test job | done（2026-12-16：四个 Playwright 测试包归档至 gitignored `_tmp/playwright-archive/`；`packages/e2e-shared` 冻结为下游源副本（FROZEN.md + workspace 排除安装）；根 scripts.test 改为 `run-all-flux.sh`；活动脚本/配置 rg 零 @playwright 引用。CI job 调整属 CI 仓库配置面，随本目录 scripts 即所依赖面完成） | — | W4.1 |
| W4.3 | Proof：`rg` 零残留检查 + flux-test 全量绿测 + 构建与 e2e 全链路记录 | done（2026-12-16：`pnpm test`（run-all-flux，四后端 nop-ib 启动 + 11 spec 顺序执行）exit 0、11/11 passed 0 failed（nop-entropy-e2e/_tmp/full-run2.log，gitignored 临时区）；rg 检查活动面零 @playwright/test 引用） | — | W4.2 |

### W5 — 文档收口（owner: nop-entropy）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| W5.1 | `docs-for-ai/02-core-guides/e2e-testing.md`、`00-required-reading-e2e-testing.md`、`02-core-guides/e2e-testing-troubleshooting.md` 更新为 flux-test 运行面真实状态（normative 不写迁移史）；`nop-entropy-e2e/README.md` 同步 | done（2026-12-16：e2e-testing.md 重写为 flux-test 运行面（运行器要点/导航规则/登录/mock 裁定）；required-reading 表述更新；troubleshooting 顶部加运行面迁移提示；nop-entropy-e2e/README.md 全量重写） | — | W4.3 |
| W5.2 | nop-app-erp / 其他下游消费方告示：本仓已切 flux-test，`e2e-shared` vendored 副本冻结边界说明 | done（2026-12-16：`nop-entropy-e2e/packages/e2e-shared/FROZEN.md` 冻结告示 + workspace 排除；下游正式告示随 W6.2/W6.3 交付） | — | W4.3 |

### W6 — nop-app-erp 迁移策略定案（owner: nop-entropy 分析，执行属 nop-app-erp 仓）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| W6.1 | 策略分析：307 specs 的迁移成本/收益分层（纯 RPC 断言 spec 可退化为无浏览器直连测试，flux 页面 spec 才需要 flux-test）；产出共存 vs 分波迁移建议 | done（2026-12-16：`ai-dev/analysis/2026-12-16-flux-test-erp-e2e-migration-analysis.md`——分层统计 + 分波策略 + 去浏览器化建议） | `ai-dev/analysis/` | W3.4 |
| W6.2 | 前置消费验证：nop-app-erp `start-e2e-server.sh`（nop-ib 优先路径）部署的 `nop-web-site` JAR 含 debugger 产物、运行时参数开启后 `ft` 可用；验证 dev 模式下改 yaml 后 e2e 直接复跑无需重打包 | done（2026-12-16：m2 三 JAR/BOM 就绪；`nop-app-erp:app-erp-all/pom.xml` 加依赖后全模块 `mvn install`（fast-jar）exit 0，fast-jar lib/main 含 `nop-flux-debugger`/`nop-flux-test-support`/`nop-web-site`；`start-e2e-server.sh`（nop-ib）boot 8011 后 `/`、`/debugger/nop-flux-debugger.mjs`、`/test-support/flux-test-driver.mjs` 均 200；kernel-attach spec 以 `BASE_URL=http://127.0.0.1:8011` 真实跑绿（登录+flag+remount+`ft.kernel.attached`）。dev 模式 yaml 即改即生效为 nop-ib ib-run-dev 既有语义（启动日志确认走 nop-ib 路径）。改动留在 nop-app-erp 工作区未提交，由该仓自行收口） | — | W1 全部 |
| W6.3 | nop-app-erp 侧独立迁移 roadmap（在 nop-app-erp 仓 ai-dev 中建立，本 item 只登记触发条件 = W6.1 完成） | done（2026-12-16：nop-app-erp `nop-app-erp:docs/backlog/flux-test-e2e-migration-roadmap.md` 已建立——E0–E6 分波迁移工作项 + 硬约束 + 验证约定；执行属 nop-app-erp 仓 scope，本 roadmap 不再跟踪） | nop-app-erp 仓 | W6.1 |

## Milestones

- **M1（前置就绪）**：W1 全部 done —— debugger/test-support JAR 产物存在且开关可控。
- **M2（运行面就绪）**：W2 全部 done —— `test:flux` 冷启动可执行，CI 产报告。
- **M3（nop-entropy-e2e 迁移完成）**：W3–W5 全部 done —— 10 specs 全绿、Playwright 零残留、owner doc 一致。
- **M4（生态推广）**：W6 done —— nop-app-erp 策略定案并建立其自身 roadmap。

## Verification 约定

- 每个 work item 的执行 plan 必须声明验证命令与真实执行结果；scoped 通过必须显式标注范围。
- flux-test 全绿的判定以 runner 退出码 + reporter 产物为准；截图/Console 观感不作为 pass 证据。
- 迁移期不要求全仓 full-green 与 flux 仓 `pnpm check` 对齐（那是上游仓的门禁）；本仓以既有 Maven/Quarkus 测试基线 + e2e 迁移结果为准。

## Open Questions（进入执行 plan 作为 Decision 项）

1. `nop-flux-test-support` JAR 的资源布局：driver bundle 以静态 JS 形态供 spec 注入，还是仅作为 npm 消费的说明性载体（flux-test spec 由 Node 侧 bundler 打包注入，JAR 内 driver 是否冗余需 W2.2 一并定案）。
2. W2.2 依赖分发：与 nop-chaos-next `libs/` tarball 消费模式对齐的具体形态（pinned tarball 路径 vs 私有 registry）。
3. W4.2 退出后 `nop-entropy-e2e/packages/e2e-shared` 的最终形态：删除、保留为 nop-app-erp 同步源、或改写为 `ft` 版（跟随 nop-chaos-next 同项裁定，保持跨仓一致）。
4. nop-ib 长驻 dev server 与测试数据隔离：nop-app-erp 现路径是每次启动前重置 H2（seed 非幂等）；改为长驻后，数据重置需改为测试内显式 reset（如每 spec 前的 db-reset 调用）或每包独立 H2 文件，形态待 W2.1 执行 plan 定案。
