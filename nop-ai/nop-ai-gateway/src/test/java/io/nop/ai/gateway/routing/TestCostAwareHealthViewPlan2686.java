package io.nop.ai.gateway.routing;

import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.core.model.ModelClassCandidate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.nop.ai.gateway.cost.CostConfigs;
import io.nop.api.core.config.AppConfig;
import io.nop.ai.gateway.cost.CostMetricsImpl;
import io.nop.ai.gateway.routing.IModelClassHealth.CostHealthView;
import io.nop.ai.gateway.wallet.QuotaWalletManager;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.ai.core.reliability.CircuitState;
import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.commons.test.time.ManualClock;
import io.nop.api.core.time.CoreMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2686 C5 Phase 2：CostAwareHealthView 装饰器 + allowCall 迁移转发钉
 * （review r2 Major-1）+ skipped-budget 策略联动指标。
 *
 * <p>allowCall 迁移钉形态照 {@code TestSelectionAllowCallRecheck_C7_005} 先例
 * （ThresholdBreaker(1,60) + ManualClock 虚拟时钟推进冷却，无 wall-clock 等待）。</p>
 */
public class TestCostAwareHealthViewPlan2686 extends JunitBaseTestCase {

    private final ThresholdBreaker breaker = new ThresholdBreaker(1, 60);
    private final ConcurrencyRegistry registry = new ConcurrencyRegistry();

    private ManualClock clock;

    @org.junit.jupiter.api.BeforeEach
    void registerVirtualClock() {
        clock = ManualClock.startingNow();
        CoreMetrics.registerClock(clock);
    }

    @org.junit.jupiter.api.AfterEach
    void restoreDefaultClock() {
        CoreMetrics.registerClock(CoreMetrics.defaultClock());
    }

    private static ModelClassCandidate candidate(String provider, String model) {
        return new ModelClassCandidate(provider, model, null, null, null);
    }

    /** wallet stub：仅覆写 remaining 视角（remaining=400；est>400 的候选被预算剔除）。 */
    private static QuotaWalletManager stubWallet(long remaining) {
        return new QuotaWalletManager() {
            @Override
            public Long remainingCreditOf(String userId) {
                return remaining;
            }
        };
    }

    @Test
    void decorator_forwardsAllowCallStateMigration_r2Major1() {
        ModelClassCandidate a = candidate("p", "m");
        breaker.recordFailure(a.getModelKey()); // 阈值 1 → OPEN
        assertEquals(CircuitState.OPEN, breaker.getState(a.getModelKey()));

        IModelClassHealth decorated = new CostAwareHealthView(
                new CandidateHealthProvider(breaker, registry), "u1", stubWallet(500L), 400L);

        // 冷却未满：装饰器 allowCall 转发投影 false（不迁移不占 probe 槽）
        assertTrue(!decorated.allowCall(a), "OPEN 冷却未满 → allowCall false");

        clock.advance(80); // 冷却期满（虚拟时钟）

        // 红形态：装饰器只覆写 healthOf 不转发 allowCall → 迁移静默丢失。
        // 绿形态：转发 → 权威 allowCall 放行 + OPEN→HALF_OPEN 真实迁移。
        assertTrue(decorated.allowCall(a), "冷却期满 → 装饰器 allowCall 转发放行");
        assertEquals(CircuitState.HALF_OPEN, breaker.getState(a.getModelKey()),
                "allowCall 转发必须真实承载 OPEN→HALF_OPEN 迁移（review r2 Major-1）");
    }

    @Test
    void decorator_fillsCostView_estAndRemaining() {
        // pricing fixture（gateway 默认 VFS）：cost-test/cost-model-probe 10.0/20.0 无 slot
        // estInTokens 直传 400 → (400×10 + 1024×20)/1000 × 1e6 = 24_480_000（手算基；
        // 与 TestCostEstimatePlan2685 的序列化字符数口径不同——本装饰器测试直传 token 数）
        // 视图填充以 enabled=true 为前提（enabled=false 恒 null 由独立钉覆盖）
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        try {
            assertViewFilled();
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        }
    }

    private void assertViewFilled() {
        IModelClassHealth decorated = new CostAwareHealthView(
                new CandidateHealthProvider(breaker, registry), "u1", stubWallet(500L), 400L);
        CostHealthView view = decorated.costViewOf(candidate("cost-test", "cost-model-probe"));
        assertNotNull(view);
        assertEquals(24_480_000L, view.getCostCreditEstimate());
        assertEquals(1.0, view.getSlotMultiplier(), "probe 无 slot → 倍率 1.0");
        assertEquals("none", view.getSlotTag(), "probe 无 slot → tag none");
        assertEquals(500L, view.getWalletRemainingCredit(), "remaining 装配自 wallet 双周期取紧");
    }

    @Test
    void decorator_disabled_viewNull_enabledOnNoWallet_priceOrderingPerR2() {
        // 钉 1：enabled=false（缺省）→ 视图恒 null（总开关语义不变，2687 R2）
        IModelClassHealth disabled = new CostAwareHealthView(
                new CandidateHealthProvider(breaker, registry), "u1", stubWallet(500L), 400L);
        assertNull(disabled.costViewOf(candidate("cost-test", "cost-model-probe")),
                "enabled=false：视图恒 null（退化声明序，r2 Major）");

        // 钉 2（plan 2687 R2 守卫放宽改写 2686 语义）：enabled on + wallet 未装配 →
        // est/slotMultiplier/slotTag 有值、walletRemainingCredit=null（价格排序生效、
        // 预算维度透明直通）
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        IModelClassHealth noWallet = new CostAwareHealthView(
                new CandidateHealthProvider(breaker, registry), "u1", null, 400L);
        CostHealthView view = noWallet.costViewOf(candidate("cost-test", "cost-model-probe"));
        assertNotNull(view);
        assertEquals(24_480_000L, view.getCostCreditEstimate());
        assertEquals(1.0, view.getSlotMultiplier(), "probe 无 slot → 倍率 1.0（D3）");
        assertEquals("none", view.getSlotTag(), "probe 无 slot → tag none");
        assertNull(view.getWalletRemainingCredit(), "wallet 未装配 → remaining null");
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);

        // 策略联动：无钱包 + enabled → 价格排序生效（R2 新语义方向）
        List<ModelClassCandidate> candidates = List.of(
                candidate("b", "c"), candidate("a", "b")); // 声明序首位非最低价
        io.nop.ai.gateway.routing.TestCostAwareSelectionStrategy.StubHealth priced =
                new io.nop.ai.gateway.routing.TestCostAwareSelectionStrategy.StubHealth();
        priced.views.put("b:c", new CostHealthView(500L, null));
        priced.views.put("a:b", new CostHealthView(100L, null));
        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(null, candidates, priced, Set.of());
        assertEquals("a:b", io.nop.ai.gateway.routing.TestCostAwareSelectionStrategy
                .StubHealth.name(selected), "无钱包 enabled：价格排序生效（D6 期望方向）");

        // enabled=false 退化钉保留：视图 null → 策略退化声明序逐位一致（R6）
        List<ModelClassCandidate> candidates2 = List.of(
                candidate("b", "c"), candidate("a", "b"));
        assertEquals(new DefaultSelectionStrategy().select(null, candidates2, disabled, Set.of()),
                new CostAwareSelectionStrategy().select(null, candidates2, disabled, Set.of()),
                "enabled=false → 退化声明序逐位一致（R6）");
    }

    @Test
    void strategy_budgetSkip_incrementsSkippedBudgetCounter() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CostMetricsImpl metrics = new CostMetricsImpl(registry);
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        try {
            io.nop.ai.gateway.routing.TestCostAwareSelectionStrategy.StubHealth health = new io.nop.ai.gateway.routing.TestCostAwareSelectionStrategy.StubHealth();
            health.views.put("a:b", new CostHealthView(600L, 500L)); // est > remaining → 剔
            health.views.put("b:c", new CostHealthView(600L, null)); // 不限 → 留
            new CostAwareSelectionStrategy(metrics).select(null,
                    List.of(candidate("a", "b"), candidate("b", "c")), health, Set.of());
            assertEquals(1.0, registry.counter("nop.ai.gateway.cost.selection.skipped-budget",
                    "provider", "a", "model", "b").count(), "剔除计数与候选一一对应");
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        }
    }
}
