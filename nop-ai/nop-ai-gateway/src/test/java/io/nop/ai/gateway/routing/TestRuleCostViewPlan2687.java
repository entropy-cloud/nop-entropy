package io.nop.ai.gateway.routing;

import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.config.AppConfig;
import io.nop.ai.core.reliability.CircuitState;
import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.gateway.cost.CostConfigs;
import io.nop.rule.core.IRuleManager;
import io.nop.rule.core.execute.RuleManager;
import io.nop.ai.gateway.routing.IModelClassHealth.CostHealthView;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.autotest.junit.JunitBaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2687 C6 Phase 2（rule #22/#25）：规则输入视图 cost 4 键投影与
 * 「闲时优先 provider X」纯配置规则端到端（cost on/off 两形态）。
 *
 * <p>专用 fixture（review M2/M3 裁定，不动共享 _default.pricing.xml、不用时区技巧）：
 * model-class = cost-rule-test/_default.model-class.xml（index0 fullprice-y/m1 ×1.0 对照、
 * index1 offpeak-x/m2 全天 ×0.5 闲时）；pricing = cost-rule-test/_default.pricing.xml；
 * 规则 = rule-selection/cost-prefer-offpeak v1（纯 XML：offPeakIndex computed + 兜底
 * index 0）。</p>
 */
public class TestRuleCostViewPlan2687 extends JunitBaseTestCase {

    private static final String RULE_NAME = "rule-selection/cost-prefer-offpeak";

    @BeforeAll
    static void useCostRuleFixtures() {
        // 作用域赋值 + 恢复（TestRuleBasedSelectionStrategy 先例：避免污染同 fork failover 家族）
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path",
                "/nop/ai/llm/cost-rule-test/_default.model-class.xml");
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.core.pricing-config-path",
                "/nop/ai/pricing/cost-rule-test/_default.pricing.xml");
    }

    @AfterAll
    static void restoreFixtures() {
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.llm.model-class-config-path", null);
        AppConfig.getConfigProvider().assignConfigValue("nop.ai.core.pricing-config-path", null);
    }

    private static ModelClassCandidate candidate(int index) {
        // fixture 声明序：index0 test-accounts/m1（×1.0 对照）、index1 test-accounts/m2（全天 ×0.5）
        return index == 0 ? new ModelClassCandidate("test-accounts", "m1", null, null, null)
                : new ModelClassCandidate("test-accounts", "m2", null, null, null);
    }

    private RuleBasedSelectionStrategy strategy() {
        RuleBasedSelectionStrategy strategy = new RuleBasedSelectionStrategy();
        // buildInputs 投影测试不需要 ruleManager；端到端用 loadRuleManager 形态见 e2e
        return strategy;
    }

    /** 反射调 private buildInputs（策略内投影单点，直接断言 4 键与 costViewOf 一致）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> buildInputs(RuleBasedSelectionStrategy strategy,
                                            List<ModelClassCandidate> candidates,
                                            IModelClassHealth health) throws Exception {
        Method m = RuleBasedSelectionStrategy.class.getDeclaredMethod("buildInputs",
                ChatRequest.class, List.class, IModelClassHealth.class, Set.class);
        m.setAccessible(true);
        return (Map<String, Object>) m.invoke(strategy, null, candidates, health,
                java.util.Collections.emptySet());
    }

    private IModelClassHealth decoratedHealth(String userId) {
        return new CostAwareHealthView(
                new CandidateHealthProvider(new ThresholdBreaker(3, 60_000L),
                        new ConcurrencyRegistry()),
                userId, null, 400L);
    }

    @Test
    void healthMapCostKeys_matchCostView_enabled() throws Exception {
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        try {
            List<ModelClassCandidate> candidates = List.of(candidate(0), candidate(1));
            IModelClassHealth health = decoratedHealth("u1");
            Map<String, Object> inputs = buildInputs(strategy(), candidates, health);
            Map<Integer, Map<String, Object>> healthView =
                    (Map<Integer, Map<String, Object>>) inputs.get("health");

            // ①视图可见性：4 键与 costViewOf 逐字段一致
            CostHealthView v0 = health.costViewOf(candidates.get(0));
            CostHealthView v1 = health.costViewOf(candidates.get(1));
            Map<String, Object> item0 = healthView.get(0);
            Map<String, Object> item1 = healthView.get(1);
            assertEquals(v0.getCostCreditEstimate(), item0.get("costCreditEstimate"));
            assertEquals(v0.getWalletRemainingCredit(), item0.get("walletRemainingCredit"));
            assertEquals(v0.getSlotMultiplier(), item0.get("costSlotMultiplier"));
            assertEquals(v0.getSlotTag(), item0.get("costSlotTag"));
            // ③区分度：index0 fullprice（无 slot → 1.0/none）、index1 offpeak（全天 ×0.5/0-23:59×0.5）
            assertEquals(1.0, item0.get("costSlotMultiplier"));
            assertEquals("none", item0.get("costSlotTag"));
            assertEquals(0.5, item1.get("costSlotMultiplier"));
            assertEquals("00:00-23:59×0.5", item1.get("costSlotTag"));
            assertNotNull(item1.get("costCreditEstimate"));
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        }
    }

    @Test
    void healthMapCostKeys_nullWhenDisabled() throws Exception {
        // ②null 语义：enabled off → 视图 null → 4 键存在值为 null（不缺键不抛错）
        List<ModelClassCandidate> candidates = List.of(candidate(0), candidate(1));
        IModelClassHealth health = decoratedHealth("u1"); // enabled=false（缺省）
        Map<String, Object> inputs = buildInputs(strategy(), candidates, health);
        Map<Integer, Map<String, Object>> healthView =
                (Map<Integer, Map<String, Object>>) inputs.get("health");
        Map<String, Object> item = healthView.get(0);
        assertTrue(item.containsKey("costCreditEstimate") && item.get("costCreditEstimate") == null);
        assertTrue(item.containsKey("costSlotMultiplier") && item.get("costSlotMultiplier") == null);
        assertTrue(item.containsKey("costSlotTag") && item.get("costSlotTag") == null);
        // 既有 5 键零回归（health Map 追加键不破坏既有形态）
        assertEquals("CLOSED", item.get("circuitState"));
        assertEquals(true, item.get("allowCall"), "CLOSED → allowCall 投影 true");
    }

    @Test
    void e2e_costOn_ruleSelectsOffpeak_index1() {
        // R5 端到端（rule #22）：规则文件（纯配置）→ 策略 → cost on → 命中闲时 index1
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        try {
            RuleBasedSelectionStrategy strategy = new RuleBasedSelectionStrategy();
            strategy.setRuleName(RULE_NAME);
            strategy.setRuleVersion(1L);
            io.nop.rule.core.IRuleManager ruleManager = loadRuleManager();
            if (ruleManager != null) {
                strategy.setRuleManager(ruleManager);
            }
            List<ModelClassCandidate> candidates = List.of(candidate(0), candidate(1));
            IModelClassHealth health = decoratedHealth("u1");
            ModelClassCandidate selected = strategy.select(null, candidates, health,
                    java.util.Collections.emptySet());
            assertEquals(candidate(1), selected, "cost on：闲时分支命中 → 选 offpeak-x index1");
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        }
    }

    @Test
    void e2e_costOff_fallbackDeclarationOrder_index0() {
        // cost off：视图 null → costSlotMultiplier null → 闲时分支不命中 → 兜底 index0
        RuleBasedSelectionStrategy strategy = new RuleBasedSelectionStrategy();
        strategy.setRuleName(RULE_NAME);
        strategy.setRuleVersion(1L);
        io.nop.rule.core.IRuleManager ruleManager = loadRuleManager();
        if (ruleManager != null) {
            strategy.setRuleManager(ruleManager);
        }
        List<ModelClassCandidate> candidates = List.of(candidate(0), candidate(1));
        IModelClassHealth health = decoratedHealth("u1");
        ModelClassCandidate selected = strategy.select(null, candidates, health,
                java.util.Collections.emptySet());
        assertEquals(candidate(0), selected, "cost off：兜底声明序 index0（不静默吞分支）");
    }

    @Test
    void e2e_routerRealWalk_costOn_selectsOffpeak() {
        // router 真实游走（接线 rule #23）：decorator health 经 forRequest 注入 →
        // 策略 → 选中 offpeak index1 ≠ 声明序首位
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        try {
            RuleBasedSelectionStrategy strategy = new RuleBasedSelectionStrategy();
            strategy.setRuleName(RULE_NAME);
            strategy.setRuleVersion(1L);
            io.nop.rule.core.IRuleManager ruleManager = loadRuleManager();
            if (ruleManager != null) {
                strategy.setRuleManager(ruleManager);
            }
            ChatOptions options = new ChatOptions();
            options.setModel("m1");
            IModelClassHealth health = decoratedHealth("u1");
            ModelClassRouter router = ModelClassRouter.forRequest(null, options,
                    strategy, null, null, health);
            ModelClassCandidate selected = router.selectNext();
            assertEquals("m2", selected.getModel(), "router 真实游走 → 闲时候选 m2（≠声明序首位 m1；accountKey 经解析为 backup-1，比对 model）");
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(
                    CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        }
    }

    /**
     * 规则管理器装配（照 TestRuleBasedSelectionStrategy 先例 new RuleManager()——
     * 规则文件经 RuleServiceHelper 实证路径 /nop/rule/{ruleName}/v{version}.rule.xml 加载）。
     */
    private io.nop.rule.core.IRuleManager loadRuleManager() {
        return new RuleManager();
    }
}
