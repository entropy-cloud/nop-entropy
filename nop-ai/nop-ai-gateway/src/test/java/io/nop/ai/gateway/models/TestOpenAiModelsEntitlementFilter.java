package io.nop.ai.gateway.models;

import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.routing.IUserModelEntitlement;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2673 WI5 Phase 2：/v1/models 出口按 entitlement 收缩（rule #25 + rule #23
 * 接线断言：listModels(userId) 运行时确实消费 entitlement.filter）。
 * fixture = wi3-models.model-class.xml（成员 wi3-model-a/b/c，候选 provider test-accounts）。
 */
public class TestOpenAiModelsEntitlementFilter {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @SuppressWarnings("unchecked")
    private static List<String> modelIds(OpenAiModelsAggregator aggregator, String userId) {
        Map<String, Object> wire = aggregator.listModels(userId);
        List<Map<String, Object>> data = (List<Map<String, Object>>) wire.get("data");
        return data.stream().map(e -> String.valueOf(e.get("id"))).toList();
    }

    @Test
    void defaultListModels_unchanged_noEntitlement() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath("/nop/test/wi3-models.model-class.xml");
        List<String> ids = modelIds(aggregator, "u1");
        assertEquals(List.of("wi3-model-a", "wi3-model-b", "wi3-model-c"), ids,
                "userId 非 null 但未装配 entitlement → 不过滤（AllowAll 形态零回归）");
    }

    @Test
    void entitledUser_getsShrunkList_entitlementActuallyConsumed() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath("/nop/test/wi3-models.model-class.xml");
        aggregator.setEntitlement(new IUserModelEntitlement() {
            @Override
            public List<ModelClassCandidate> filter(String userId, List<ModelClassCandidate> candidates) {
                // 只授权 wi3-model-a
                return candidates.stream().filter(c -> "wi3-model-a".equals(c.getModel())).toList();
            }
        });
        List<String> ids = modelIds(aggregator, "u-entitled");
        assertEquals(List.of("wi3-model-a"), ids, "按授权面收缩（接线证据：filter 被运行时消费）");
    }

    @Test
    void nullUser_keepsFullList_zeroRegression() {
        OpenAiModelsAggregator aggregator = new OpenAiModelsAggregator();
        aggregator.setConfigPath("/nop/test/wi3-models.model-class.xml");
        aggregator.setEntitlement(new IUserModelEntitlement() {
            @Override
            public List<ModelClassCandidate> filter(String userId, List<ModelClassCandidate> candidates) {
                throw new IllegalStateException("entitlement must not be consulted for null userId");
            }
        });
        List<String> ids = modelIds(aggregator, null);
        assertEquals(3, ids.size(), "userId null（本地适配器形态）零回归直通");
        assertTrue(ids.containsAll(List.of("wi3-model-a", "wi3-model-b", "wi3-model-c")));
    }
}
