package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.messages.ChatMessage;
import io.nop.ai.api.chat.messages.ChatUserMessage;
import io.nop.ai.api.chat.messages.ContentPart;
import io.nop.ai.api.exceptions.NopAiException;
import io.nop.autotest.junit.JunitBaseTestCase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2670 WI2 Phase A — 无静默跳过（Minimum Rules #24，D3-3）：
 * <ul>
 *   <li>gemini / ollama / responses：非 text parts（显式行为变更——原行为 content 静默丢弃）
 *       fail-loud（NopAiException + 英文消息）</li>
 *   <li>openai / anthropic：不支持的消息内 part 型（audio）fail-loud</li>
 *   <li>反序列化方向：不支持 part 型 decode fail-loud，不静默降级丢弃</li>
 * </ul>
 */
public class TestDialectPartsFailLoud extends JunitBaseTestCase {

    private ChatMessage userMessageWithImagePart() {
        ChatUserMessage msg = new ChatUserMessage();
        msg.addPart(ContentPart.textOf("describe"));
        msg.addPart(ContentPart.imageOfUrl("https://example.com/img.png", null));
        return msg;
    }

    private ChatMessage userMessageWithAudioPart() {
        ChatUserMessage msg = new ChatUserMessage();
        msg.addPart(ContentPart.audioOfData("data:audio/wav;base64,yyy"));
        return msg;
    }

    private void assertNopAiEnglishMessage(Runnable runnable, String keyword) {
        NopAiException ex = assertThrows(NopAiException.class, runnable::run);
        String message = ex.getMessage();
        assertTrue(message != null && message.contains(keyword),
                () -> "fail-loud message must mention '" + keyword + "': " + message);
    }

    // ==================== gemini / ollama / responses：非 text parts fail-loud ====================

    @Test
    public void geminiFailsLoudOnNonTextParts() {
        GeminiDialect dialect = new GeminiDialect();
        assertNopAiEnglishMessage(
                () -> dialect.convertMessage(userMessageWithImagePart(), null, null),
                "does not support non-text content parts");
    }

    @Test
    public void ollamaFailsLoudOnNonTextParts() {
        OllamaDialect dialect = new OllamaDialect();
        assertNopAiEnglishMessage(
                () -> dialect.convertMessage(userMessageWithImagePart(), null, null),
                "does not support non-text content parts");
    }

    // plan 2691 R3 激活：ResponsesDialect user 图片 part 已支持（编码面钉在
    // TestResponsesDialect.buildBody_userImageParts_*）；audio 仍 fail-loud，本锚点更新为 audio。
    @Test
    public void responsesFailsLoudOnNonTextParts() {
        ResponsesDialect dialect = new ResponsesDialect();
        assertNopAiEnglishMessage(
                () -> dialect.convertMessage(userMessageWithAudioPart(), null, null),
                "cannot encode content part of type 'audio'");
    }

    // ==================== openai / anthropic：不支持的消息内 part 型 fail-loud ====================

    @Test
    public void openAiFailsLoudOnAudioPart() {
        OpenAiDialect dialect = new OpenAiDialect();
        assertNopAiEnglishMessage(
                () -> dialect.convertMessage(userMessageWithAudioPart(), null, null),
                "cannot encode content part of type 'audio'");
    }

    @Test
    public void anthropicFailsLoudOnAudioPart() {
        AnthropicDialect dialect = new AnthropicDialect();
        assertNopAiEnglishMessage(
                () -> dialect.convertMessage(userMessageWithAudioPart(), null, null),
                "cannot encode content part of type 'audio'");
    }

    // ==================== 反序列化方向 fail-loud ====================

    @Test
    public void openAiFailsLoudOnUnknownPartTypeDecode() {
        OpenAiDialect dialect = new OpenAiDialect();
        List<Object> content = new ArrayList<>();
        content.add(java.util.Map.of("type", "mystery_part", "text", "x"));
        assertNopAiEnglishMessage(
                () -> dialect.parseRequestBody(java.util.Map.of("messages", List.of(
                        java.util.Map.of("role", "user", "content", content)))),
                "cannot decode content part of type");
    }

    @Test
    public void anthropicFailsLoudOnAssistantImageBlockDecode() {
        AnthropicDialect dialect = new AnthropicDialect();
        assertNopAiEnglishMessage(
                () -> dialect.parseRequestBody(java.util.Map.of("messages", List.of(
                        java.util.Map.of("role", "assistant", "content", List.of(
                                java.util.Map.of("type", "image", "source",
                                        java.util.Map.of("type", "url", "url", "https://example.com/i.png"))))))),
                "cannot decode an image content block in an assistant message");
    }
}
