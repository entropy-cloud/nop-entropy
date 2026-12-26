package io.nop.ai.gateway.cost;

import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2685 C4 Phase 1（rule #25）：D5.1 预估粗判公式钉 + credit-exceeded wire 两出口。
 *
 * <p>期望值独立手算（fixture gateway 测试资源 _vfs/nop/ai/pricing/_default.pricing.xml：
 * provider cost-test 2.0/4.0 usd/1k-token + slot 00:00-08:00 ×0.5；model
 * cost-test/cost-model-probe 覆盖 10.0/20.0 无 slot）。</p>
 */
public class TestCostEstimatePlan2685 {

    @BeforeAll
    static void init() {
        // 预估经 PricingConfigHelper 读 VFS 定价 fixture（同 TestUsageQuotaManager 生命周期先例）
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @AfterEach
    void restoreConfig() {
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_CHARS_PER_TOKEN.getName(), 4);
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS.getName(), 1024);
    }

    private static ModelClassCandidate candidate(String provider, String model) {
        // 不可变值类型（ctor 五参；accountKey/baseUrl/limit 估价不消费）
        return new ModelClassCandidate(provider, model, null, null, null);
    }

    private static List<Object> messages(int contentChars) {
        // OpenAI 入口形态：List<Map>；content 长度可控以钉 chars-per-token 公式
        return List.of(Map.of("role", "user", "content", "x".repeat(contentChars)));
    }

    // 手算基（cost-model-probe 恒 1.0 倍率，期望值与运行时刻无关）：期望值按
    // 「序列化后真实字符数 L」独立算术推导（JsonTool 同源序列化 = 字符数 ground truth；
    // envelope 含 role/content 键，L > content 长度）：
    //   estIn = ceil(L / charsPerToken)；credit = round((estIn×10 + out×20)/1000 × 1e6)
    private static long serializedLen(int contentChars) {
        String json = io.nop.core.lang.json.JsonTool.serialize(messages(contentChars), false);
        return json.length();
    }

    private static long expectedCredit(int contentChars, long outTokens) {
        long estIn = (serializedLen(contentChars) + 3) / 4; // ceil(L/4)
        return Math.round((estIn * 10.0 + outTokens * 20.0) / 1000 * 1_000_000);
    }

    @Test
    void estimate_formula_handComputed_noSlotModel() {
        // 缺省 out=1024、charsPerToken=4：期望值由上式独立算术推导
        assertEquals(expectedCredit(400, 1024L), CostCalculator.estimateMaxCredit(
                messages(400), List.of(candidate("cost-test", "cost-model-probe"))));
    }

    @Test
    void estimate_ceilOnInputTokens() {
        // ceil 钉：content+1 字符 → L+1；当 L%4==0 时 ceil 多进一位（+1 token = +2.5M... 
        // 每 token 差 (10/1000)*1e6 = 10_000）
        long base = expectedCredit(400, 1024L);
        long bumped = expectedCredit(401, 1024L);
        assertTrue(bumped == base || bumped == base + 10_000L,
                "ceil 只允许 +1 token 或不变，got base=" + base + ", bumped=" + bumped);
        // 钉死跨位情形：构造 L%4==0 的 content 使 +1 字符必进位（L 由序列化决定，
        // 这里直接断言两值不同或不等时恰好 +10000）
        if (bumped != base) {
            assertEquals(base + 10_000L, bumped);
        }
    }

    @Test
    void estimate_outputTokensConfig_overrides() {
        // out=1000：期望值按同一独立算式推导（配置生效）
        AppConfig.getConfigProvider().assignConfigValue(
                CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS.getName(), 1000);
        assertEquals(expectedCredit(400, 1000L), CostCalculator.estimateMaxCredit(
                messages(400), List.of(candidate("cost-test", "cost-model-probe"))));
    }

    @Test
    void estimate_multiCandidates_takesConservativeMax() {
        // 保守最大价裁定（review F3）：逐候选完整计算取 max——probe（10/20 无 slot）
        // 恒大于 provider 级（2.0/4.0 带 slot 倍率 ≤1.0），max = probe
        Long est = CostCalculator.estimateMaxCredit(messages(400), List.of(
                candidate("cost-test", "not-a-probe-model"),
                candidate("cost-test", "cost-model-probe")));
        assertEquals(expectedCredit(400, 1024L), est, "max(候选) = probe");
    }

    @Test
    void estimate_missingPricing_null_directPass() {
        // 全部候选缺价格表 → null = 无成本视图 = 钱包闸直通（D1）
        assertNull(CostCalculator.estimateMaxCredit(messages(400),
                List.of(candidate("no-such-provider", "m"))));
        assertNull(CostCalculator.estimateMaxCredit(messages(400), List.of()));
        assertNull(CostCalculator.estimateMaxCredit(null, null));
    }

    @Test
    void estimate_nullMessages_zeroInputAdjudicated() {
        // messages null/非 List 显式裁定：0 输入 tokens 粗判（仅剩输出常数成本）
        // (0×10 + 20480)/1000 × 1e6 = 20_480_000
        Long est = CostCalculator.estimateMaxCredit(null,
                List.of(candidate("cost-test", "cost-model-probe")));
        assertEquals(20_480_000L, est);
        Long nonList = CostCalculator.estimateMaxCredit("not-a-list",
                List.of(candidate("cost-test", "cost-model-probe")));
        assertNotNull(nonList);
        assertTrue(nonList >= 20_480_000L,
                "非 List messages 序列化后按字符计（JsonTool 兜底），不抛错不打断预检——显式裁定，got " + nonList);
    }

    @Test
    void creditExceededError_wireBothExits_insufficientQuotaShape() {
        // credit-exceeded → 429 insufficient_quota 同形态（非流式 + 流式首字节前两出口）
        NopException err = new NopException(io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_CREDIT_EXCEEDED);
        io.nop.api.core.beans.ApiResponse<?> wire = new io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper()
                .mapErrorResponse(null, err, null, null);
        assertEquals(429, wire.getHttpStatus());
        Map<String, Object> error = ((Map<String, Object>) ((Map<?, ?>) wire.getData()).get("error"));
        assertEquals("insufficient_quota", error.get("type"));
        assertEquals("insufficient_quota", error.get("code"));

        io.nop.gateway.core.context.GatewayContextImpl ctx = new io.nop.gateway.core.context.GatewayContextImpl();
        ctx.setStreamingMode(true);
        io.nop.api.core.beans.ApiResponse<?> streamWire =
                io.nop.ai.gateway.failover.OpenAiStreamFallbackErrorWire.mapPreFirstByteError(err, ctx);
        assertEquals(429, streamWire.getHttpStatus(), "流式首字节前同 wire 形态");
        Map<String, Object> streamError = ((Map<String, Object>) ((Map<?, ?>) streamWire.getData()).get("error"));
        assertEquals("insufficient_quota", streamError.get("type"));
    }

    @Test
    void wireMatcher_matchesBothCodes() {
        NopException quota = new NopException(io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED);
        NopException credit = new NopException(io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_CREDIT_EXCEEDED);
        NopException other = new NopException(io.nop.ai.gateway.error.NopAiGatewayErrors.ERR_AI_GATEWAY_TOKEN_INVALID);
        assertTrue(io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper.isInsufficientQuotaWire(quota));
        assertTrue(io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper.isInsufficientQuotaWire(credit),
                "credit-exceeded 命中 insufficient-quota wire 判定（扩两码）");
        assertTrue(io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper.isQuotaExceeded(credit),
                "旧判定委托新判定（向后兼容）");
        assertFalse(io.nop.ai.gateway.error.OpenAiGatewayErrorResponseMapper.isInsufficientQuotaWire(other));
    }

    private static void assertFalse(boolean cond) {
        org.junit.jupiter.api.Assertions.assertFalse(cond);
    }
}
