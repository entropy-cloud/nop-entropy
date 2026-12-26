package io.nop.ai.gateway;

import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.routing.CandidateHealth;
import io.nop.ai.gateway.routing.IModelClassHealth;
import io.nop.ai.gateway.routing.ISelectionStrategy;
import io.nop.ai.gateway.routing.ModelClassRouter;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.ioc.loader.AppBeanContainerLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2686 C5 Phase 2 接线验证（rule #23，Anti-Hollow）：照
 * {@code TestRuleBasedSelectionStrategyIoC} real-container 形态——
 * ① 新 strategy bean 从测试容器解析为 {@code ISelectionStrategy}；
 * ② 排序结果区分度断言：经 {@code ModelClassRouter.forRequest} 真实游走，
 * 声明序首位候选被预算剔除 → router 返回第二候选（策略被调证据 = 结果来自
 * 成本排序而非声明序；声明序形态下 router 必返首位——对照断言）。
 */
class TestCostAwareSelectionStrategyIoC {

    @BeforeAll
    public static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private IBeanContainer startContainer(String resourcePath) {
        IResource resource = VirtualFileSystem.instance().getResource(resourcePath);
        IBeanContainer container = new AppBeanContainerLoader()
                .loadFromResource("test-cost-strategy-ioc", resource);
        container.start();
        return container;
    }

    private static ModelClassCandidate candidate(String provider, String model) {
        return new ModelClassCandidate(provider, model, null, null, null);
    }

    /** stub health：cost 视图按候选名映射（remaining=null=不限 / 数值=受限）。 */
    private static IModelClassHealth health(Map<String, IModelClassHealth.CostHealthView> views) {
        return new IModelClassHealth() {
            @Override
            public CandidateHealth healthOf(ModelClassCandidate candidate) {
                return new CandidateHealth(
                        io.nop.ai.core.reliability.CircuitState.CLOSED, 0, null);
            }

            @Override
            public CostHealthView costViewOf(ModelClassCandidate candidate) {
                return views.get(candidate.getProvider() + ":" + candidate.getModel());
            }
        };
    }

    @Test
    void strategyBeanResolvesAsSelectionStrategy() {
        IBeanContainer container = startContainer(
                "/test/beans/test-cost-aware-selection-strategy-ioc.beans.xml");
        try {
            Object bean = container.getBean("nopAiCostAwareSelectionStrategy");
            assertNotNull(bean);
            assertTrue(bean instanceof io.nop.ai.gateway.routing.CostAwareSelectionStrategy,
                    "strategy bean 解析为 CostAwareSelectionStrategy（非 default opt-in）");
        } finally {
            container.stop();
        }
    }

    @Test
    void routerReallyInvokesStrategy_budgetSkipChangesSelection() {
        IBeanContainer container = startContainer(
                "/test/beans/test-cost-aware-selection-strategy-ioc.beans.xml");
        try {
            ISelectionStrategy strategy = (ISelectionStrategy)
                    container.getBean("nopAiCostAwareSelectionStrategy");
            assertNotNull(strategy);

            // 声明序：gw-test/gw-model-1 (declared-first, remaining=1) 被预算剔除 →
            // 策略返回 gw-test2/gw-model-2 (declared-second, 不限) ≠ 声明序首位
            // = 策略真实被调（候选来自 gateway 默认 model-class fixture tier-gw）
            ChatOptions options = new ChatOptions();
            options.setModel("gw-model-1");
            Map<String, IModelClassHealth.CostHealthView> views = new LinkedHashMap<>();
            views.put("gw-test:gw-model-1", new IModelClassHealth.CostHealthView(10L, 1L));
            views.put("gw-test2:gw-model-2", new IModelClassHealth.CostHealthView(10L, null));

            ModelClassRouter router = ModelClassRouter.forRequest(null, options,
                    strategy, null, null, health(views));
            ModelClassCandidate selected = router.selectNext();
            assertNotNull(selected);
            assertEquals("gw-test2:gw-model-2", selected.getProvider() + ":" + selected.getModel(),
                    "router 返回候选来自成本排序（预算剔除声明序首位）= 策略真实被调");
        } finally {
            container.stop();
        }
    }
}
