---
id: ISS-0001
title: ib fork 测试环境 GlobalCacheRegistry 不随 CoreInitialization 销毁清理，OrmSessionFactoryBean 重复 init 触发 orm-interceptor-cache duplicate-registration 连锁失败
status: exited
severity: major
source:
  kind: auto-discovered
  via: audit
  ref: ai-dev/logs/2026/12-26.md
  captured_at: 2026-12-26T19:30:00+08:00
observed: nop-ib junit fork 中，凡一个 fork 生命周期内第二次初始化 OrmSessionFactoryBean（同测试类多个 @Test 方法各自 setUp/init，或 fork 复用跨类），GlobalCacheRegistry 仍持有首轮注册的 `orm-interceptor-cache`，`DefaultOrmModelProvider.<init>` 注册同名 cache 抛 `nop.err.commons.cache.duplicate-registration`，setUp 全红连锁。伴随证据：销毁路径 `SessionFactoryImpl.close()` NPE（`Cannot invoke IOrmModelProvider.close() because this.ormModelHolder is null`，fork log `_tmp/nop-ib/fork-logs/nop-ai-service-rerun-TestNopAiBizModelEntityCrud-20261226-192348.log` L7327-7328），即 cache unregister 所依赖的 destroy 链路本身异常中断。
expected: fork 内环境重置（CoreInitialization reinitialize / NopIbTestEnvResetter.resetBefore）应保证 GlobalCacheRegistry 与 ORM factory 生命周期一致：destroy 时 unregister cache，或 register 对同名重建幂等；单测类在任何 fork 排布下可重复 init ORM 而不连锁失败。
evidence: |
  - 复现（单类隔离亦复现，非 fork 排序问题）：`ib-run test -pl :nop-ai-service --class io.nop.ai.service.entity.TestNopAiBizModelEntityCrud` → 22 failures 全部 duplicate-registration（job-my3m41rz-123/125）。
  - 时间线证据（先于 cost-aware C2/C3 提交即存在）：C1 时代 job-my3m41rz-11（2026-12-26 12:41）nop-ai-gateway `TestVirtualKeyTokenResolver` 同错误连锁；同期其他轮次同测试全绿（如 C2 期聚焦轮），呈环境依赖性。
  - 波及面：nop-ai-service 22/46、nop-ai-gateway auth/channel/credential、actuator、cli、task-app 等多模块（job-117 等）。
  - 销毁路径 NPE：`SessionFactoryImpl.close()` → `IoHelper.close` NPE ormModelHolder null（fork log 同上）。
links:
  - ai-dev/plans/2684-cost-aware-c3-quota-wallet.md
  - ai-dev/plans/2683-cost-aware-c2-credit-accounting.md
---

## 处置（exited / fixed，2026-12-27）

- 修复：`GlobalCacheRegistry` 重复注册改「替换 + WARN + 旧 cache clear」（原 dup 即抛致 init 级联）+ 新增 `unregisterAll()`；`NopIbTestEnvResetter.resetBefore` reinitialize 前显式清注册条目（仅测试重置路径）。Bug 笔记：`ai-dev/bugs/2026-12/2026-12-27-ib-fork-orm-cache-duplicate-registration-fix.md`。
- 验证：`ib-run test -pl :nop-ai-service --class TestNopAiBizModelEntityCrud,TestAiModelCredentialResolver` 修复前 22 例连锁红 → exit=0；`-pl :nop-ai-service` 全模块 59/59（修复前 46 用例红 22）；nop-commons `TestGlobalCacheRegistry` 3 用例新语义钉；gateway 聚焦面（TestUsageQuotaManager 28 / TestUsageQuotaChainE2E / TestCostAwareStreamingChainE2E / TestQuotaWalletManager）exit=0。
- 补充清理（2026-12-27，commit 4339b06093）：各测试类 7 处 clearStaleOrmCache 反射自保补丁全部移除，聚焦测试全绿证明框架修复独立充分（上层不再需要绕过）。
- 遗留（watch-only）：`SessionFactoryImpl.close()` 对半初始化 bean 的 NPE 为二次烟（dup 消除后不再触发），未单独修；同型 makeCacheEntry+register 模式（data-auth-cache 等）受益于 register 语义修复，未逐一回归。

## 分诊备注（2026-12-26，coordinator）

- 非 cost-aware roadmap diff 引入：时间线证据（12:41 job-11）早于 C2/C3 全部 commit；聚焦面测试在受控排布下全绿。
- 修复归属候选：nop-ib fork 重置器（`NopIbTestEnvResetter`）或 nop-orm factory destroy 链（`SessionFactoryImpl.close` NPE 先修）——后者触及框架核心（Protected Area plan-first），须独立 plan 承载，不在 ai-gateway-cost-aware-routing-roadmap 范围。
- 下一步动作：为该 infra 修复起草独立 fixing plan（owner：nop-ib/nop-orm 域）；修复前各 plan 收口按「受影响面聚焦验证 + 本 issue 裁定」口径执行。
