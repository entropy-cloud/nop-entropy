# nop-app-erp Playwright E2E 迁移 flux-test 策略分析

> 类型：ai-dev/analysis（roadmap `ai-dev/backlog/flux-test-e2e-migration-roadmap.md` W6.1 交付物）。
> 调查日期：2026-12-16。仅记录文件系统实测与分层统计，不执行迁移。

## 1. 结论（策略建议）

**不做 big-bang 迁移**。建议"分层迁移 + 双运行器共存"策略：

1. **纯 RPC/GraphQL 数据断言 spec（约 125/307）**：迁出浏览器——改写为 Node 直连测试（fetch，无浏览器、无 flux-test），或迁到 `nop-autotest-junit` 进程内测试。这类 spec 只用浏览器拿 token（`loginAndNavigate`）+ `GraphQLClient` 数据断言，浏览器依赖是假的。
2. **真实浏览器交互 spec（约 201/307）**：flux 页面交互 spec 才需要 flux-test。按业务目录分波迁移（crud → dashboards → mobile → visual → orchestration），每波一个执行 plan。
3. **前置门槛**：W6.2 前置消费验证通过（`nop-web-site` JAR 含 debugger 产物 + `ft` 可用 + nop-ib dev 启动兼容）后，在 nop-app-erp 仓建立自己的迁移 roadmap（W6.3），复用本仓已验证的接入形态（JAR 内 CLI、`__FLUX_DEVTOOLS__` 启用缝、启动包装脚本骨架）。

## 2. 现状分层统计（2026-12-16 实测）

| 层 | 数量 | 特征 | 迁移去向 |
|---|---|---|---|
| 总量 | 307 specs | `tests/e2e/*.spec.ts`，Playwright + vendored `e2e-shared` | — |
| 浏览器交互 | 201 | `async { page }` fixture，locator/page object 交互 | flux-test（flux 页面）/ 保留 DOM 交互（宿主壳页面） |
| GraphQL 数据断言 | 125 | `GraphQLClient` 直调 `/graphql`（crud/business-actions/dashboards 的 `_helper.ts` 三原语范式：createViaSave / callMutation / verifyState） | Node fetch 直连（去浏览器化） |
| 业务目录 | crud / business-actions / dashboards / mobile / negative / orchestration / reports / visual / examples | visual 有基线体系 | 分波迁移 |

关键范式文件：
- `tests/e2e/business-actions/_helper.ts`：三原语注释明确"loginAndNavigate 建立 nop-token 会话后 GraphQLClient 直调"——即浏览器只承担登录。
- `tests/e2e/crud/_helper.ts`（runCrudListSmoke）：真实 DOM 交互（表格渲染、新增表单字段、响应状态收集）——需要 flux-test。
- `scripts/start-e2e-server.sh`：**nop-ib 优先启动已内置**（`ib-run-dev` fast-jar dev 模式，`java -jar` 回退），与 flux-test"runner 不自启 server"模型天然契合。

## 3. 迁移成本要点

1. **页面对象复用**：nop-app-erp 的 `pages/`（CrudListPage 等同源 vendored 副本）与 nop-entropy-e2e 的 DOM 契约一致（`data-slot`/`data-field`/`combobox-item`），本仓已交付的 ft 版 `_crud.ts`（`nop-entropy-e2e/tests/e2e/flux/_crud.ts`）可直接移植。
2. **登录**：flux-test 侧用 `ft.addInitScript` + 表单登录（见 `_shared.ts` login）或 RPC 登录（`LoginApi__login` → localStorage token）。nop-app-erp 用 `nop-token`（非 `auth:v2`）？——迁移时需按其 fixtures 实测确认 key 名，不得假设。
3. **visual 基线**：Playwright toHaveScreenshot 基线体系无直译；flux-test 有 `--visual write/compare`（YIQ + maxDiffRatio/ignoreRegions），基线需重录。
4. **GraphQLClient 依赖 Playwright request**：去浏览器化改写用 undici fetch，URL 由 `start-e2e-server.sh` 的端口（8011）提供。
5. **规模**：307 spec 逐 spec 人工改写不现实；建议分波（每波一个目录族）+ 迁移手册映射表（上游 `e2e-migration-handbook.md`）批量推进，每波以"该目录 flux-test 全绿 + 抽样断言等价性登记"收口。

## 4. 与本仓 roadmap 的衔接

- W6.2（前置消费验证）通过前，nop-app-erp 不启动迁移。
- W6.3（nop-app-erp 仓内 roadmap）触发条件 = 本分析 + W6.2 验证完成。
- 本仓 W4 迁移产物（`_shared.ts`/`_crud.ts`/`debugger-kernel-attach.flux-spec.ts`）作为下游模板源。
