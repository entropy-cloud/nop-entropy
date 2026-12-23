package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.messages.ChatAssistantMessage;
import io.nop.ai.api.chat.messages.ChatMessage;
import io.nop.ai.api.chat.messages.ChatReasoningMessage;
import io.nop.ai.api.chat.messages.ChatToolCallMessage;
import io.nop.ai.api.chat.messages.ChatToolResponseMessage;
import io.nop.ai.api.chat.messages.ChatUsage;
import io.nop.ai.api.chat.messages.ContentPart;
import io.nop.ai.api.chat.stream.ChatStreamChunk;
import io.nop.ai.api.chat.stream.StreamItemPhase;
import io.nop.ai.api.chat.stream.StreamItemType;
import io.nop.ai.core.model.LlmModel;
import io.nop.api.core.json.JSON;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Plan 2670 WI2 Phase A — round-trip 测试框架（合成 fixture 回归集共享支撑）。
 * <p>
 * 语义 diff 以<b>结构化字段为基准</b>（D2）：比较 role、getContent()、getParts() 视图与
 * 各结构化消息字段；字段序 / 未知字段透传差异不在比较面内（白名单化）。
 * <p>
 * 流式累积器：将 {@code parseStreamChunks} 产出的 item 增量重组为 canonical messages
 * （text/reasoning 累加、tool_call ADDED/DELTA 分片重组），输出与一次性响应语义等价比对。
 */
public class DialectRoundTripSupport {

    private DialectRoundTripSupport() {
    }

    // ==================== 请求方向 round-trip ====================

    /**
     * canonical → buildBody wire → parseRequestBody canonical，语义 diff 为零。
     */
    public static ChatRequest assertRequestRoundTrip(ILlmDialect dialect, LlmModel config,
                                                     ChatRequest request, String model) {
        Map<String, Object> body = dialect.buildBody(request, config, null, model, false);
        ChatRequest parsed = dialect.parseRequestBody(body);
        assertMessagesSemanticallyEqual(request.getMessages(), parsed.getMessages());
        return parsed;
    }

    // ==================== 语义 diff（结构化字段基准） ====================

    public static void assertMessagesSemanticallyEqual(List<ChatMessage> expected,
                                                       List<ChatMessage> actual) {
        assertNotNull(expected);
        assertNotNull(actual);
        assertEquals(expected.size(), actual.size(),
                () -> "message count differs: expected=" + describe(expected) + " actual=" + describe(actual));
        for (int i = 0; i < expected.size(); i++) {
            assertMessageSemanticallyEqual(expected.get(i), actual.get(i), i);
        }
    }

    static void assertMessageSemanticallyEqual(ChatMessage expected, ChatMessage actual, int index) {
        String ctx = "message[" + index + "]";
        assertEquals(expected.getRole(), actual.getRole(), ctx + " role");
        assertEquals(expected.getContent(), actual.getContent(), ctx + " content");
        assertPartsSemanticallyEqual(expected.getParts(), actual.getParts(), ctx);
        if (expected instanceof ChatToolCallMessage) {
            ChatToolCallMessage e = (ChatToolCallMessage) expected;
            ChatToolCallMessage a = (ChatToolCallMessage) actual;
            assertEquals(e.getCallId(), a.getCallId(), ctx + " tool call id");
            assertEquals(e.getName(), a.getName(), ctx + " tool call name");
            assertEquals(normalizeArgs(e.getArguments()), normalizeArgs(a.getArguments()),
                    ctx + " tool call arguments");
        }
        if (expected instanceof ChatReasoningMessage) {
            assertEquals(((ChatReasoningMessage) expected).getSummary(),
                    ((ChatReasoningMessage) actual).getSummary(), ctx + " reasoning summary");
        }
        if (expected instanceof ChatToolResponseMessage) {
            ChatToolResponseMessage e = (ChatToolResponseMessage) expected;
            ChatToolResponseMessage a = (ChatToolResponseMessage) actual;
            assertEquals(e.getCallId(), a.getCallId(), ctx + " tool output call id");
            assertEquals(e.getContent(), a.getContent(), ctx + " tool output content");
        }
    }

    public static void assertPartsSemanticallyEqual(List<ContentPart> expected,
                                                    List<ContentPart> actual, String ctx) {
        List<ContentPart> e = expected == null ? new ArrayList<>() : expected;
        List<ContentPart> a = actual == null ? new ArrayList<>() : actual;
        assertEquals(e.size(), a.size(), ctx + " parts size");
        for (int i = 0; i < e.size(); i++) {
            ContentPart ep = e.get(i);
            ContentPart ap = a.get(i);
            String pctx = ctx + " part[" + i + "]";
            assertEquals(ep.getType(), ap.getType(), pctx + " type");
            assertEquals(ep.getText(), ap.getText(), pctx + " text");
            assertEquals(ep.getImageUrl(), ap.getImageUrl(), pctx + " imageUrl");
            assertEquals(ep.getCallId(), ap.getCallId(), pctx + " callId");
            assertEquals(ep.getName(), ap.getName(), pctx + " name");
            assertEquals(normalizeArgs(ep.getArguments()), normalizeArgs(ap.getArguments()),
                    pctx + " arguments");
        }
    }

    /**
     * arguments map 归一化（键序无关），供语义 diff 比较。
     */
    public static Map<String, Object> normalizeArgs(Map<String, Object> args) {
        if (args == null) {
            return null;
        }
        return new TreeMap<>(args);
    }

    private static String describe(List<ChatMessage> messages) {
        StringBuilder sb = new StringBuilder("[");
        for (ChatMessage m : messages) {
            if (sb.length() > 1) {
                sb.append(", ");
            }
            sb.append(m.getRole());
        }
        return sb.append("]").toString();
    }

    // ==================== 流式累积器 ====================

    /**
     * 将 wire 流（buildStreamChunk 产 wire 事件 → parseStreamChunks 回 canonical chunks）
     * 的增量重组为 canonical messages。text/reasoning 按 itemType 累加；tool_call 按
     * itemIndex 分槽：ADDED 建（callId,name），DELTA 追加 arguments JSON 片段。
     */
    public static StreamAccumulator accumulateStream(List<ChatStreamChunk> chunks) {
        StreamAccumulator acc = new StreamAccumulator();
        for (ChatStreamChunk chunk : chunks) {
            acc.accept(chunk);
        }
        acc.finish();
        return acc;
    }

    /**
     * canonical chunk 序列 → dialect.buildStreamChunk wire 事件 → dialect.parseStreamChunks
     * canonical chunks 的完整流式 round-trip。
     */
    public static List<ChatStreamChunk> streamRoundTrip(ILlmDialect dialect,
                                                        List<ChatStreamChunk> canonicalChunks) {
        List<ChatStreamChunk> parsed = new ArrayList<>();
        for (ChatStreamChunk chunk : canonicalChunks) {
            Map<String, Object> wire = dialect.buildStreamChunk(chunk);
            // parseStreamChunks 声明在 AbstractLlmDialect（多 chunk 通道），非 ILlmDialect 面
            List<ChatStreamChunk> back =
                    ((AbstractLlmDialect) dialect).parseStreamChunks(JSON.stringify(wire));
            parsed.addAll(back);
        }
        return parsed;
    }

    public static class StreamAccumulator {
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<Integer, String> callIds = new LinkedHashMap<>();
        private final Map<Integer, String> callNames = new LinkedHashMap<>();
        private final Map<Integer, StringBuilder> callArgs = new LinkedHashMap<>();
        private final List<Integer> callOrder = new ArrayList<>();
        private String finishReason;
        private ChatUsage usage;

        void accept(ChatStreamChunk chunk) {
            if (chunk.getItemType() == StreamItemType.text && chunk.getDelta() != null) {
                text.append(chunk.getDelta());
            } else if (chunk.getItemType() == StreamItemType.reasoning && chunk.getDelta() != null) {
                reasoning.append(chunk.getDelta());
            } else if (chunk.getItemType() == StreamItemType.tool_call) {
                Integer idx = chunk.getItemIndex() != null ? chunk.getItemIndex() : 0;
                if (chunk.getPhase() == StreamItemPhase.ADDED) {
                    callIds.put(idx, chunk.getCallId());
                    callNames.put(idx, chunk.getDelta());
                    callArgs.computeIfAbsent(idx, k -> new StringBuilder());
                    if (!callOrder.contains(idx)) {
                        callOrder.add(idx);
                    }
                } else if (chunk.getPhase() == StreamItemPhase.DELTA && chunk.getDelta() != null) {
                    callArgs.computeIfAbsent(idx, k -> new StringBuilder()).append(chunk.getDelta());
                }
                // 完整 arguments 通道（单事件全量下发形态）
                if (chunk.getArguments() != null && callArgs.containsKey(idx)) {
                    callArgs.get(idx).setLength(0);
                    callArgs.get(idx).append(chunk.getArguments());
                }
            }
            if (chunk.getFinishReason() != null) {
                finishReason = chunk.getFinishReason();
            }
            if (chunk.getUsage() != null) {
                if (usage == null) {
                    usage = new ChatUsage();
                }
                if (chunk.getUsage().getPromptTokens() != null) {
                    usage.setPromptTokens(chunk.getUsage().getPromptTokens());
                }
                if (chunk.getUsage().getCompletionTokens() != null) {
                    usage.setCompletionTokens(chunk.getUsage().getCompletionTokens());
                }
                if (chunk.getUsage().getTotalTokens() != null) {
                    usage.setTotalTokens(chunk.getUsage().getTotalTokens());
                }
            }
        }

        void finish() {
            // no-op: reassembly is complete once all chunks are consumed
        }

        public String getText() {
            return text.length() > 0 ? text.toString() : null;
        }

        public String getReasoning() {
            return reasoning.length() > 0 ? reasoning.toString() : null;
        }

        public String getFinishReason() {
            return finishReason;
        }

        public ChatUsage getUsage() {
            return usage;
        }

        public List<ChatMessage> toMessages() {
            List<ChatMessage> messages = new ArrayList<>();
            if (getReasoning() != null) {
                messages.add(new ChatReasoningMessage(getReasoning()));
            }
            if (getText() != null) {
                messages.add(new ChatAssistantMessage(getText()));
            }
            for (Integer idx : callOrder) {
                Map<String, Object> args = null;
                StringBuilder argsJson = callArgs.get(idx);
                if (argsJson != null && argsJson.length() > 0) {
                    Object parsed = JSON.parse(argsJson.toString());
                    if (parsed instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> map = (Map<String, Object>) parsed;
                        args = map;
                    }
                }
                messages.add(new ChatToolCallMessage(callIds.get(idx), callNames.get(idx), args));
            }
            return messages;
        }
    }

    // ==================== 响应方向 round-trip ====================

    /**
     * canonical ChatResponse → buildResponse wire JSON → parseResponse canonical，语义 diff 为零。
     */
    public static ChatResponse assertResponseRoundTrip(ILlmDialect dialect, LlmModel config,
                                                       ChatResponse response) {
        Map<String, Object> wire = dialect.buildResponse(response);
        ChatResponse parsed = dialect.parseResponse(JSON.stringify(wire), config);
        assertMessagesSemanticallyEqual(response.getMessages(), parsed.getMessages());
        return parsed;
    }
}
