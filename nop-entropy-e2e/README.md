# nop-entropy E2E Tests

> **定位**：nop-entropy 平台自身的端到端测试基础设施。面向平台开发者。如果你在使用 Nop 构建业务应用，e2e 测试模式参见 `docs-for-ai/02-core-guides/e2e-testing.md`。

End-to-end tests running on the **flux-test runner** (upstream `nop-chaos-flux`
E4 removed Playwright). The historical Playwright workspace is archived under
`_tmp/playwright-archive/` (gitignored); `packages/e2e-shared` is a frozen
vendored source copy (see its `FROZEN.md`).

## Architecture

```
nop-entropy-e2e/
  tests/e2e/flux/           # *.flux-spec.ts (flux-test runner, ft in-page driver)
    _shared.ts              # RPC helpers (Node fetch), idempotent RPC login
    _crud.ts                # ft CRUD page helper (data-slot/data-field contracts)
    debugger-kernel-attach.flux-spec.ts   # W1.4 proof: kernel packaging/gating
    auth-login / auth-dept / auth-role / auth-user / auth-resource.flux-spec.ts
  scripts/
    e2e-server.sh           # backend lifecycle (nop-ib dev launcher preferred)
    run-flux-test.sh        # flux-test CLI wrapper (JAR-resident CLI + prebuilt IIFE driver)
    run-all-flux.sh         # full regression across the four backends
  packages/e2e-shared/      # FROZEN (excluded from workspace install)
```

| Backend | Module | Port | Specs |
|---------|--------|------|-------|
| nop-auth-e2e | nop-auth/nop-auth-app | 8080 | kernel-attach, auth-login/dept/role/user/resource |
| nop-code-e2e | nop-code/nop-code-app | 8081 | symbol-search, type-hierarchy |
| nop-job-e2e | nop-job/nop-job-app | 8082 | fault-tolerance, job-flow |
| nop-web-e2e | nop-demo/nop-quarkus-demo | 8083 | extension-demo |

Backends run in dev profile (in-memory H2, no MySQL) and always in flux render
mode (`-Dnop.web.render-mode=flux`). The flux-test runner does NOT start
servers — `scripts/e2e-server.sh` does (nop-ib `ib-run-dev` preferred: yaml
edits take effect immediately, no repackaging; falls back to the built
fast-jar).

## Running

```bash
cd nop-entropy-e2e
./mvnw clean install -DskipTests -T 1C   # once, before first run

pnpm test                # full regression (starts/stops each backend serially)
pnpm test:flux -- --spec tests/e2e/flux/auth-login.flux-spec.ts   # single spec (backend must be running)
scripts/e2e-server.sh auth start   # start one backend manually
```

Debug a single spec: start the backend, then
`BASE_URL=http://127.0.0.1:8080 pnpm test:flux -- --spec tests/e2e/flux/<spec>`.
Console UI: `<base-url>/__flux_test__`. Run history: `_tmp/flux-runs/` (under the test-support dir when run straight from the CLI resources: `_tmp/flux-runs/` is resolved relative to the CLI's own tree).

Key conventions (see roadmap `ai-dev/backlog/flux-test-e2e-migration-roadmap.md`
§执行经验): fragment-only navigation inside specs, idempotent RPC login, no
`ft.addInitScript`, `__FLUX_DEVTOOLS__` runtime gate for the debugger kernel.

## 多 worker 业务数据隔离（录制 E2E fixture 约定）

recorder 只隔离采集归属（会话级），不隔离业务表。并行 worker E2E 的业务表隔离由 fixture 约定实现（R4.3 Decision，plan 2726）：

- worker index i 的 sentinel 行使用前缀命名空间（如 `2037-r41w<i>-<nonce>`），plannedAmount 等字段带 worker 特征值。
- 断言由独立 verifier（主控读库）核对每前缀行数/特征值逐一对应，避免写入方自证。
- 清理在 run 末各 worker 只删自己前缀行（他人前缀行集合不变断言）；回放（clearEntity 整表清）只在全部清理完成后串行执行。
- 边界：recorder 仅按会话归属采集条目；表数据隔离由本约定 + 测试数据生命周期实现。
