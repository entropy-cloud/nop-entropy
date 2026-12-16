# e2e-shared — frozen vendored source copy

This package is the Playwright-era shared e2e library (page objects, RpcClient,
GraphQlClient, readiness contracts). It is kept as:

1. the sync source for downstream consumers that still run Playwright suites
   (nop-app-erp vendored copies), and
2. historical reference for the DOM contracts reimplemented in
   `tests/e2e/flux/_shared.ts` / `_crud.ts` (flux-test runner).

It is excluded from the workspace install (`pnpm-workspace.yaml`) and is NOT
executed by the active e2e suite. The active suite is `tests/e2e/flux`
(`pnpm test:flux`), running on the flux-test runner.
