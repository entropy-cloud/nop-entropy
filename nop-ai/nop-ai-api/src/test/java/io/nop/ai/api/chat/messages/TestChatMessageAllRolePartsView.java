package io.nop.ai.api.chat.messages;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2670 WI2 Phase A — 全角色 parts 结构化视图（D2：结构化字段为规范态、parts 为派生视图、
 * user 角色沿用存储型 parts）与 D3-1 String API 兼容断言。
 */
public class TestChatMessageAllRolePartsView {

    // ==================== ContentPart 新型 ====================

    @Test
    public void contentPartReasoningFactory() {
        ContentPart part = ContentPart.reasoningOf("step by step", "sig-1");
        assertEquals(ContentPart.TYPE_REASONING, part.getType());
        assertEquals("step by step", part.getText());
        assertEquals("sig-1", part.getSignature());

        ContentPart noSig = ContentPart.reasoningOf("think", null);
        assertNull(noSig.getSignature());
    }

    @Test
    public void contentPartToolCallFactory() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("city", "Beijing");
        ContentPart part = ContentPart.toolCallOf("call-1", "get_weather", args);
        assertEquals(ContentPart.TYPE_TOOL_CALL, part.getType());
        assertEquals("call-1", part.getCallId());
        assertEquals("get_weather", part.getName());
        assertEquals("Beijing", part.getArguments().get("city"));
    }

    @Test
    public void contentPartToolResultFactory() {
        ContentPart part = ContentPart.toolResultOf("call-1", "sunny");
        assertEquals(ContentPart.TYPE_TOOL_RESULT, part.getType());
        assertEquals("call-1", part.getCallId());
        assertEquals("sunny", part.getText());
    }

    @Test
    public void contentPartCopyDeepCopiesArguments() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("k", "v");
        ContentPart copy = ContentPart.toolCallOf("c", "n", args).copy();
        copy.getArguments().put("k", "changed");
        assertEquals("v", args.get("k"), "copy() must deep-copy the arguments map");
    }

    // ==================== 全角色派生 parts 视图（D2：派生、不回写） ====================

    @Test
    public void reasoningMessageDerivedPartsView() {
        ChatReasoningMessage msg = new ChatReasoningMessage("summary", "detail");
        List<ContentPart> parts = msg.getParts();
        assertEquals(1, parts.size());
        assertEquals(ContentPart.TYPE_REASONING, parts.get(0).getType());
        assertEquals("summary", parts.get(0).getText());

        // 派生视图为快照（每次调用新列表），修改不回写规范态字段
        List<ContentPart> again = msg.getParts();
        assertEquals(1, again.size(), "getParts() must return a fresh derived snapshot");
        assertEquals("summary", msg.getSummary());
    }

    @Test
    public void reasoningMessageNullSummaryHasEmptyParts() {
        assertTrue(new ChatReasoningMessage().getParts().isEmpty());
    }

    @Test
    public void toolCallMessageDerivedPartsView() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("a", 1);
        ChatToolCallMessage msg = new ChatToolCallMessage("call-9", "tool", args);
        List<ContentPart> parts = msg.getParts();
        assertEquals(1, parts.size());
        assertEquals(ContentPart.TYPE_TOOL_CALL, parts.get(0).getType());
        assertEquals("call-9", parts.get(0).getCallId());
        assertEquals("tool", parts.get(0).getName());
        assertEquals(1, parts.get(0).getArguments().get("a"));
    }

    @Test
    public void toolResponseMessageDerivedPartsView() {
        ChatToolResponseMessage msg = new ChatToolResponseMessage("call-9", "tool", "result text");
        List<ContentPart> parts = msg.getParts();
        assertEquals(1, parts.size());
        assertEquals(ContentPart.TYPE_TOOL_RESULT, parts.get(0).getType());
        assertEquals("call-9", parts.get(0).getCallId());
        assertEquals("result text", parts.get(0).getText());
    }

    @Test
    public void assistantAndSystemMessagesHaveEmptyPartsView() {
        assertTrue(new ChatAssistantMessage("hello").getParts().isEmpty(),
                "assistant text has no structured parts view");
        assertTrue(new ChatSystemMessage("sys").getParts().isEmpty());
    }

    @Test
    public void userMessageKeepsStoredParts() {
        ChatUserMessage msg = new ChatUserMessage();
        msg.addPart(ContentPart.imageOfUrl("https://example.com/img.png", "high"));
        msg.addPart(ContentPart.textOf("describe"));

        assertEquals(2, msg.getParts().size(), "user role keeps stored parts (D2)");
        assertEquals(ContentPart.TYPE_IMAGE, msg.getParts().get(0).getType());
        assertEquals(ContentPart.TYPE_TEXT, msg.getParts().get(1).getType());
    }

    // ==================== D3-1：getContent/setContent 兼容 ====================

    @Test
    public void getContentCompatNonUserRolesUnchanged() {
        ChatAssistantMessage assistant = new ChatAssistantMessage("hello");
        assertEquals("hello", assistant.getContent());
        assistant.setContent("changed");
        assertEquals("changed", assistant.getContent());

        ChatSystemMessage system = new ChatSystemMessage("sys");
        assertEquals("sys", system.getContent());

        ChatReasoningMessage reasoning = new ChatReasoningMessage("sum");
        assertEquals("sum", reasoning.getContent());

        ChatToolCallMessage call = new ChatToolCallMessage("c", "n", null);
        assertNull(call.getContent());

        ChatToolResponseMessage output = new ChatToolResponseMessage("c", "n", "out");
        assertEquals("out", output.getContent());
    }

}
