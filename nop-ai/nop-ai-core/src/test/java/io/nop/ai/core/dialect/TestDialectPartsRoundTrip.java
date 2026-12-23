package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.messages.ChatAssistantMessage;
import io.nop.ai.api.chat.messages.ChatMessage;
import io.nop.ai.api.chat.messages.ChatReasoningMessage;
import io.nop.ai.api.chat.messages.ChatSystemMessage;
import io.nop.ai.api.chat.messages.ChatToolCallMessage;
import io.nop.ai.api.chat.messages.ChatToolResponseMessage;
import io.nop.ai.api.chat.messages.ChatUsage;
import io.nop.ai.api.chat.messages.ChatUserMessage;
import io.nop.ai.api.chat.messages.ContentPart;
import io.nop.ai.api.chat.stream.ChatStreamChunk;
import io.nop.ai.api.chat.stream.StreamItemPhase;
import io.nop.ai.api.chat.stream.StreamItemType;
import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.core.model.LlmModel;
import io.nop.api.core.json.JSON;
import io.nop.autotest.junit.JunitBaseTestCase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2670 WI2 Phase A — 合成 fixture 回归集：普通问答 / tool_calls 多轮 / reasoning /
 * 图片输入 × {openai, anthropic} × {非流式, 流式}。语义 diff 为零（结构化字段基准，D2），
 * 字段序/未知字段透传差异白名单化（不进入比较面）。流式累积器输出与一次性响应语义等价比对。
 * <p>
 * 有损点裁定（继承 TestDialectBidirectionalConversion）：流式 finish 样本取归一化往返稳定值
 * "stop"（"tool_calls" 在 anthropic 侧 reverse(normalize) 不稳定，落档为白名单差异）。
 */
public class TestDialectPartsRoundTrip extends JunitBaseTestCase {

    private LlmModel newConfig(ApiStyle style) {
        LlmModel config = new LlmModel();
        config.setApiStyle(style);
        return config;
    }

    // ==================== 合成 fixture 场景（canonical 输入） ====================

    private List<ChatMessage> scenarioPlainQA() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatSystemMessage("You are helpful."));
        messages.add(new ChatUserMessage("hello"));
        return messages;
    }

    private List<ChatMessage> scenarioToolCallsMultiTurn() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("city", "Beijing");
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatUserMessage("weather?"));
        messages.add(new ChatToolCallMessage("call-1", "get_weather", args));
        messages.add(new ChatToolResponseMessage("call-1", "get_weather", "sunny"));
        messages.add(new ChatAssistantMessage("It is sunny."));
        return messages;
    }

    private List<ChatMessage> scenarioReasoning() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatUserMessage("q"));
        messages.add(new ChatReasoningMessage("think step by step"));
        messages.add(new ChatAssistantMessage("answer"));
        return messages;
    }

    private List<ChatMessage> scenarioImageInput() {
        List<ChatMessage> messages = new ArrayList<>();
        ChatUserMessage user = new ChatUserMessage();
        user.addPart(ContentPart.textOf("look at this"));
        user.addPart(ContentPart.imageOfUrl("https://example.com/img.png", null));
        messages.add(user);
        return messages;
    }

    private Map<String, Supplier<List<ChatMessage>>> scenarios() {
        Map<String, Supplier<List<ChatMessage>>> scenarios = new LinkedHashMap<>();
        scenarios.put("plainQA", this::scenarioPlainQA);
        scenarios.put("toolCallsMultiTurn", this::scenarioToolCallsMultiTurn);
        scenarios.put("reasoning", this::scenarioReasoning);
        scenarios.put("imageInput", this::scenarioImageInput);
        return scenarios;
    }

    private ChatRequest requestOf(List<ChatMessage> messages) {
        return new ChatRequest(messages);
    }

    // ==================== 非流式请求 round-trip：scenario × dialect ====================

    @Test
    public void testRequestRoundTrip_openai_allScenarios() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = newConfig(ApiStyle.openai);
        scenarios().forEach((name, supplier) ->
                DialectRoundTripSupport.assertRequestRoundTrip(dialect, config,
                        requestOf(supplier.get()), "gpt-4"));
    }

    @Test
    public void testRequestRoundTrip_anthropic_allScenarios() {
        AnthropicDialect dialect = new AnthropicDialect();
        LlmModel config = newConfig(ApiStyle.anthropic);
        scenarios().forEach((name, supplier) ->
                DialectRoundTripSupport.assertRequestRoundTrip(dialect, config,
                        requestOf(supplier.get()), "claude-3-5-sonnet-20241022"));
    }

    // ==================== 非流式响应 round-trip（parts 编码回填结构化字段） ====================

    private ChatResponse responseOf(List<ChatMessage> messages) {
        ChatResponse response = new ChatResponse();
        response.setId("resp-1");
        response.setModel("m-1");
        response.setMessages(messages);
        response.setFinishReason("stop");
        ChatUsage usage = new ChatUsage();
        usage.setPromptTokens(10);
        usage.setCompletionTokens(5);
        usage.setTotalTokens(15);
        response.setUsage(usage);
        return response;
    }

    private List<ChatMessage> responseMessagesTextOnly() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatAssistantMessage("the answer"));
        return messages;
    }

    private List<ChatMessage> responseMessagesToolAndReasoning() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("q", "1");
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatReasoningMessage("thinking"));
        messages.add(new ChatAssistantMessage("calling tool"));
        messages.add(new ChatToolCallMessage("call-2", "search", args));
        return messages;
    }

    @Test
    public void testResponseRoundTrip_openai() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = newConfig(ApiStyle.openai);
        DialectRoundTripSupport.assertResponseRoundTrip(dialect, config,
                responseOf(responseMessagesTextOnly()));
        DialectRoundTripSupport.assertResponseRoundTrip(dialect, config,
                responseOf(responseMessagesToolAndReasoning()));
    }

    @Test
    public void testResponseRoundTrip_anthropic() {
        AnthropicDialect dialect = new AnthropicDialect();
        LlmModel config = newConfig(ApiStyle.anthropic);
        DialectRoundTripSupport.assertResponseRoundTrip(dialect, config,
                responseOf(responseMessagesTextOnly()));
        DialectRoundTripSupport.assertResponseRoundTrip(dialect, config,
                responseOf(responseMessagesToolAndReasoning()));
    }

    // ==================== 流式：canonical chunks → wire → chunks → 累积器 ====================

    private List<ChatStreamChunk> streamChunksFor(String scenario) {
        List<ChatStreamChunk> chunks = new ArrayList<>();
        if ("plainQA".equals(scenario) || "imageInput".equals(scenario)) {
            chunks.add(textChunk(StreamItemPhase.ADDED, "Hel", 0));
            chunks.add(textChunk(StreamItemPhase.DELTA, "lo", 0));
        } else if ("reasoning".equals(scenario)) {
            chunks.add(reasoningChunk(StreamItemPhase.ADDED, "th", 0));
            chunks.add(reasoningChunk(StreamItemPhase.DELTA, "ink", 0));
            chunks.add(textChunk(StreamItemPhase.ADDED, "an", 0));
            chunks.add(textChunk(StreamItemPhase.DELTA, "swer", 0));
        } else {
            // toolCallsMultiTurn：tool 参数分片（跨 chunk 累积重组）
            chunks.add(toolAddedChunk(0, "call-1", "get_weather"));
            chunks.add(toolArgsChunk(0, "{\"city\":"));
            chunks.add(toolArgsChunk(0, "\"Beijing\"}"));
        }
        ChatStreamChunk done = new ChatStreamChunk();
        done.setPhase(StreamItemPhase.DONE);
        done.setFinishReason("stop");
        ChatUsage usage = new ChatUsage();
        usage.setPromptTokens(10);
        usage.setCompletionTokens(5);
        usage.setTotalTokens(15);
        done.setUsage(usage);
        chunks.add(done);
        return chunks;
    }

    private ChatStreamChunk textChunk(StreamItemPhase phase, String delta, int index) {
        ChatStreamChunk chunk = new ChatStreamChunk();
        chunk.setItemType(StreamItemType.text);
        chunk.setPhase(phase);
        chunk.setDelta(delta);
        chunk.setItemIndex(index);
        return chunk;
    }

    private ChatStreamChunk reasoningChunk(StreamItemPhase phase, String delta, int index) {
        ChatStreamChunk chunk = textChunk(phase, delta, index);
        chunk.setItemType(StreamItemType.reasoning);
        return chunk;
    }

    private ChatStreamChunk toolAddedChunk(int index, String callId, String name) {
        ChatStreamChunk chunk = new ChatStreamChunk();
        chunk.setItemType(StreamItemType.tool_call);
        chunk.setPhase(StreamItemPhase.ADDED);
        chunk.setItemIndex(index);
        chunk.setCallId(callId);
        chunk.setDelta(name);
        return chunk;
    }

    private ChatStreamChunk toolArgsChunk(int index, String argsFragment) {
        ChatStreamChunk chunk = new ChatStreamChunk();
        chunk.setItemType(StreamItemType.tool_call);
        chunk.setPhase(StreamItemPhase.DELTA);
        chunk.setItemIndex(index);
        chunk.setDelta(argsFragment);
        return chunk;
    }

    private List<ChatMessage> expectedStreamMessages(String scenario) {
        List<ChatMessage> messages = new ArrayList<>();
        if ("plainQA".equals(scenario) || "imageInput".equals(scenario)) {
            messages.add(new ChatAssistantMessage("Hello"));
        } else if ("reasoning".equals(scenario)) {
            messages.add(new ChatReasoningMessage("think"));
            messages.add(new ChatAssistantMessage("answer"));
        } else {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("city", "Beijing");
            messages.add(new ChatToolCallMessage("call-1", "get_weather", args));
        }
        return messages;
    }

    private void assertStreamScenario(ILlmDialect dialect, String scenario) {
        List<ChatStreamChunk> parsed = DialectRoundTripSupport.streamRoundTrip(dialect,
                streamChunksFor(scenario));
        DialectRoundTripSupport.StreamAccumulator acc = DialectRoundTripSupport.accumulateStream(parsed);

        DialectRoundTripSupport.assertMessagesSemanticallyEqual(expectedStreamMessages(scenario),
                acc.toMessages());
        assertEquals("stop", acc.getFinishReason(), scenario + " finish normalization");
        assertNotNull(acc.getUsage(), scenario + " stream usage must survive the wire round trip");
        assertEquals(10, acc.getUsage().getPromptTokens());
        assertEquals(5, acc.getUsage().getCompletionTokens());
    }

    @Test
    public void testStreamRoundTrip_openai_allScenarios() {
        OpenAiDialect dialect = new OpenAiDialect();
        scenarios().keySet().forEach(scenario -> assertStreamScenario(dialect, scenario));
    }

    @Test
    public void testStreamRoundTrip_anthropic_allScenarios() {
        AnthropicDialect dialect = new AnthropicDialect();
        scenarios().keySet().forEach(scenario -> assertStreamScenario(dialect, scenario));
    }

    /**
     * 流式与非流式语义等价：同一 scenario 的流式累积器输出与一次性 parseResponse 输出一致。
     */
    @Test
    public void testStreamEquivalenceWithNonStreamingResponse() {
        for (ILlmDialect dialect : new ILlmDialect[]{new OpenAiDialect(), new AnthropicDialect()}) {
            for (String scenario : scenarios().keySet()) {
                List<ChatStreamChunk> parsed = DialectRoundTripSupport.streamRoundTrip(dialect,
                        streamChunksFor(scenario));
                List<ChatMessage> streamed =
                        DialectRoundTripSupport.accumulateStream(parsed).toMessages();

                ChatResponse wire = new ChatResponse();
                wire.setMessages(expectedStreamMessages(scenario));
                Map<String, Object> built = dialect.buildResponse(wire);
                ChatResponse oneShot = dialect.parseResponse(JSON.stringify(built), newConfig(
                        dialect.getName().equals("openai") ? ApiStyle.openai : ApiStyle.anthropic));
                List<ChatMessage> nonStreamed = oneShot.getMessages();

                // 流式累积器不产出空 assistant 消息，一次性响应始终产出（结构差异白名单化：
                // 仅比较非空文本/结构化条目）
                DialectRoundTripSupport.assertMessagesSemanticallyEqual(
                        stripEmptyAssistant(nonStreamed), stripEmptyAssistant(streamed));
            }
        }
    }

    private List<ChatMessage> stripEmptyAssistant(List<ChatMessage> messages) {
        List<ChatMessage> result = new ArrayList<>();
        for (ChatMessage m : messages) {
            if (m instanceof ChatAssistantMessage
                    && (m.getContent() == null || m.getContent().isEmpty())) {
                continue;
            }
            result.add(m);
        }
        return result;
    }

    // ==================== 端到端验证（Minimum Rules #22）+ 接线验证（#23） ====================

    /**
     * 从 ChatRequest（parts 消息 + tools）入口 → buildBody 产 wire JSON（断言 parts 编码
     * 真实出现在 wire body 上）→ parseRequestBody 回 canonical → buildResponse 产 wire →
     * parseResponse 回 canonical，全链路语义等价（openai 与 anthropic 各一条）。
     */
    @Test
    public void testEndToEndPartsChain_openai() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = newConfig(ApiStyle.openai);

        ChatRequest request = requestOf(scenarioImageInput());
        Map<String, Object> body = dialect.buildBody(request, config, null, "gpt-4", false);
        String wireJson = JSON.stringify(body);
        // 接线验证：parts 编码输出真实出现在 wire body（非仅类型存在）
        assertTrue(wireJson.contains("image_url"), "openai wire body must carry image_url parts");
        assertTrue(wireJson.contains("https://example.com/img.png"));

        ChatRequest parsedRequest = dialect.parseRequestBody(body);
        ChatUserMessage parsedUser = (ChatUserMessage) parsedRequest.getMessages().get(0);
        assertNotNull(parsedUser.getParts(), "parts decode must backfill stored user parts");
        assertEquals(2, parsedUser.getParts().size());
        assertEquals(ContentPart.TYPE_IMAGE, parsedUser.getParts().get(1).getType());

        ChatResponse response = responseOf(responseMessagesTextOnly());
        Map<String, Object> responseWire = dialect.buildResponse(response);
        ChatResponse parsed = dialect.parseResponse(JSON.stringify(responseWire), config);
        DialectRoundTripSupport.assertMessagesSemanticallyEqual(response.getMessages(),
                parsed.getMessages());
    }

    @Test
    public void testEndToEndPartsChain_anthropic() {
        AnthropicDialect dialect = new AnthropicDialect();
        LlmModel config = newConfig(ApiStyle.anthropic);

        ChatRequest request = requestOf(scenarioImageInput());
        Map<String, Object> body = dialect.buildBody(request, config, null,
                "claude-3-5-sonnet-20241022", false);
        String wireJson = JSON.stringify(body);
        // 接线验证：image source block 真实出现在 wire body（非仅类型存在）
        assertTrue(wireJson.contains("\"source\""), "anthropic wire body must carry image source blocks");
        assertTrue(wireJson.contains("https://example.com/img.png"));

        ChatRequest parsedRequest = dialect.parseRequestBody(body);
        ChatUserMessage parsedUser = (ChatUserMessage) parsedRequest.getMessages().get(0);
        assertNotNull(parsedUser.getParts(), "parts decode must backfill stored user parts");
        assertEquals(2, parsedUser.getParts().size());
        assertEquals(ContentPart.TYPE_IMAGE, parsedUser.getParts().get(1).getType());

        ChatResponse response = responseOf(responseMessagesTextOnly());
        Map<String, Object> responseWire = dialect.buildResponse(response);
        ChatResponse parsed = dialect.parseResponse(JSON.stringify(responseWire), config);
        DialectRoundTripSupport.assertMessagesSemanticallyEqual(response.getMessages(),
                parsed.getMessages());
    }
}
