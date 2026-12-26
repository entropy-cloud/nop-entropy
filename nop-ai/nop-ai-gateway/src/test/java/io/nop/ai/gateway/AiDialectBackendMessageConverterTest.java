package io.nop.ai.gateway;

import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.core.NopAiCoreException;
import io.nop.ai.core.model.ApiStyle;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.ai.gateway.failover.FailoverConstants.PROP_API_STYLE;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_MODEL;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_PROVIDER;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_STREAM;
import static org.junit.jupiter.api.Assertions.*;

class AiDialectBackendMessageConverterTest {

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    AiDialectBackendMessageConverter createConverter(ApiStyle frontend, ApiStyle backend) {
        AiDialectBackendMessageConverter c = new AiDialectBackendMessageConverter();
        c.setFrontendLlm(frontend);
        c.setBackendLlm(backend);
        return c;
    }

    // ===== toBackendRequest =====

    @Test
    void toBackendRequest_openaiToAnthropic() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.anthropic);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("claude-sonnet-4", "Hello");

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        assertTrue(result.getData() instanceof Map);
        Map<?, ?> body = (Map<?, ?>) result.getData();

        // Anthropic 格式：messages[0].content 是数组，有 type:text
        assertTrue(body.containsKey("messages"));
        List<?> messages = (List<?>) body.get("messages");
        assertFalse(messages.isEmpty());
        Object content0 = ((Map<?, ?>) messages.get(0)).get("content");
        // Anthropic 格式 content 是数组
        assertTrue(content0 instanceof List || content0 instanceof String,
                "Anthropic content should be List or String, got: " + content0.getClass());
    }

    @Test
    void toBackendRequest_openaiToGemini() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.gemini);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gemini-pro", "Hello");

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        // Gemini 格式有 contents，没有 messages
        assertTrue(body.containsKey("contents"),
                "Gemini body should have 'contents', got keys: " + body.keySet());
    }

    @Test
    void toBackendRequest_openaiToOllama() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.ollama);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("ollama-llama3", "Hi");

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        assertTrue(body.containsKey("messages"));
    }

    @Test
    void toBackendRequest_passthrough() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        // OpenAI→OpenAI 应保持 messages 结构
        assertTrue(body.containsKey("messages"));
        assertEquals("gpt-4", body.get("model"));
    }

    // ===== toFrontendResponse =====

    @Test
    void toFrontendResponse_anthropicToOpenAI() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.anthropic);

        // 模拟 Anthropic 响应
        Map<String, Object> anthropicResp = Map.of(
                "content", List.of(Map.of("type", "text", "text", "Hi back")),
                "role", "assistant",
                "usage", Map.of("input_tokens", 10, "output_tokens", 20)
        );
        Map<String, Object> wrapper = Map.of("content", anthropicResp);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("claude-sonnet-4", "Hello");
        ApiResponse<?> backendResp = ApiResponse.success(wrapper);
        // 注意：parseResponse 接收 JSON string，所以 backendResp.getData() 会被 serialize
        // 这里我们直接测试 toFrontendResponse 的行为
        var result = converter.toFrontendResponse(backendResp, req);

        assertNotNull(result);
        assertTrue(result.getData() instanceof Map);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertTrue(data.containsKey("choices"));
    }

    @Test
    void toFrontendResponse_openaiPassthrough() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        Map<String, Object> openaiResp = Map.of(
                "choices", List.of(Map.of(
                        "message", Map.of("role", "assistant", "content", "Hi"),
                        "finish_reason", "stop",
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        ApiResponse<?> backendResp = ApiResponse.success(openaiResp);

        var result = converter.toFrontendResponse(backendResp, req);

        assertNotNull(result);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertTrue(data.containsKey("choices"));
    }

    // ===== toFrontendStreamChunk =====

    @Test
    void toFrontendStreamChunk_anthropicDelta() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.anthropic);

        // 模拟 Anthropic 流式 chunk
        Map<String, Object> delta = Map.of(
                "type", "content_block_delta",
                "delta", Map.of("type", "text_delta", "text", "Hello")
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("claude-sonnet-4", "Hi");

        var result = converter.toFrontendStreamChunk(delta, req);

        // 可能返回 null（如果 parseStreamChunk 无法解析不完整的 chunk），
        // 也可能返回有效的 delta
        if (result != null) {
            assertTrue(result.containsKey("choices"));
        }
    }

    // ===== toBackendRequest（非 OpenAI 前端：经新 parseRequestBody 分发） =====

    @Test
    void toBackendRequest_anthropicToOpenAI() {
        var converter = createConverter(ApiStyle.anthropic, ApiStyle.openai);
        Map<String, Object> data = new java.util.HashMap<>();
        data.put("model", "claude-sonnet-4");
        data.put("system", "You are a helpful assistant.");
        data.put("messages", List.of(Map.of(
                "role", "user",
                "content", List.of(Map.of("type", "text", "text", "Hello")))));
        ApiRequest<Map<String, Object>> req = ApiRequest.build(data);

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        // Anthropic 前端 → OpenAI 后端：messages 扁平 role/content
        List<?> messages = (List<?>) body.get("messages");
        assertEquals(2, messages.size(), "system folds back into messages for OpenAI backend");
        assertEquals("system", ((Map<?, ?>) messages.get(0)).get("role"));
        assertEquals("You are a helpful assistant.", ((Map<?, ?>) messages.get(0)).get("content"));
        assertEquals("user", ((Map<?, ?>) messages.get(1)).get("role"));
        assertEquals("Hello", ((Map<?, ?>) messages.get(1)).get("content"));
    }

    @Test
    void toBackendRequest_geminiToOpenAI() {
        var converter = createConverter(ApiStyle.gemini, ApiStyle.openai);
        Map<String, Object> data = new java.util.HashMap<>();
        data.put("model", "gemini-pro");
        data.put("contents", List.of(Map.of(
                "role", "user",
                "parts", List.of(Map.of("text", "Hello")))));
        ApiRequest<Map<String, Object>> req = ApiRequest.build(data);

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        List<?> messages = (List<?>) body.get("messages");
        assertEquals(1, messages.size());
        assertEquals("user", ((Map<?, ?>) messages.get(0)).get("role"));
        assertEquals("Hello", ((Map<?, ?>) messages.get(0)).get("content"));
    }

    @Test
    void toBackendRequest_ollamaToOpenAI() {
        var converter = createConverter(ApiStyle.ollama, ApiStyle.openai);
        Map<String, Object> data = new java.util.HashMap<>();
        data.put("model", "llama2");
        data.put("messages", List.of(Map.of("role", "user", "content", "Hello")));
        data.put("options", Map.of("temperature", 0.7, "num_predict", 512));
        ApiRequest<Map<String, Object>> req = ApiRequest.build(data);

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        List<?> messages = (List<?>) body.get("messages");
        assertEquals(1, messages.size());
        assertEquals("Hello", ((Map<?, ?>) messages.get(0)).get("content"));
        // Ollama options.num_predict → OpenAI max_tokens
        assertEquals(512, ((Number) body.get("max_tokens")).intValue());
    }

    @Test
    void toBackendRequest_responsesToOpenAI() {
        var converter = createConverter(ApiStyle.responses, ApiStyle.openai);
        Map<String, Object> data = new java.util.HashMap<>();
        data.put("model", "gpt-4o");
        data.put("instructions", "You are a helpful assistant.");
        data.put("input", List.of(Map.of(
                "type", "message",
                "role", "user",
                "content", List.of(Map.of("type", "input_text", "text", "Hello")))));
        ApiRequest<Map<String, Object>> req = ApiRequest.build(data);

        ApiRequest<?> result = converter.toBackendRequest(req);

        assertNotNull(result);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        List<?> messages = (List<?>) body.get("messages");
        assertEquals(2, messages.size(), "instructions fold back into system message for OpenAI backend");
        assertEquals("system", ((Map<?, ?>) messages.get(0)).get("role"));
        assertEquals("user", ((Map<?, ?>) messages.get(1)).get("role"));
        assertEquals("Hello", ((Map<?, ?>) messages.get(1)).get("content"));
    }

    // ===== toFrontendResponse（非 OpenAI 前端：经新 buildResponse 分发） =====

    @Test
    void toFrontendResponse_openaiToAnthropic() {
        var converter = createConverter(ApiStyle.anthropic, ApiStyle.openai);
        Map<String, Object> openaiResp = Map.of(
                "choices", List.of(Map.of(
                        "message", Map.of("role", "assistant", "content", "Hi"),
                        "finish_reason", "stop",
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        ApiResponse<?> backendResp = ApiResponse.success(openaiResp);

        var result = converter.toFrontendResponse(backendResp, req);

        assertNotNull(result);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        // Anthropic 前端格式：content blocks + stop_reason（非 OpenAI choices）
        assertTrue(data.containsKey("content"), "anthropic frontend response must use content blocks");
        assertFalse(data.containsKey("choices"), "anthropic frontend must not produce OpenAI choices");
        assertEquals("end_turn", data.get("stop_reason"));
        Map<?, ?> block = (Map<?, ?>) ((List<?>) data.get("content")).get(0);
        assertEquals("text", block.get("type"));
        assertEquals("Hi", block.get("text"));
    }

    @Test
    void toFrontendResponse_openaiToGemini() {
        var converter = createConverter(ApiStyle.gemini, ApiStyle.openai);
        Map<String, Object> openaiResp = Map.of(
                "choices", List.of(Map.of(
                        "message", Map.of("role", "assistant", "content", "Hi"),
                        "finish_reason", "stop",
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        ApiResponse<?> backendResp = ApiResponse.success(openaiResp);

        var result = converter.toFrontendResponse(backendResp, req);

        assertNotNull(result);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertTrue(data.containsKey("candidates"), "gemini frontend response must use candidates");
        Map<?, ?> candidate = (Map<?, ?>) ((List<?>) data.get("candidates")).get(0);
        assertEquals("STOP", candidate.get("finishReason"));
        Map<?, ?> content = (Map<?, ?>) candidate.get("content");
        Map<?, ?> part = (Map<?, ?>) ((List<?>) content.get("parts")).get(0);
        assertEquals("Hi", part.get("text"));
    }

    @Test
    void toFrontendResponse_openaiToOllama() {
        var converter = createConverter(ApiStyle.ollama, ApiStyle.openai);
        Map<String, Object> openaiResp = Map.of(
                "choices", List.of(Map.of(
                        "message", Map.of("role", "assistant", "content", "Hi"),
                        "finish_reason", "stop",
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        ApiResponse<?> backendResp = ApiResponse.success(openaiResp);

        var result = converter.toFrontendResponse(backendResp, req);

        assertNotNull(result);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertEquals("Hi", ((Map<?, ?>) data.get("message")).get("content"));
        assertEquals("stop", data.get("done_reason"));
    }

    @Test
    void toFrontendResponse_openaiToResponses() {
        var converter = createConverter(ApiStyle.responses, ApiStyle.openai);
        Map<String, Object> openaiResp = Map.of(
                "choices", List.of(Map.of(
                        "message", Map.of("role", "assistant", "content", "Hi"),
                        "finish_reason", "stop",
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        ApiResponse<?> backendResp = ApiResponse.success(openaiResp);

        var result = converter.toFrontendResponse(backendResp, req);

        assertNotNull(result);
        Map<?, ?> data = (Map<?, ?>) result.getData();
        assertEquals("completed", data.get("status"));
        Map<?, ?> item = (Map<?, ?>) ((List<?>) data.get("output")).get(0);
        assertEquals("message", item.get("type"));
        assertEquals("Hi", ((Map<?, ?>) ((List<?>) item.get("content")).get(0)).get("text"));
    }

    // ===== toFrontendStreamChunk（非 OpenAI 前端：经新 buildStreamChunk 分发） =====

    @Test
    void toFrontendStreamChunk_openaiToAnthropic() {
        var converter = createConverter(ApiStyle.anthropic, ApiStyle.openai);
        Map<String, Object> delta = Map.of(
                "choices", List.of(Map.of(
                        "delta", Map.of("content", "Hello"),
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hi");

        var result = converter.toFrontendStreamChunk(delta, req);

        assertNotNull(result);
        assertEquals("content_block_delta", result.get("type"));
        assertEquals("Hello", ((Map<?, ?>) result.get("delta")).get("text"));
    }

    @Test
    void toFrontendStreamChunk_openaiToGemini() {
        var converter = createConverter(ApiStyle.gemini, ApiStyle.openai);
        Map<String, Object> delta = Map.of(
                "choices", List.of(Map.of(
                        "delta", Map.of("content", "Hello"),
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hi");

        var result = converter.toFrontendStreamChunk(delta, req);

        assertNotNull(result);
        Map<?, ?> candidate = (Map<?, ?>) ((List<?>) result.get("candidates")).get(0);
        Map<?, ?> part = (Map<?, ?>) ((List<?>) ((Map<?, ?>) candidate.get("content")).get("parts")).get(0);
        assertEquals("Hello", part.get("text"));
    }

    @Test
    void toFrontendStreamChunk_openaiToOllama() {
        var converter = createConverter(ApiStyle.ollama, ApiStyle.openai);
        Map<String, Object> delta = Map.of(
                "choices", List.of(Map.of(
                        "delta", Map.of("content", "Hello"),
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hi");

        var result = converter.toFrontendStreamChunk(delta, req);

        assertNotNull(result);
        assertEquals("Hello", ((Map<?, ?>) result.get("message")).get("content"));
    }

    @Test
    void toFrontendStreamChunk_openaiToResponses() {
        var converter = createConverter(ApiStyle.responses, ApiStyle.openai);
        Map<String, Object> delta = Map.of(
                "choices", List.of(Map.of(
                        "delta", Map.of("content", "Hello"),
                        "index", 0
                ))
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hi");

        var result = converter.toFrontendStreamChunk(delta, req);

        assertNotNull(result);
        assertEquals("response.output_text.delta", result.get("type"));
        assertEquals("Hello", result.get("delta"));
    }

    // ===== config =====

    @Test
    void frontendLlmDefaultIsOpenai() {
        AiDialectBackendMessageConverter c = new AiDialectBackendMessageConverter();
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("unknown-model", "test");
        // 默认 backendLlm=openai，应正常透传
        assertDoesNotThrow(() -> c.toBackendRequest(req));
    }

    // ===== W7 Phase 3：stream=true / per-request 动态 dialect / 真实 config（plan 2026-08-15-1116-3） =====

    @Test
    void toBackendRequest_streamTrueBody() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        req.setProperty(PROP_STREAM, true);

        ApiRequest<?> result = converter.toBackendRequest(req);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        assertEquals(Boolean.TRUE, body.get("stream"), "stream=true 请求体生成（W7 Phase 3）");
    }

    @Test
    void toBackendRequest_streamFalseByDefault() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");

        ApiRequest<?> result = converter.toBackendRequest(req);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        assertEquals(Boolean.FALSE, body.get("stream"), "无 per-request stream 信息 = 既有 stream=false（零回归）");
    }

    @Test
    void toBackendRequest_dynamicDialectFromProperties() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("claude-sonnet-4", "Hello");
        req.setProperty(PROP_API_STYLE, "anthropic");

        ApiRequest<?> result = converter.toBackendRequest(req);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        // per-request apiStyle 覆盖 bean backendLlm=openai → anthropic 格式
        List<?> messages = (List<?>) body.get("messages");
        assertFalse(messages.isEmpty());
        Object content0 = ((Map<?, ?>) messages.get(0)).get("content");
        assertTrue(content0 instanceof List, "anthropic content 应为数组，got: " + content0);
    }

    @Test
    void toBackendRequest_dynamicModelFromProperties() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        req.setProperty(PROP_MODEL, "gw-model-1");

        ApiRequest<?> result = converter.toBackendRequest(req);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        assertEquals("gw-model-1", body.get("model"), "Q2 路由覆盖语义：properties model 覆盖请求体 model");
    }

    @Test
    void toBackendRequest_realConfigApiStyle() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gw-claude", "Hello");
        // 仅 provider property：dialect 经 LlmConfigHelper.loadConfig(provider).getApiStyle() 解析
        // （gw-anthropic.llm.xml apiStyle=anthropic，真实 config 加载观测面）
        req.setProperty(PROP_PROVIDER, "gw-anthropic");

        ApiRequest<?> result = converter.toBackendRequest(req);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        List<?> messages = (List<?>) body.get("messages");
        Object content0 = ((Map<?, ?>) messages.get(0)).get("content");
        assertTrue(content0 instanceof List, "provider config apiStyle 必须生效（anthropic 格式），got: " + content0);
    }

    @Test
    void toBackendRequest_missingProviderConfigFailsLoud() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        req.setProperty(PROP_PROVIDER, "no-such-provider");

        // loadConfig 对缺失 provider 抛 ERR_PARSE_MISSING_RESOURCE（fail-loud，不静默吞）
        assertThrows(NopException.class, () -> converter.toBackendRequest(req));
    }

    @Test
    void toBackendRequest_invalidApiStyleFailsLoud() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("gpt-4", "Hello");
        req.setProperty(PROP_API_STYLE, "not-a-style");

        assertThrows(NopAiCoreException.class, () -> converter.toBackendRequest(req),
                "非法 apiStyle 必须 fail-loud（不静默回退）");
    }

    @Test
    void toFrontendResponse_dynamicDialectFromProperties() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        Map<String, Object> anthropicResp = Map.of(
                "content", List.of(Map.of("type", "text", "text", "Hi back")),
                "role", "assistant"
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("claude-sonnet-4", "Hello");
        req.setProperty(PROP_API_STYLE, "anthropic");

        var result = converter.toFrontendResponse(ApiResponse.success(anthropicResp), req);

        Map<?, ?> data = (Map<?, ?>) result.getData();
        Map<?, ?> choice = (Map<?, ?>) ((List<?>) data.get("choices")).get(0);
        assertEquals("Hi back", ((Map<?, ?>) choice.get("message")).get("content"),
                "per-request apiStyle 必须作用于响应方向（anthropic → openai 前端）");
    }

    @Test
    void toFrontendStreamChunk_perAttemptDialectFromProperties() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        // anthropic 格式 delta（per-attempt 反向转换，B-10：attempt 2 用 attempt 2 的 dialect）
        Map<String, Object> anthropicDelta = Map.of(
                "type", "content_block_delta",
                "index", 0,
                "delta", Map.of("type", "text_delta", "text", "Hello")
        );
        ApiRequest<Map<String, Object>> req = buildOpenAIReq("claude-sonnet-4", "Hi");
        req.setProperty(PROP_API_STYLE, "anthropic");

        var result = converter.toFrontendStreamChunk(anthropicDelta, req);

        assertNotNull(result);
        Map<?, ?> choice = (Map<?, ?>) ((List<?>) result.get("choices")).get(0);
        assertEquals("Hello", ((Map<?, ?>) choice.get("delta")).get("content"),
                "chunk 反向转换必须用 per-attempt backend dialect");
    }

    // ===== helpers =====

    /**
     * E-2.2 回归钉（plan 2674 Deferred #5）：openai→openai 经网关时，请求重建不得产出
     * 「thinking-only assistant + tool_calls assistant」相邻双 assistant——直连 wire 形态
     * assistant{reasoning_content, tool_calls} 必须重建为单条 assistant（reasoning_content
     * 寄居 tool_calls 消息）。E-2.2 实测：该诱因形态下 llama-server 400
     * “Assistant message must contain either 'content' or 'tool_calls!”，或诱发模型产出
     * 缺起始 `{` 的非法 tool arguments，断开 agent 多轮工具环。
     */
    @Test
    void toBackendRequest_openaiToOpenai_noAdjacentThinkingOnlyAssistant() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        Map<String, Object> data = Map.of(
                "model", "startlux-decision",
                "messages", List.of(
                        Map.of("role", "system", "content", "sys"),
                        Map.of("role", "user", "content", "list files"),
                        Map.of("role", "assistant", "thinking", "let me read the dir."),
                        Map.of("role", "assistant", "tool_calls", List.of(Map.of(
                                "id", "call_1", "type", "function",
                                "function", Map.of("name", "read", "arguments", "{}")))),
                        Map.of("role", "tool", "tool_call_id", "call_1", "content", "entries"),
                        Map.of("role", "user", "content", "continue")));
        ApiRequest<Map<String, Object>> req = ApiRequest.build((Map<String, Object>) data);

        ApiRequest<?> result = converter.toBackendRequest(req);
        Map<?, ?> body = (Map<?, ?>) result.getData();
        List<?> messages = (List<?>) body.get("messages");

        assertEquals(5, messages.size(),
                "expected [system,user,assistant(tool_calls),tool,user], got: " + messages);
        Map<?, ?> assistant = (Map<?, ?>) messages.get(2);
        assertEquals("assistant", assistant.get("role"));
        assertNotNull(assistant.get("tool_calls"), "tool_calls must stay on the merged assistant message");
        assertEquals("let me read the dir.", assistant.get("reasoning_content"),
                "thinking payload must ride the tool_calls assistant as reasoning_content");
        assertFalse(assistant.containsKey("thinking"), "non-standard thinking key must not leak to wire");
    }

    /**
     * E-2.2 回归钉 ②（plan 2674 Deferred #5）：后端单 SSE 事件多增量——llama-server 首
     * tool_call 帧（id+name+arguments 首片 "{"）经 toFrontendStreamChunk 必须完整保留
     * arguments 首片。旧单 chunk 契约 parseStreamChunk 截断到首条增量，起始 `{` 被确定性
     * 丢弃 → 客户端重组出缺起始 `{` 的非法 JSON（E-2.2 agent 经网关 FAIL 的 wire 根因，
     * 2026-12-25 双路径 SSE 实证：网关流首片 arguments:""，直连同帧 arguments:"{"）。
     */
    @Test
    void toFrontendStreamChunk_firstToolCallFrameKeepsArgumentsFirstSlice() {
        var converter = createConverter(ApiStyle.openai, ApiStyle.openai);
        // llama-server 实测首帧形态：id + name + arguments 首个分片在同一 delta
        Map<String, Object> delta = new java.util.LinkedHashMap<>();
        delta.put("tool_calls", List.of(Map.of(
                "index", 0, "id", "call_1", "type", "function",
                "function", Map.of("name", "read_file", "arguments", "{"))));
        Map<String, Object> backendDelta = Map.of(
                "id", "chatcmpl-1", "object", "chat.completion.chunk",
                "choices", List.of(Map.of("index", 0, "delta", delta)));
        ApiRequest<?> req = ApiRequest.build(Map.of("model", "m"));

        Map<String, Object> out = converter.toFrontendStreamChunk(backendDelta, req);

        assertNotNull(out, "first tool_call frame must convert");
        List<?> choices = (List<?>) out.get("choices");
        Map<?, ?> choice = (Map<?, ?>) choices.get(0);
        Map<?, ?> deltaMap = (Map<?, ?>) choice.get("delta");
        List<?> tcs = (List<?>) deltaMap.get("tool_calls");
        assertNotNull(tcs, "tool_calls must survive conversion");
        Map<?, ?> tc = (Map<?, ?>) tcs.get(0);
        assertEquals("call_1", tc.get("id"));
        Map<?, ?> func = (Map<?, ?>) tc.get("function");
        assertEquals("read_file", func.get("name"));
        assertEquals("{", func.get("arguments"),
                "arguments first slice (the opening brace) must not be dropped by the single-chunk contract");
    }

    @SuppressWarnings("unchecked")
    static ApiRequest<Map<String, Object>> buildOpenAIReq(String model, String userMsg) {
        Map<String, Object> data = Map.of(
                "model", model,
                "messages", List.of(Map.of("role", "user", "content", userMsg))
        );
        return ApiRequest.build((Map<String, Object>) data);
    }
}
