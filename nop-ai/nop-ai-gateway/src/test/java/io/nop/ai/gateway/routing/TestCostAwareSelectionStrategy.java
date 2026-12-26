package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.gateway.routing.IModelClassHealth.CostHealthView;
import io.nop.ai.core.reliability.CircuitState;
import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.ai.gateway.routing.NopAiRoutingErrors.ERR_AI_MODEL_CLASS_SATURATED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * plan 2686 C5 Phase 1（rule #25 清单 ①-⑥）：CostAwareSelectionStrategy 排序语义。
 * 内存 stub 形态（无 ORM/无 VFS——纯策略逻辑钉）。
 *
 * <p>①排序（价差选最低/同价声明序）；②健康优先（最低价候选不可用不回选）；
 * ③预算剔除（双周期任一超限/limit null 直通）；④缺表退化声明序（与
 * DefaultSelectionStrategy 逐位一致）；⑤pool 空 → null → router 饱和 fail-loud；
 * ⑥attempted 跳过。</p>
 */
public class TestCostAwareSelectionStrategy extends io.nop.autotest.junit.JunitBaseTestCase {

    // router 真实游走 fixture（TestRuleBasedSelectionStrategy 先例同款）：gateway 默认
    // _default.model-class.xml 成员是 gw-model-*（无 deepseek-v4），routing-test fixture
    // 的 tier-v4 才有 deepseek-v4 成员——显式指到 routing-test（作用域赋值 + 恢复，
    // 避免污染同 fork 的 failover 测试家族）
    @org.junit.jupiter.api.BeforeAll
    static void useRoutingTestFixtures() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path",
                "/nop/ai/llm/routing-test/_default.model-class.xml");
    }

    @org.junit.jupiter.api.AfterAll
    static void restoreModelClassPath() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
    }



    private static final ChatRequest REQUEST = new ChatRequest();

    /** 内存 stub：健康（available）+ 可选 cost 视图（按 candidate 名映射）。 */
    static class StubHealth implements IModelClassHealth {
        final Map<String, Boolean> available = new HashMap<>();
        final Map<String, Boolean> saturated = new HashMap<>();
        final Map<String, CostHealthView> views = new HashMap<>();

        @Override
        public CandidateHealth healthOf(ModelClassCandidate candidate) {
            boolean avail = available.getOrDefault(name(candidate), true);
            boolean sat = saturated.getOrDefault(name(candidate), false);
            if (sat) {
                // 并发饱和：cur >= limit（isConcurrencySaturated 语义）
                return new CandidateHealth(CircuitState.CLOSED, 10, 1);
            }
            if (!avail) {
                // 熔断 OPEN 冷却未满：allowCall 投影 false
                return new CandidateHealth(CircuitState.OPEN, 0, null, false);
            }
            return new CandidateHealth(CircuitState.CLOSED, 0, null);
        }

        @Override
        public CostHealthView costViewOf(ModelClassCandidate candidate) {
            return views.get(name(candidate));
        }

        static String name(ModelClassCandidate c) {
            return c.getProvider() + ":" + c.getModel();
        }
    }

    private static ModelClassCandidate candidate(String provider, String model) {
        return new ModelClassCandidate(provider, model, null, null, null);
    }

    @Test
    void select_lowestCost_wins_andTieBreakDeclarationOrder() {
        StubHealth health = new StubHealth();
        health.views.put("a:b", new CostHealthView(300L, 999_999L));
        health.views.put("b:c", new CostHealthView(100L, 999_999L));
        health.views.put("c:d", new CostHealthView(200L, 999_999L));

        List<ModelClassCandidate> candidates = List.of(
                candidate("a", "b"), candidate("b", "c"), candidate("c", "d"));

        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        assertEquals("b:c", StubHealth.name(selected), "①价差 → 选最低价");

        // 同价 → 声明序首位
        health.views.put("a:b", new CostHealthView(100L, 999_999L));
        selected = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        assertEquals("a:b", StubHealth.name(selected), "①同价 tie-break 声明序");
    }

    @Test
    void healthNeverSubordinateToCost_lowestCostUnavailableSkipped() {
        StubHealth health = new StubHealth();
        health.views.put("a:b", new CostHealthView(1L, null)); // 最低价但熔断 OPEN
        health.available.put("a:b", false);
        health.views.put("b:c", new CostHealthView(500L, null));

        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(REQUEST, List.of(candidate("a", "b"), candidate("b", "c")),
                        health, new HashSet<>());
        assertEquals("b:c", StubHealth.name(selected),
                "②健康优先：最低价候选熔断不可用 → 仍选健康候选，不因成本回选");
    }

    @Test
    void budgetFilter_skipsOverLimit_anyPeriod() {
        StubHealth health = new StubHealth();
        health.views.put("a:b", new CostHealthView(600L, null));
        health.views.put("b:c", new CostHealthView(600L, null));
        List<ModelClassCandidate> candidates = List.of(
                candidate("a", "b"), candidate("b", "c"));

        // 预算过滤口径（R4）：est > remaining（剩余额度）→ 剔除；remaining 装配自
        // QuotaWalletManager 双周期取紧（同 checkCredit 数学等价）
        health.views.put("a:b", new CostHealthView(600L, 500L)); // est 600 > remaining 500 → 剔
        health.views.put("b:c", new CostHealthView(600L, 400L)); // est 600 > remaining 400 → 剔
        assertNull(new CostAwareSelectionStrategy()
                        .select(REQUEST, candidates, health, new HashSet<>()),
                "③双候选均超限 → pool 空 → null");

        // limit null / 无钱包（remaining null = 不限）→ 直通选声明序首位
        health.views.put("a:b", new CostHealthView(600L, null));
        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        assertEquals("a:b", StubHealth.name(selected), "③limit null/无钱包直通");
    }

    @Test
    void missingCostView_degradesToDeclarationOrder_sameAsDefault() {
        StubHealth health = new StubHealth(); // 视图全 null
        List<ModelClassCandidate> candidates = List.of(
                candidate("c", "d"), candidate("a", "b"), candidate("b", "c"));

        ModelClassCandidate costAware = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        ModelClassCandidate defaultSel = new DefaultSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        assertEquals(defaultSel, costAware, "④缺表退化：与 DefaultSelectionStrategy 逐位一致（声明序首个）");
    }

    @Test
    void emptyPool_returnsNull_andRouterFailsLoudSaturated() {
        StubHealth health = new StubHealth();
        health.available.put("a:b", false);
        List<ModelClassCandidate> candidates = List.of(candidate("a", "b"));

        assertNull(new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>()), "⑤pool 空 → null");

        // router 既有饱和 fail-loud 语义复用（零改动）：真实 router 游走——
        // gateway 测试 VFS model-class fixture（tier-v4）候选全部 attempted → 策略 null
        // → doSelect 抛 ERR_AI_MODEL_CLASS_SATURATED
        ChatOptions options = new ChatOptions();
        options.setModel("deepseek-v4"); // fixture: tier-v4 members
        ModelClassRouter router = ModelClassRouter.forRequest(null, options,
                new CostAwareSelectionStrategy(), null, null, null);
        router.getInClassCandidates().forEach(router.getAttempted()::add);
        NopException ex = assertThrows(NopException.class, router::selectNext);
        assertEquals(ERR_AI_MODEL_CLASS_SATURATED.getErrorCode(), ex.getErrorCode(),
                "⑤pool 空 → router 既有饱和 fail-loud（零改动复用）");
    }

    @Test
    void attemptedCandidates_skipped() {
        StubHealth health = new StubHealth();
        health.views.put("a:b", new CostHealthView(100L, null));
        health.views.put("b:c", new CostHealthView(200L, null));
        List<ModelClassCandidate> candidates = List.of(
                candidate("a", "b"), candidate("b", "c"));

        Set<ModelClassCandidate> attempted = new HashSet<>();
        attempted.add(candidate("a", "b"));
        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, attempted);
        assertEquals("b:c", StubHealth.name(selected), "⑥attempted 跳过不重复返回");
    }

    @Test
    void nullHealth_failsFast() {
        NopException ex = assertThrows(NopException.class, () -> new CostAwareSelectionStrategy()
                .select(REQUEST, List.of(candidate("a", "b")), null, new HashSet<>()));
        assertEquals(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG.getErrorCode(), ex.getErrorCode());
    }


    // ---------------- plan 2688 Phase 5：allowCall 时序收敛（成本序逐个复查） ----------------

    /** 计数 stub：权威 allowCall 可按候选名注入结果，并记录调用序（probe 槽语义钉）。 */
    static class CountingHealth extends StubHealth {
        final Map<String, Boolean> authoritativeAllow = new HashMap<>();
        final List<String> allowCallOrder = new java.util.ArrayList<>();

        @Override
        public boolean allowCall(ModelClassCandidate candidate) {
            allowCallOrder.add(StubHealth.name(candidate));
            return authoritativeAllow.getOrDefault(StubHealth.name(candidate), true);
        }
    }

    @Test
    void authoritativeAllowCall_invokedOnlyForWinner_inCostOrder() {
        // 成本序 c(1) < a(100)：静态健康/预算全过 → 权威 allowCall 只被 winner 调用一次
        //（竞选失败者不再触发——2686 audit Major-1 probe 槽偏差消除的直接证据）
        CountingHealth health = new CountingHealth();
        health.views.put("a:b", new CostHealthView(100L, null));
        health.views.put("c:d", new CostHealthView(1L, null));
        List<ModelClassCandidate> candidates = List.of(candidate("a", "b"), candidate("c", "d"));

        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        assertEquals("c:d", StubHealth.name(selected), "成本序 winner = c:d");
        assertEquals(List.of("c:d"), health.allowCallOrder,
                "权威 allowCall 仅被 winner 调用一次（失败者零调用）");
    }

    @Test
    void authoritativeAllowCallFalse_takesNextBest_inCostOrder() {
        // 最便宜候选静态健康投影通过（healthOf available=true），权威复查 false（探针在飞形态）
        // → 取成本序次优；误判剔除不计 skipped-budget（健康面 ≠ 预算面）
        CountingHealth health = new CountingHealth();
        health.views.put("a:b", new CostHealthView(1L, null));
        health.views.put("b:c", new CostHealthView(2L, null));
        health.authoritativeAllow.put("a:b", false);
        List<ModelClassCandidate> candidates = List.of(candidate("a", "b"), candidate("b", "c"));

        ModelClassCandidate selected = new CostAwareSelectionStrategy()
                .select(REQUEST, candidates, health, new HashSet<>());
        assertEquals("b:c", StubHealth.name(selected), "winner 权威拒绝 → 成本序次优");
        assertEquals(List.of("a:b", "b:c"), health.allowCallOrder, "按成本序逐个复查");
    }

    @Test
    void authoritativeAllowCallAllRejected_returnsNull_noBudgetMetric() {
        CountingHealth health = new CountingHealth();
        health.views.put("a:b", new CostHealthView(1L, null));
        health.authoritativeAllow.put("a:b", false);

        assertNull(new CostAwareSelectionStrategy()
                .select(REQUEST, List.of(candidate("a", "b")), health, new HashSet<>()),
                "全拒 → null（调用方 fail-loud）");
        assertEquals(List.of("a:b"), health.allowCallOrder);
    }
}
