package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.messages.ChatAssistantMessage;
import io.nop.ai.api.chat.messages.ChatMessage;
import io.nop.ai.api.chat.messages.ChatReasoningMessage;
import io.nop.ai.api.chat.messages.ChatSystemMessage;
import io.nop.ai.api.chat.messages.ChatToolCallMessage;
import io.nop.ai.api.chat.messages.ChatToolResponseMessage;
import io.nop.ai.api.chat.messages.ChatUserMessage;
import io.nop.ai.api.chat.stream.StreamItemPhase;
import io.nop.ai.api.chat.stream.StreamItemType;
import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.core.model.LlmModel;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenAI 方言测试
 */
public class TestOpenAiDialect extends JunitBaseTestCase {

    @Test
    public void testSystemMessageIncluded() {
        OpenAiDialect dialect = new OpenAiDialect();

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatSystemMessage("You are a helpful assistant."));
        messages.add(new ChatUserMessage("Hello!"));

        ChatRequest request = new ChatRequest();
        request.setMessages(messages);
        request.setOptions(new ChatOptions());

        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        Map<String, Object> body = dialect.buildBody(request, config, null, "gpt-4", false);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messageList = (List<Map<String, Object>>) body.get("messages");

        // 验证 system 消息被包含在 messages 中
        assertNotNull(messageList);
        assertEquals(2, messageList.size(), "Should have 2 messages (system + user)");

        Map<String, Object> firstMsg = messageList.get(0);
        assertEquals("system", firstMsg.get("role"), "First message should be system");
        assertEquals("You are a helpful assistant.", firstMsg.get("content"));

        Map<String, Object> secondMsg = messageList.get(1);
        assertEquals("user", secondMsg.get("role"), "Second message should be user");
        assertEquals("Hello!", secondMsg.get("content"));
    }

    @Test
    public void testBuildBodyWithTools() {
        OpenAiDialect dialect = new OpenAiDialect();

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatUserMessage("What is the weather?"));

        ChatOptions options = new ChatOptions();
        options.setTemperature(0.7f);
        options.setMaxTokens(1000);

        ChatRequest request = new ChatRequest();
        request.setMessages(messages);
        request.setOptions(options);

        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        Map<String, Object> body = dialect.buildBody(request, config, null, "gpt-4", true);

        assertEquals("gpt-4", body.get("model"));
        assertEquals(true, body.get("stream"));
        assertEquals(0.7, ((Float) body.get("temperature")).doubleValue(), 0.001);
        assertEquals(1000, body.get("max_tokens"));
        assertNotNull(body.get("messages"));
    }

    @Test
    public void testParseResponse() {
        OpenAiDialect dialect = new OpenAiDialect();

        String responseJson = "{\"id\":\"chatcmpl-123\",\"model\":\"gpt-4\"," +
                "\"choices\":[{\"message\":{\"content\":\"Hello! How can I help you?\"}," +
                "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10," +
                "\"completion_tokens\":20,\"total_tokens\":30}}";

        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        var response = dialect.parseResponse(responseJson, config);

        assertEquals("chatcmpl-123", response.getId());
        assertEquals("gpt-4", response.getModel());
        assertEquals("Hello! How can I help you?", response.outputText());
        assertEquals("stop", response.getFinishReason());

        assertNotNull(response.getUsage());
        assertEquals(10, response.getUsage().getPromptTokens().intValue());
        assertEquals(20, response.getUsage().getCompletionTokens().intValue());
        assertEquals(30, response.getUsage().getTotalTokens().intValue());

        // Plan 329：单一拆分模型——messages 序列就绪（无 reasoning 时仅含 assistant 文本）。
        assertNotNull(response.getMessages(), "parseResponse must populate messages");
        assertEquals(1, response.getMessages().size());
        assertTrue(response.getMessages().get(0) instanceof ChatAssistantMessage,
                "messages must contain the assistant text message");
        assertEquals("Hello! How can I help you?", response.getMessages().get(0).getContent());
    }

    @Test
    public void testParseResponseProducesMessagesWithReasoning() {
        OpenAiDialect dialect = new OpenAiDialect();

        String responseJson = "{\"id\":\"chatcmpl-1\",\"model\":\"deepseek-r1\"," +
                "\"choices\":[{\"message\":{\"content\":\"answer\",\"reasoning_content\":\"let me think\"}," +
                "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2}}";

        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        ChatResponse response = dialect.parseResponse(responseJson, config);

        // Plan 329：assistant 文本与推理由独立消息承载
        assertEquals("answer", response.outputText());

        ChatReasoningMessage reasoningMsg = response.getMessages().stream()
                .filter(m -> m instanceof ChatReasoningMessage)
                .map(m -> (ChatReasoningMessage) m)
                .findFirst().orElse(null);
        assertNotNull(reasoningMsg, "reasoning_content must produce a ChatReasoningMessage");
        assertEquals("let me think", reasoningMsg.getSummary());

        // 新 messages：reasoning → assistant text
        assertNotNull(response.getMessages());
        assertEquals(2, response.getMessages().size());
        assertTrue(response.getMessages().get(0) instanceof ChatReasoningMessage);
        assertEquals("let me think", response.getMessages().get(0).getContent());
        assertTrue(response.getMessages().get(1) instanceof ChatAssistantMessage);
        assertEquals("answer", response.getMessages().get(1).getContent());
    }

    @Test
    public void testParseStreamChunk() {
        OpenAiDialect dialect = new OpenAiDialect();

        String chunkJson = "{\"id\":\"chatcmpl-123\",\"choices\":[{\"delta\":" +
                "{\"content\":\"Hello\"},\"finish_reason\":null}]}";

        var chunk = dialect.parseStreamChunk(chunkJson);

        assertNotNull(chunk);
        assertEquals("chatcmpl-123", chunk.getId());
        assertEquals(StreamItemType.text, chunk.getItemType());
        assertEquals("Hello", chunk.getDelta());
        assertNull(chunk.getFinishReason());
    }

    @Test
    public void testParseStreamChunkWithThinking() {
        OpenAiDialect dialect = new OpenAiDialect();

        String chunkJson = "{\"id\":\"chatcmpl-123\",\"choices\":[{\"delta\":" +
                "{\"reasoning_content\":\"Let me think about this...\",\"content\":\"\"}," +
                "\"finish_reason\":null}]}";

        var chunk = dialect.parseStreamChunk(chunkJson);

        assertNotNull(chunk);
        assertEquals(StreamItemType.reasoning, chunk.getItemType());
        assertEquals("Let me think about this...", chunk.getDelta());
    }

    @Test
    public void testParseStreamChunkToolCallsAdded() {
        // Plan 328 Phase 2：补齐 OpenAI 流式 tool_calls 解析缺口。
        // 首个 delta（per index）：index + id + function.name → ADDED
        OpenAiDialect dialect = new OpenAiDialect();

        String chunkJson = "{\"id\":\"chatcmpl-1\",\"choices\":[{\"delta\":{" +
                "\"tool_calls\":[{\"index\":0,\"id\":\"call_abc\",\"type\":\"function\"," +
                "\"function\":{\"name\":\"get_weather\",\"arguments\":\"\"}}]}," +
                "\"finish_reason\":null}]}";

        var chunk = dialect.parseStreamChunk(chunkJson);

        assertNotNull(chunk);
        assertEquals(StreamItemType.tool_call, chunk.getItemType());
        assertEquals(0, chunk.getItemIndex());
        assertEquals("call_abc", chunk.getCallId());
        assertEquals(StreamItemPhase.ADDED, chunk.getPhase());
        assertEquals("get_weather", chunk.getDelta(), "ADDED delta carries the function name");
    }

    @Test
    public void testParseStreamChunkToolCallsDelta() {
        // 后续 delta（per index）：仅 arguments 片段 → DELTA
        OpenAiDialect dialect = new OpenAiDialect();

        String chunkJson = "{\"id\":\"chatcmpl-1\",\"choices\":[{\"delta\":{" +
                "\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"loc\"}}]}," +
                "\"finish_reason\":null}]}";

        var chunk = dialect.parseStreamChunk(chunkJson);

        assertNotNull(chunk);
        assertEquals(StreamItemType.tool_call, chunk.getItemType());
        assertEquals(0, chunk.getItemIndex());
        assertEquals(StreamItemPhase.DELTA, chunk.getPhase());
        assertEquals("{\"loc", chunk.getDelta(), "DELTA delta carries the arguments fragment");
        assertNull(chunk.getCallId(), "subsequent deltas carry no id");
    }

    @Test
    public void testParseStreamChunkDone() {
        OpenAiDialect dialect = new OpenAiDialect();

        assertNull(dialect.parseStreamChunk(null));
        assertNull(dialect.parseStreamChunk(""));
        assertNull(dialect.parseStreamChunk("[DONE]"));
    }

    @Test
    public void testParseResponseEmptyReturnsError() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        ChatResponse response = dialect.parseResponse("", config);

        assertFalse(response.isSuccess());
        assertEquals("NULL_RESPONSE", response.getErrorCode());
        assertEquals("Empty response body", response.getError());
    }

    @Test
    public void testParseResponseMalformedJsonFails() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> dialect.parseResponse("{bad json", config));
    }

    @Test
    public void testParseStreamChunkMalformedJsonFails() {
        OpenAiDialect dialect = new OpenAiDialect();

        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> dialect.parseStreamChunk("{bad json"));
    }

    @Test
    public void testParseResponseErrorBodyYieldsNoContent() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        String responseJson = "{\"error\":{\"message\":\"Invalid API key\",\"code\":\"invalid_api_key\"}}";
        ChatResponse response = dialect.parseResponse(responseJson, config);

        // Plan 329：错误响应无 assistant 文本（outputText 为 null）
        assertNull(response.outputText(), "error responses should not contain assistant content");
    }

    @Test
    public void testParseResponseToolCallsProducesMessages() {
        // 非流式 tool_calls 解析（补齐缺口）：与 Anthropic/Gemini/Ollama 对应测试形态对齐——
        // 断言 outputToolCalls 具体字段值 + messages 含 ChatToolCallMessage（Anti-Hollow）。
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        String responseJson = "{\"id\":\"chatcmpl-1\",\"model\":\"gpt-4\"," +
                "\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null," +
                "\"tool_calls\":[{\"id\":\"call_abc\",\"type\":\"function\"," +
                "\"function\":{\"name\":\"get_weather\",\"arguments\":\"{\\\"location\\\":\\\"beijing\\\"}\"}}]}," +
                "\"finish_reason\":\"tool_calls\"}]," +
                "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":20,\"total_tokens\":30}}";

        ChatResponse response = dialect.parseResponse(responseJson, config);

        List<io.nop.ai.api.chat.messages.ChatToolCall> toolCalls = response.outputToolCalls();
        assertEquals(1, toolCalls.size(), "non-streaming tool_calls must be parsed");
        assertEquals("call_abc", toolCalls.get(0).getId());
        assertEquals("get_weather", toolCalls.get(0).getName());
        assertEquals("beijing", toolCalls.get(0).getArguments().get("location"));

        // Anti-Hollow：messages 含 ChatToolCallMessage 且 callId 正确
        io.nop.ai.api.chat.messages.ChatToolCallMessage msgToolCall = response.getMessages().stream()
                .filter(m -> m instanceof io.nop.ai.api.chat.messages.ChatToolCallMessage)
                .map(m -> (io.nop.ai.api.chat.messages.ChatToolCallMessage) m)
                .findFirst().orElse(null);
        assertNotNull(msgToolCall, "messages must contain a ChatToolCallMessage for each tool_call");
        assertEquals("call_abc", msgToolCall.getCallId());
        assertEquals("get_weather", msgToolCall.getName());
        assertEquals("beijing", msgToolCall.getArguments().get("location"));
        assertEquals("tool_calls", response.getFinishReason());
    }

    @Test
    public void testParseResponseWithoutToolCallsReturnsEmpty() {
        // 无 tool_calls 的响应体 → 空列表不报错（负例）。
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        String responseJson = "{\"id\":\"chatcmpl-1\",\"model\":\"gpt-4\"," +
                "\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"hello\"}," +
                "\"finish_reason\":\"stop\"}]}";

        ChatResponse response = dialect.parseResponse(responseJson, config);

        assertTrue(response.isSuccess());
        assertTrue(response.outputToolCalls().isEmpty(), "no tool_calls → empty list, not an error");
        assertEquals("hello", response.outputText());
    }

    @Test
    public void testParseResponseMalformedToolArgumentsIsNotSilentlySkipped() {
        // 畸形 arguments JSON 不静默吞：arguments 置 null（与合法 {} 空 Map 可区分），而非落空 Map 无痕。
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        String responseJson = "{\"id\":\"chatcmpl-1\",\"model\":\"gpt-4\"," +
                "\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null," +
                "\"tool_calls\":[{\"id\":\"call_bad\",\"type\":\"function\"," +
                "\"function\":{\"name\":\"get_weather\",\"arguments\":\"{bad json\"}}]}," +
                "\"finish_reason\":\"tool_calls\"}]}";

        ChatResponse response = dialect.parseResponse(responseJson, config);

        List<io.nop.ai.api.chat.messages.ChatToolCall> toolCalls = response.outputToolCalls();
        assertEquals(1, toolCalls.size());
        assertEquals("get_weather", toolCalls.get(0).getName());
        assertNull(toolCalls.get(0).getArguments(),
                "malformed arguments JSON must be distinguishable from a legitimate {} (empty map)");
    }

    /**
     * Plan 2284（WI3 占位协议 / WI2 必裁①）：等待期唤醒请求的 OpenAI 形态 pin——
     * ChatToolCallMessage → assistant(tool_calls)，ChatToolResponseMessage →
     * role "tool" 消息紧随其后，steering 为独立 user 消息（1:1 保序，现状合规形态）。
     */
    @Test
    public void testWakeupRequestFormToolMessagesFollowToolCalls() {
        OpenAiDialect dialect = new OpenAiDialect();

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatUserMessage("run the build"));
        messages.add(new ChatAssistantMessage(""));
        messages.add(new ChatToolCallMessage("call_1", "bash", Map.of("cmd", "mvn install")));
        messages.add(new ChatToolResponseMessage("call_1", "bash", "Tool \"bash\" is still running."));
        messages.add(new ChatUserMessage("[steering] switch to plan B"));

        ChatRequest request = new ChatRequest(messages);
        request.setOptions(new ChatOptions());

        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        Map<String, Object> body = dialect.buildBody(request, config, null, "gpt-4o", false);

        List<Map<String, Object>> msgs = (List<Map<String, Object>>) body.get("messages");
        assertEquals(5, msgs.size());
        assertEquals("user", msgs.get(0).get("role"));
        assertEquals("assistant", msgs.get(1).get("role"));
        assertEquals("assistant", msgs.get(2).get("role"));
        assertNotNull(msgs.get(2).get("tool_calls"), "tool_call message carries tool_calls");
        assertEquals("tool", msgs.get(3).get("role"));
        assertEquals("call_1", msgs.get(3).get("tool_call_id"));
        // steering 独立 user 消息紧随 tool 消息之后（1:1 保序，无合并）
        assertEquals("user", msgs.get(4).get("role"));
        assertEquals("[steering] switch to plan B", msgs.get(4).get("content"));
    }

    /**
     * E-2.2 回归钉（plan 2674 Deferred #5）：直连 wire 形态 assistant{reasoning_content,
     * tool_calls} 经 parseRequestBody → buildBody 往返后，必须重建为单条 assistant 消息——
     * reasoning 以 `reasoning_content` 键寄居 tool_calls 消息，不得拆成 thinking-only
     * assistant + tool_calls assistant 的相邻双 assistant（llama-server 400 / 模板出错的
     * 诱因形态，2026-12-25 E-2.2 capture 双路径取证 + 重放实证）。
     */
    @Test
    public void testReasoningToolCallAssistantRoundTripKeepsSingleAssistantMessage() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        // 直连形态请求体（opencode + llama-server 实测 wire）
        Map<String, Object> raw = Map.of(
                "model", "startlux-decision",
                "messages", List.of(
                        Map.of("role", "system", "content", "sys"),
                        Map.of("role", "user", "content", "list files"),
                        assistantWithReasoningToolCalls(),
                        Map.of("role", "tool", "tool_call_id", "call_1", "content", "entries")));
        ChatRequest request = dialect.parseRequestBody(raw);

        Map<String, Object> body = dialect.buildBody(request, config, null, "startlux-decision", false);
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) body.get("messages");

        // roles: system, user, assistant(tool_calls), tool —— 无相邻双 assistant
        assertEquals(4, msgs.size(), "roles must be [system,user,assistant,tool], got: " + roles(msgs));
        Map<String, Object> assistant = msgs.get(2);
        assertEquals("assistant", assistant.get("role"));
        assertNotNull(assistant.get("tool_calls"), "tool_calls must stay on the assistant message");
        assertEquals("The user wants me to list the files.", assistant.get("reasoning_content"),
                "reasoning must ride the tool_calls assistant message as reasoning_content");
        assertFalse(assistant.containsKey("thinking"), "non-standard thinking key must not leak to wire");
        // 消息序列中不得出现任何 thinking-only assistant（E-2.2 诱因形态防复红）
        for (Map<String, Object> m : msgs) {
            boolean hasText = m.get("content") instanceof String && !((String) m.get("content")).isEmpty();
            assertFalse("assistant".equals(m.get("role")) && !hasText
                            && !m.containsKey("tool_calls") && m.containsKey("thinking"),
                    "thinking-only assistant message must be merged away");
        }
        // tool_call 参数保真
        List<Map<String, Object>> tcs = (List<Map<String, Object>>) assistant.get("tool_calls");
        Map<String, Object> func = (Map<String, Object>) tcs.get(0).get("function");
        assertEquals("read", func.get("name"));
        // wire 侧 arguments 为 JSON 字符串（convertToolCalls 序列化）
        assertEquals("{\"path\":\".\"}", func.get("arguments"));
    }

    /** 直连实测 wire 形态：assistant{content=null, reasoning_content, tool_calls}（Map.of 不收 null，显式构造）。 */
    private static Map<String, Object> assistantWithReasoningToolCalls() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("role", "assistant");
        m.put("content", null);
        m.put("reasoning_content", "The user wants me to list the files.");
        m.put("tool_calls", List.of(Map.of(
                "id", "call_1", "type", "function",
                "function", Map.of("name", "read", "arguments", "{\"path\":\".\"}"))));
        return m;
    }

    /**
     * E-2.2 回归钉变体：请求进来即带 thinking-only assistant（网关历史重建产物形态）时，
     * buildBody 同样必须合并——thinking 载荷以 reasoning_content 移入紧随 assistant。
     */
    @Test
    public void testThinkingOnlyAssistantMergedIntoFollowingAssistant() {
        OpenAiDialect dialect = new OpenAiDialect();
        LlmModel config = new LlmModel();
        config.setApiStyle(ApiStyle.openai);

        Map<String, Object> raw = Map.of(
                "model", "m",
                "messages", List.of(
                        Map.of("role", "user", "content", "go"),
                        // 网关历史重建产物：thinking-only assistant + tool_calls assistant 相邻
                        Map.of("role", "assistant", "thinking", "let me read the dir."),
                        toolCallsAssistant(),
                        Map.of("role", "tool", "tool_call_id", "call_2", "content", "ok")));
        ChatRequest request = dialect.parseRequestBody(raw);

        Map<String, Object> body = dialect.buildBody(request, config, null, "m", false);
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) body.get("messages");

        assertEquals(3, msgs.size(), "roles must be [user,assistant(tool_calls),tool], got: " + roles(msgs));
        assertEquals("user", msgs.get(0).get("role"));
        assertEquals("assistant", msgs.get(1).get("role"));
        assertNotNull(msgs.get(1).get("tool_calls"));
        assertEquals("let me read the dir.", msgs.get(1).get("reasoning_content"));
        assertEquals("tool", msgs.get(2).get("role"));
    }

    /** tool_calls-only assistant（无 content/reasoning）。 */
    private static Map<String, Object> toolCallsAssistant() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("role", "assistant");
        m.put("tool_calls", List.of(Map.of(
                "id", "call_2", "type", "function",
                "function", Map.of("name", "read", "arguments", "{}"))));
        return m;
    }

    private static String roles(List<Map<String, Object>> msgs) {
        StringBuilder sb = new StringBuilder("[");
        for (Map<String, Object> m : msgs) {
            if (sb.length() > 1) sb.append(',');
            sb.append(m.get("role"));
        }
        return sb.append(']').toString();
    }
}
