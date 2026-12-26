package io.nop.ai.gateway.audit;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInvocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2675 WI7 Phase 2（rule #25）：审计拦截器单测——
 * <ul>
 *   <li>字段完整性：非流式（invoke 出口）与流式（onStreamComplete 出口）各一，
 *       含 userId/model/accountKey(masked)/tokenHash(masked)/结果/耗时/用量摘要；</li>
 *   <li>防泄漏钉子：日志输出不含明文 token/apiKey/Authorization，masked 形态与
 *       {@code AiAuthGatewayInterceptorTest} 同级；</li>
 *   <li>rule #24：userPrincipal null 时审计行为显式定义（userId/tokenHash 记 null，
 *       不跳过审计）；一次请求只落一条（多出口幂等去重）。</li>
 * </ul>
 */
public class TestAiAuditGatewayInterceptor {


    private static final String PLAIN_ACCOUNT_KEY = "sk-real-backend-secret-key-0123456789";

    private static ApiRequest<Object> chatRequest() {
        ApiRequest<Object> request = new ApiRequest<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("model", "gpt-x");
        data.put("messages", List.of(Map.of("role", "user", "content", "hi")));
        request.setData(data);
        return request;
    }

    private static IGatewayContext contextWithPrincipal(ApiRequest<?> request, String userId,
                                                        String tokenHash, String accountKey) {
        GatewayContextImpl ctx = new GatewayContextImpl();
        ctx.setRequest(request);
        ctx.setRequestPath("/v1/chat/completions");
        ctx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL,
                new GatewayTokenIdentity(userId, List.of(), null, null, null, tokenHash));
        if (accountKey != null) {
            request.setProperty("nop.ai.gateway.failover.accountKey", accountKey);
            request.setProperty("nop.ai.gateway.failover.model", "gpt-x");
        }
        return ctx;
    }

    interface AuditRun {
        void run() throws Exception;
    }

    private static List<String> captureAudit(AuditRun run) throws Exception {
        ch.qos.logback.classic.Logger logbackLogger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                        AiAuditGatewayInterceptor.AUDIT_LOGGER_NAME);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logbackLogger.addAppender(appender);
        try {
            run.run();
        } finally {
            logbackLogger.detachAppender(appender);
        }
        List<String> lines = new java.util.ArrayList<>();
        for (ch.qos.logback.classic.spi.ILoggingEvent event : appender.list) {
            lines.add(event.getFormattedMessage());
        }
        return lines;
    }

    @Test
    void nonStreaming_fieldsComplete_andMasked() throws Exception {
        ApiRequest<Object> request = chatRequest();
        IGatewayContext ctx = contextWithPrincipal(request, "alice", "abcd1234ef567890", PLAIN_ACCOUNT_KEY);
        AiAuditGatewayInterceptor interceptor = new AiAuditGatewayInterceptor();
        interceptor.onRequest(request, ctx);

        List<String> lines = captureAudit(() -> {
            interceptor.invoke(
                    new IGatewayInvocation() {
                        @Override
                        public ApiRequest<?> proceedOnRequest(ApiRequest<?> req, IGatewayContext svcCtx) {
                            return req;
                        }

                        @Override
                        public ApiResponse<?> proceedOnResponse(ApiResponse<?> resp, IGatewayContext svcCtx) {
                            return resp;
                        }

                        @Override
                        public ApiResponse<?> proceedOnError(Throwable error, IGatewayContext svcCtx) {
                            throw new UnsupportedOperationException(error);
                        }

                        @Override
                        public void proceedOnStreamStart(ApiRequest<?> req, IGatewayContext svcCtx) {
                        }

                        @Override
                        public Object proceedOnStreamElement(Object element, IGatewayContext svcCtx) {
                            return element;
                        }

                        @Override
                        public Object proceedOnStreamError(Throwable error, IGatewayContext svcCtx) {
                            throw new UnsupportedOperationException(error);
                        }

                        @Override
                        public void proceedOnStreamComplete(IGatewayContext svcCtx) {
                        }

                        @Override
                        public CompletionStage<ApiResponse<?>> proceedInvoke(ApiRequest<?> req,
                                                                             IGatewayContext svcCtx) {
                            ApiResponse<Object> resp = ApiResponse.success(Map.of(
                                    "usage", Map.of("prompt_tokens", 11, "completion_tokens", 2,
                                            "total_tokens", 13)));
                            resp.setHttpStatus(200);
                            return CompletableFuture.<ApiResponse<?>>completedFuture(resp);
                        }
                    }, request, ctx).toCompletableFuture().join();
        });

        assertEquals(1, lines.size(), "一次请求一条审计记录");
        String line = lines.get(0);
        assertTrue(line.contains("userId=alice"), "字段：userId");
        assertTrue(line.contains("model=gpt-x"), "字段：model");
        assertTrue(line.contains("tokenHash=abcd***len=16"), "字段：tokenHash(masked)——前 4 位 + 长度");
        assertTrue(line.contains("accountKey=sk-r***len=" + PLAIN_ACCOUNT_KEY.length()),
                "字段：accountKey(masked)");
        assertTrue(line.contains("result=200"), "字段：结果状态码");
        assertTrue(line.contains("usage(prompt/completion/total)=11/2/13"), "字段：用量摘要");
        assertTrue(line.contains("elapsedMs="), "字段：耗时");
    }

    @Test
    void nonStreaming_leakPrevention_noPlaintextInLog() throws Exception {
        ApiRequest<Object> request = chatRequest();
        IGatewayContext ctx = contextWithPrincipal(request, "alice", "abcd1234ef567890deadbeef",
                PLAIN_ACCOUNT_KEY);
        AiAuditGatewayInterceptor interceptor = new AiAuditGatewayInterceptor();
        interceptor.onRequest(request, ctx);

        List<String> lines = captureAudit(() -> interceptor.onStreamComplete(ctx));
        String joined = String.join("\n", lines);
        assertFalse(joined.contains(PLAIN_ACCOUNT_KEY), "明文 apiKey 绝不落日志");
        assertFalse(joined.contains("abcd1234ef567890deadbeef"), "tokenHash 全值不落日志（masked 形态）");
        assertFalse(joined.toLowerCase().contains("authorization"), "Authorization 头不落日志");
        assertTrue(joined.contains("userId=alice"));
    }

    @Test
    void streaming_completion_logsStreamResult_withUsageFromStash() throws Exception {
        ApiRequest<Object> request = chatRequest();
        IGatewayContext ctx = contextWithPrincipal(request, "bob", "hashbob123456", PLAIN_ACCOUNT_KEY);
        AiAuditGatewayInterceptor interceptor = new AiAuditGatewayInterceptor();
        interceptor.onRequest(request, ctx);
        // 流式终端 usage 帧（onStreamElement 暂存）
        ctx.setAttribute(io.nop.ai.gateway.usage.UsageQuotaManager.ATTR_STREAM_USAGE_TOTALS,
                new long[]{5L, 6L, 11L});

        List<String> lines = captureAudit(() -> interceptor.onStreamComplete(ctx));
        assertEquals(1, lines.size());
        String line = lines.get(0);
        assertTrue(line.contains("userId=bob"));
        assertTrue(line.contains("result=stream"), "流式完成出口的结果形态");
        assertTrue(line.contains("usage(prompt/completion/total)=5/6/11"),
                "流式用量摘要取自暂存 usage 帧");
    }

    @Test
    void missingPrincipal_auditsExplicitly_notSkipped_rule24() throws Exception {
        ApiRequest<Object> request = chatRequest();
        GatewayContextImpl ctx = new GatewayContextImpl();
        ctx.setRequest(request);
        ctx.setRequestPath("/v1/chat/completions");
        AiAuditGatewayInterceptor interceptor = new AiAuditGatewayInterceptor();
        interceptor.onRequest(request, ctx);

        List<String> lines = captureAudit(() -> interceptor.onStreamComplete(ctx));
        assertEquals(1, lines.size(), "身份缺失不跳过审计（rule #24 显式定义）");
        assertTrue(lines.get(0).contains("userId=null"), "userId 显式记 null");
        assertTrue(lines.get(0).contains("tokenHash=null"), "tokenHash 缺失显式记 null（不跳过审计）");
    }

    @Test
    void auditOnce_multipleExits_singleRecord() throws Exception {
        ApiRequest<Object> request = chatRequest();
        IGatewayContext ctx = contextWithPrincipal(request, "carol", "hashcarol123456", PLAIN_ACCOUNT_KEY);
        AiAuditGatewayInterceptor interceptor = new AiAuditGatewayInterceptor();
        interceptor.onRequest(request, ctx);

        List<String> lines = captureAudit(() -> {
            interceptor.onStreamComplete(ctx);
            try {
                interceptor.onError(new RuntimeException("boom"), ctx);
            } catch (RuntimeException expected) {
                // onError 契约 = 纯观测 rethrow；审计出口先落日志
            }
        });
        assertEquals(1, lines.size(), "invoke/onResponse/onError/onStreamComplete 多出口幂等去重");
    }

    @Test
    void maskSecret_sameSemanticsAsMaskKey() {
        assertEquals("***", AiAuditGatewayInterceptor.maskSecret(null));
        assertEquals("***len=4", AiAuditGatewayInterceptor.maskSecret("abcd"));
        assertEquals("abcd***len=9", AiAuditGatewayInterceptor.maskSecret("abcd12345"));
    }

    @Test
    void auditLine_containsCostCreditField_zeroRegressionCompatible() throws Exception {
        // plan 2683 Phase 2：审计行新增 costCredit 字段（方案 B 复算裁定）；无定价命中
        // （provider 属性未设 → 缺表直通）输出 none——行格式向后兼容（contains 断言旧字段不破）
        ApiRequest<Object> request = chatRequest();
        IGatewayContext ctx = contextWithPrincipal(request, "alice", "abcd1234ef567890", PLAIN_ACCOUNT_KEY);
        AiAuditGatewayInterceptor interceptor = new AiAuditGatewayInterceptor();
        interceptor.onRequest(request, ctx);

        List<String> lines = captureAudit(() -> interceptor.onStreamComplete(ctx));
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("costCredit=none"),
                "无定价视图 → costCredit=none（缺表直通 D1，格式稳定）");
        assertTrue(lines.get(0).contains("usage(prompt/completion/total)=0/0/0"));
    }

}
