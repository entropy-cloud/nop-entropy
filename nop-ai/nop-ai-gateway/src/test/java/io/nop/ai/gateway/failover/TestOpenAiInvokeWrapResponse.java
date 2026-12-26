package io.nop.ai.gateway.failover;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.gateway.core.executor.InvokeProcessor;
import io.nop.gateway.model.GatewayInvokeModel;
import io.nop.gateway.model.GatewayRouteModel;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static io.nop.ai.gateway.failover.W7GatewayTestSupport.context;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2671 WI3 Phase 3（G-2 实测缺陷①回归钉子）：真实 HTTP InvokeProcessor 面的
 * {@code <invoke wrapResponse="true"/>} 装配——上游 OpenAI wire（顶层 choices 等 OPENAI
 * 专属键）必须整体进入 {@code ApiResponse.data}，而不是被 {@code getBodyAsBean(ApiResponse)}
 * 按 bean 属性展开（缺省 wrapResponse=false 路径对 openai wire 会抛
 * {@code nop.err.core.reflect.unknown-bean-prop: choices}——G-2 实测中该装配缺口使每请求
 * fail，Phase 1/2 的 FakeHttpClient 注入 ApiResponse 绕过了本面，故补真实 HTTP 用例钉住）。
 *
 * <p>OpenAI Entry converter（OPENAI_ENTRY）契约依赖 data=上游裸 wire map
 * （{@code toFrontendResponse} 直接消费 {@code backendResponse.getData()}）。</p>
 */
public class TestOpenAiInvokeWrapResponse {

    static final String UPSTREAM_BODY =
            "{\"id\":\"chatcmpl-x\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\","
                    + "\"message\":{\"role\":\"assistant\",\"content\":\"你好\"}}],"
                    + "\"usage\":{\"prompt_tokens\":56,\"total_tokens\":69}}";

    static HttpServer server;

    @BeforeAll
    static void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] body = UPSTREAM_BODY.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
    }

    @AfterAll
    static void tearDown() {
        if (server != null)
            server.stop(0);
    }

    /**
     * 缺陷①实测形态：wrapResponse=true（deployment app.gateway.xml 装配）→ 上游裸 wire
     * 进 ApiResponse.data，OPENAI_ENTRY converter 可消费；bean 展开面不被触达（choices
     * 不再触发 unknown-bean-prop）。
     */
    @Test
    void wrapResponseKeepsUpstreamWireInData() throws Exception {
        GatewayInvokeModel invoke = new GatewayInvokeModel();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
        invoke.setUrl((IEvalAction) ctx -> url);
        invoke.setWrapResponse(true);
        GatewayRouteModel route = new GatewayRouteModel();
        route.setId("openai-chat");
        route.setInvoke(invoke);

        InvokeProcessor processor = new InvokeProcessor(null,
                new io.nop.http.client.jdk.JdkHttpClient(new io.nop.http.api.client.HttpClientConfig()));

        ApiRequest<Object> request = new ApiRequest<>();
        request.setData(new java.util.HashMap<>());
        ApiResponse<?> res = processor.invoke(route, request,
                W7GatewayTestSupport.context(request, "/v1/chat/completions"))
                .toCompletableFuture().get(java.time.Duration.ofSeconds(30).toMillis(),
                        java.util.concurrent.TimeUnit.MILLISECONDS);

        assertEquals(200, res.getHttpStatus(), "upstream status must be preserved");
        Map<?, ?> data = assertInstanceOf(Map.class, res.getData(),
                "upstream openai wire must land in ApiResponse.data (not bean-expanded)");
        assertTrue(data.containsKey("choices"), "openai choices key must be preserved in data: " + data);
        Object choices = data.get("choices");
        Map<?, ?> choice0 = (Map<?, ?>) ((java.util.List<?>) choices).get(0);
        Map<?, ?> message = (Map<?, ?>) choice0.get("message");
        assertEquals("你好", message.get("content"));
    }
}
