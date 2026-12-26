package io.nop.ai.gateway.cost;

import io.nop.api.core.config.AppConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2686 C5 Phase 2：quotaUnit 键面（R2）+ skipped-budget 指标（D9）。
 */
public class TestQuotaUnitAndSkippedBudgetPlan2686 {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CostMetricsImpl metrics = new CostMetricsImpl(registry);

    @AfterEach
    void restoreConfig() {
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), false);
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_QUOTA_UNIT.getName(), "token");
    }

    @Test
    void quotaUnit_default_token() {
        assertEquals("token", CostCalculator.quotaUnit());
    }

    @Test
    void quotaUnit_invalid_warnFallback_token() {
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_QUOTA_UNIT.getName(), "credits?");
        assertEquals("token", CostCalculator.quotaUnit(), "非法值 WARN 回退 token（不静默死配置）");
    }

    @Test
    void quotaUnit_credit_warnButRecognized_c7Semantics() {
        // R2 裁定：合法 credit 在 C5 亦 WARN（credit 窗口执行属 C7，仍按 token 闸）——
        // 读取点识别值域但不改 token 闸语义（无执行分支 = 无空壳）
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_QUOTA_UNIT.getName(), "credit");
        assertEquals("credit", CostCalculator.quotaUnit());
    }

    @Test
    void skippedBudget_counter_tagsAndCount() {
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(), true);
        metrics.onSkippedBudget("prov-a", "model-a");
        metrics.onSkippedBudget("prov-a", "model-a");
        metrics.onSkippedBudget("prov-b", "model-b");
        assertEquals(2.0, registry.counter("nop.ai.gateway.cost.selection.skipped-budget",
                "provider", "prov-a", "model", "model-a").count());
        assertEquals(1.0, registry.counter("nop.ai.gateway.cost.selection.skipped-budget",
                "provider", "prov-b", "model", "model-b").count());
    }

    @Test
    void skippedBudget_enabledOff_noMeter() {
        // enabled=false（缺省态）→ 不打：registry 无 cost meter（r2 Major 同构守卫）
        metrics.onSkippedBudget("prov-a", "model-a");
        assertTrue(registry.getMeters().isEmpty(), "enabled off：registry 无 cost meter");
    }
}
