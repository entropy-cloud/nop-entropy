/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.ai.api.chat.messages;

import io.nop.api.core.annotations.data.DataBean;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 多模态内容片段（plan 326，plan 2670 WI2 Phase A 扩展）。作为 {@link ChatMessage#getParts()}
 * 的元素，表示 text/image/audio/reasoning/tool_call/tool_result 内容片段。
 * <p>
 * 字段语义（与 {@code type} 配合）：
 * <ul>
 *   <li>{@link #TYPE_TEXT}：{@link #getText} 为文本内容</li>
 *   <li>{@link #TYPE_IMAGE}：{@link #getImageUrl}（URL）或 {@link #getData}（data URL / base64），
 *       {@link #getDetail} 为可选的细节级别（low/high/auto）</li>
 *   <li>{@link #TYPE_AUDIO}：{@link #getData} 为 data URL / base64 音频数据</li>
 *   <li>{@link #TYPE_REASONING}：{@link #getText} 为推理文本，{@link #getSignature} 为可选的
 *       provider 签名（如 Anthropic thinking signature）</li>
 *   <li>{@link #TYPE_TOOL_CALL}：{@link #getCallId} / {@link #getName} / {@link #getArguments}
 *       对应 wire 侧 tool call 的 id / name / arguments</li>
 *   <li>{@link #TYPE_TOOL_RESULT}：{@link #getCallId} 对应被回应的 tool call id，
 *       {@link #getText} 为结果内容</li>
 * </ul>
 */
@DataBean
public class ContentPart {

    public static final String TYPE_TEXT = "text";

    public static final String TYPE_IMAGE = "image";

    public static final String TYPE_AUDIO = "audio";

    public static final String TYPE_REASONING = "reasoning";

    public static final String TYPE_TOOL_CALL = "tool_call";

    public static final String TYPE_TOOL_RESULT = "tool_result";

    private String type;

    private String text;

    private String detail;

    private String imageUrl;

    private String data;

    private String signature;

    private String callId;

    private String name;

    private Map<String, Object> arguments;
    public ContentPart() {
    }

    public static ContentPart textOf(String text) {
        ContentPart part = new ContentPart();
        part.type = TYPE_TEXT;
        part.text = text;
        return part;
    }

    public static ContentPart imageOfUrl(String imageUrl, String detail) {
        ContentPart part = new ContentPart();
        part.type = TYPE_IMAGE;
        part.imageUrl = imageUrl;
        part.detail = detail;
        return part;
    }

    public static ContentPart imageOfData(String data) {
        ContentPart part = new ContentPart();
        part.type = TYPE_IMAGE;
        part.data = data;
        return part;
    }

    public static ContentPart audioOfData(String data) {
        ContentPart part = new ContentPart();
        part.type = TYPE_AUDIO;
        part.data = data;
        return part;
    }

    public static ContentPart reasoningOf(String text, String signature) {
        ContentPart part = new ContentPart();
        part.type = TYPE_REASONING;
        part.text = text;
        part.signature = signature;
        return part;
    }

    public static ContentPart toolCallOf(String callId, String name, Map<String, Object> arguments) {
        ContentPart part = new ContentPart();
        part.type = TYPE_TOOL_CALL;
        part.callId = callId;
        part.name = name;
        part.arguments = arguments;
        return part;
    }

    public static ContentPart toolResultOf(String callId, String content) {
        ContentPart part = new ContentPart();
        part.type = TYPE_TOOL_RESULT;
        part.callId = callId;
        part.text = content;
        return part;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getImageUrl() {
        return imageUrl;
    }

    public void setImageUrl(String imageUrl) {
        this.imageUrl = imageUrl;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getData() {
        return data;
    }

    public void setData(String data) {
        this.data = data;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getSignature() {
        return signature;
    }

    public void setSignature(String signature) {
        this.signature = signature;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getCallId() {
        return callId;
    }

    public void setCallId(String callId) {
        this.callId = callId;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Map<String, Object> getArguments() {
        return arguments;
    }

    public void setArguments(Map<String, Object> arguments) {
        this.arguments = arguments;
    }

    /**
     * 结构化 arguments 的防御性拷贝（调用方传入的 map 直接暴露会破坏不可变视图约定）。
     */
    public ContentPart arguments(Map<String, Object> arguments) {
        this.arguments = arguments == null ? null : new LinkedHashMap<>(arguments);
        return this;
    }

    public ContentPart copy() {
        ContentPart copy = new ContentPart();
        copy.type = this.type;
        copy.text = this.text;
        copy.detail = this.detail;
        copy.imageUrl = this.imageUrl;
        copy.data = this.data;
        copy.signature = this.signature;
        copy.callId = this.callId;
        copy.name = this.name;
        if (this.arguments != null) {
            copy.arguments = new LinkedHashMap<>(this.arguments);
        }
        return copy;
    }
}
