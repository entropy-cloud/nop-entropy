# 2026-12-27 IB Fork ORM Cache Duplicate Registration Fix

## Problem

nop-ib junit fork 中（一个 JVM 跑多个测试类、且测试类手工 `new OrmSessionFactoryBean` 的形态），同一 fork 内第二次 ORM 初始化连锁失败：`DefaultOrmModelProvider.<init>` 注册 `orm-interceptor-cache` 抛 `nop.err.commons.cache.duplicate-registration` → setUp 全红。单类隔离亦复现（同类 test#2 即炸），波及 nop-ai-service（46 用例红 22）、nop-ai-gateway auth/channel/credential、actuator、task-app 等多模块。登记为 `ai-dev/issues/ISS-0001-orm-interceptor-cache-duplicate-registration.md`。

## Diagnostic Method

- 表面看像「某次改动引入」，但时间线证据（fork log 时间戳早于可疑 commits）排除了业务改动引入；转而从框架生命周期链入手。
- 读 `GlobalCacheRegistry`（nop-commons）：`register` dup 即抛、`unregister` 按 (name, 同一实例) 配对删除；`clearAllCache()` 只清内容**从不清注册条目**；`CoreInitialization` destroy/reinitialize 均只调 `clearAllCache()`——注册条目按设计由注册方自管 unregister。
- 读 `DefaultOrmModelProvider`/`OrmSessionFactoryBean`/`SessionFactoryImpl`：provider.close() 本已负责 unregister + ormModel.close，但该 destroy 链在 fork 场景从未被执行（fork log 实证：首个成功 init 之后到下一次 init 之间无任何 destroy-session-factory 记录）。
- fork log 时序还原：首个 setUp 成功注册 cache → 同类后续 setUp 再 init → dup 抛出 → provider 构造中断 → `OrmSessionFactoryBean` 半初始化（sessionFactory 非空、ormModelHolder null）→ tearDown destroy → `SessionFactoryImpl.close()` NPE（二次烟，非泄漏根因）。
- 关键佐证：多个测试类已各自用反射删 registry 私有字段条目自保（`clearStaleOrmCache` 4+ 副本）——上层早已在绕过框架缺陷。

## Root Cause

双层叠加：

1. **注册条目无根级 teardown**：`CoreInitialization.reinitialize` 只 `clearAllCache()`（清内容），注册条目残留；依赖「注册方 destroy 链自管」的假设在测试环境（手工 new 的 factory bean、fork 跨类复用 JVM）下不成立。
2. **register dup 即抛**：init 期抛异常使 `OrmSessionFactoryBean` 半初始化，级联污染整个 fork（连锁 setUp 红 + destroy NPE 二次烟）。

## Fix

- `GlobalCacheRegistry.unregisterAll()`（nop-commons，新增）：清空全部注册条目（不动各 cache 内容，生命周期归属仍在注册方）。
- `NopIbTestEnvResetter.resetBefore`（nop-autotest）：reinitialize 前显式 `unregisterAll()`——仅测试重置路径使用，不触产品语义。
- `GlobalCacheRegistry.register`：重复注册从「抛异常」改为「替换 + WARN + 旧 cache clear」——init 期抛异常的级联成本远大于静默替换，可观测性由 WARN 保留；替换语义与 reinitialize「以最新注册为准」一致。同名旧测试（断言 dup 抛异常）按新语义改写。
- 测试文件归位：`TestUsageQuotaChainE2E.java` 从 `usage/` 目录移到 `failover/` 目录（声明包为 failover，路径≠包名导致 C8 跨包引用在增量重编译下解析失败——ISS-0001 audit Minor① 的强制化）。

## Regression Tests

- `nop-commons` `TestGlobalCacheRegistry`：register 替换+旧 clear、unregister 配对删除、unregisterAll 清条目不动内容（3 用例）。
- 端到端验证：`ib-run test -pl :nop-ai-service --class TestNopAiBizModelEntityCrud,TestAiModelCredentialResolver` 修复前 22 例连锁红 → 修复后 exit=0；`-pl :nop-ai-service` 全模块 59/59（修复前 46 用例红 22）；gateway 聚焦面（TestUsageQuotaManager 28 / TestUsageQuotaChainE2E / TestCostAwareStreamingChainE2E / TestQuotaWalletManager）exit=0。
- 后续清理（2026-12-27，commit 4339b06093）：框架修复根治后，7 处 `clearStaleOrmCache` 反射补丁（TestUsageQuotaManager/TestUsageQuotaChainE2E/TestCreditQuotaUnitPlan2688/TestQuotaWalletManager/TestCostAwareStreamingChainE2E/TestPrecheckWalletGatePlan2685/TestNopAiGatewayTokenGenerateAndReport）全部移除，7 类聚焦测试 exit=0 证明框架修复独立充分——反射补丁不再是必需的防御。
