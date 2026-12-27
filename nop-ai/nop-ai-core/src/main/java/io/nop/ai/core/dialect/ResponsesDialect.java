package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.ResponseFormat;
import io.nop.ai.api.chat.messages.ChatAssistantMessage;
import io.nop.ai.api.chat.messages.ChatMessage;
import io.nop.ai.api.chat.messages.ChatReasoningMessage;
import io.nop.ai.api.chat.messages.ChatSystemMessage;
import io.nop.ai.api.chat.messages.ChatToolCallMessage;
import io.nop.ai.api.chat.messages.ChatToolDefinition;
import io.nop.ai.api.chat.messages.ChatToolResponseMessage;
import io.nop.ai.api.chat.messages.ChatUsage;
import io.nop.ai.api.chat.messages.ContentPart;
import io.nop.ai.api.chat.messages.ChatUserMessage;
import io.nop.ai.api.chat.stream.ChatStreamChunk;
import io.nop.ai.api.chat.stream.StreamItemPhase;
import io.nop.ai.api.chat.stream.StreamItemType;
import io.nop.ai.core.model.LlmModel;
import io.nop.ai.core.model.LlmModelModel;
import io.nop.api.core.json.JSON;
import io.nop.ai.api.exceptions.NopAiException;
import io.nop.commons.util.StringHelper;
import io.nop.http.api.client.HttpRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.nop.core.reflect.bean.BeanTool;

/**
 * OpenAI Responses API 方言实现（plan 330）。
 * <p>
 * 消费上游 {@code /v1/responses} 端点（OpenAI Responses wire），将 nop-ai 的单一拆分消息模型
 * （plan 325-329）与 Responses 的 typed items 双向转换：
 * <ul>
 *   <li>请求方向：{@code messages} → 顶层 {@code instructions} + {@code input[]} typed items</li>
 *   <li>响应方向：{@code output[]} typed items → {@code response.messages}</li>
 *   <li>流式方向：Responses 具名事件 → item 增量 chunk（与 328 的 chunk 模型同构）</li>
 * </ul>
 * 无状态（design #10）：{@code store=false}，多轮回放靠 {@code messages} 序列 append。
 * <p>
 * 设计来源：{@code ai-dev/design/nop-ai-responses-migration-design.md} §3.4。
 */
public class ResponsesDialect extends AbstractLlmDialect implements ILlmDialect {

    private static final String EVENT_RESPONSE_CREATED = "response.created";
    private static final String EVENT_RESPONSE_IN_PROGRESS = "response.in_progress";
    private static final String EVENT_OUTPUT_ITEM_ADDED = "response.output_item.added";
    private static final String EVENT_OUTPUT_TEXT_DELTA = "response.output_text.delta";
    private static final String EVENT_REASONING_SUMMARY_DELTA = "response.reasoning_summary_text.delta";
    private static final String EVENT_FUNCTION_CALL_ARGS_DELTA = "response.function_call_arguments.delta";
    private static final String EVENT_RESPONSE_COMPLETED = "response.completed";
    private static final String EVENT_RESPONSE_FAILED = "response.failed";
    private static final String EVENT_RESPONSE_INCOMPLETE = "response.incomplete";

    @Override
    public String getName() {
        return "responses";
    }

    // ==================== parseRequestBody（请求方向 reverse） ====================

    @Override
    @SuppressWarnings("unchecked")
    public ChatRequest parseRequestBody(Map<String, Object> body) {
        ChatRequest request = new ChatRequest();
        List<ChatMessage> messages = new ArrayList<>();

        // 顶层 instructions → 首位 ChatSystemMessage（buildBody 的 system→instructions 逆向）
        Object instructions = body.get("instructions");
        if (instructions != null) {
            messages.add(new ChatSystemMessage(instructions.toString()));
        }

        // input[] typed items → messages
        List<Map<String, Object>> inputItems = (List<Map<String, Object>>) body.get("input");
        if (inputItems != null) {
            for (Map<String, Object> item : inputItems) {
                String itemType = (String) item.get("type");
                if ("message".equals(itemType)) {
                    String role = (String) item.get("role");
                    Object contentObj = item.get("content");
                    if (contentObj instanceof List) {
                        // plan 2691 Phase 1（R3 激活，design 05 D3-R3）：请求侧独立解析——
                        // 白名单 input_text / input_image；未知型（含响应型 output_text /
                        // summary_text 出现在请求通道）fail-loud，不静默丢弃（rule #24；
                        // 修复 input_image 静默丢弃 live defect）。extractContentText 保持
                        // text-收集语义不动（被响应解析通道复用）。
                        List<ContentPart> parts = "assistant".equals(role)
                                ? decodeAssistantContentParts((List<?>) contentObj)
                                : decodeRequestContentParts((List<?>) contentObj, role);
                        boolean hasNonText = false;
                        for (ContentPart part : parts) {
                            if (!ContentPart.TYPE_TEXT.equals(part.getType())) {
                                hasNonText = true;
                                break;
                            }
                        }
                        if ("assistant".equals(role)) {
                            if (hasNonText) {
                                throw new NopAiException("Responses dialect request cannot carry an image part "
                                        + "in an assistant message (v1 supports image input on user messages only).");
                            }
                            messages.add(new ChatAssistantMessage(concatTextParts(parts)));
                        } else {
                            ChatUserMessage user = new ChatUserMessage();
                            if (hasNonText) {
                                user.setParts(parts);
                            } else {
                                user.setContent(concatTextParts(parts));
                            }
                            messages.add(user);
                        }
                    } else {
                        // 纯字符串 content（或缺失）：维持 text 视图，不 parts 化（plan 2691 Minor）
                        String text = extractContentText(item, "content");
                        if ("assistant".equals(role)) {
                            messages.add(new ChatAssistantMessage(text));
                        } else {
                            messages.add(new ChatUserMessage(text));
                        }
                    }
                } else if ("reasoning".equals(itemType)) {
                    messages.add(new ChatReasoningMessage(extractContentText(item, "summary")));
                } else if ("function_call".equals(itemType)) {
                    String callId = (String) item.get("call_id");
                    String name = (String) item.get("name");
                    Object argsObj = item.get("arguments");
                    Map<String, Object> argsMap = null;
                    if (argsObj instanceof Map) {
                        argsMap = (Map<String, Object>) argsObj;
                    } else if (argsObj instanceof String) {
                        argsMap = parseArguments((String) argsObj);
                    }
                    messages.add(new ChatToolCallMessage(callId, name, argsMap));
                } else if ("function_call_output".equals(itemType)) {
                    String callId = (String) item.get("call_id");
                    Object output = item.get("output");
                    messages.add(new ChatToolResponseMessage(callId, null,
                            output != null ? output.toString() : null));
                }
            }
        }
        if (!messages.isEmpty()) {
            request.setMessages(messages);
        }

        // options：temperature/top_p/max_output_tokens/tool_choice
        ChatOptions options = new ChatOptions();
        if (body.get("temperature") instanceof Number) {
            options.setTemperature(((Number) body.get("temperature")).floatValue());
        }
        if (body.get("top_p") instanceof Number) {
            options.setTopP(((Number) body.get("top_p")).floatValue());
        }
        if (body.get("max_output_tokens") instanceof Number) {
            options.setMaxTokens(((Number) body.get("max_output_tokens")).intValue());
        }
        if (body.get("tool_choice") != null) {
            options.setToolChoice(body.get("tool_choice").toString());
        }
        request.setOptions(options);

        // tools：Responses 扁平格式（type/name/description/parameters 平铺）
        List<Map<String, Object>> rawTools = (List<Map<String, Object>>) body.get("tools");
        if (rawTools != null && !rawTools.isEmpty()) {
            List<ChatToolDefinition> tools = new ArrayList<>();
            for (Map<String, Object> raw : rawTools) {
                ChatToolDefinition def = new ChatToolDefinition();
                def.setName((String) raw.get("name"));
                def.setDescription((String) raw.get("description"));
                if (raw.get("parameters") instanceof Map) {
                    def.setParameters((Map<String, Object>) raw.get("parameters"));
                }
                tools.add(def);
            }
            request.setTools(tools);
        }
        return request;
    }

    @Override
    public String buildUrl(String baseUrl, String chatUrl, String apiKey) {
        return StringHelper.appendPath(baseUrl, chatUrl);
    }

    @Override
    public void setHeaders(HttpRequest httpRequest, String apiKey, String apiKeyHeader) {
        httpRequest.setHeader("Content-Type", "application/json");
        if (!StringHelper.isEmpty(apiKey)) {
            if (apiKeyHeader != null) {
                httpRequest.setHeader(apiKeyHeader, apiKey);
            } else {
                httpRequest.setBearerToken(apiKey);
            }
        }
    }

    // ==================== buildBody（请求方向） ====================

    @Override
    public Map<String, Object> buildBody(ChatRequest request, LlmModel config,
                                          LlmModelModel modelConfig, String model, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", stream);
        // 无状态（design #10）：不存储 response，多轮回放靠 messages 序列
        body.put("store", false);

        ChatOptions options = request.getOptions();

        // system messages → 顶层 instructions；其余消息 → input[] typed items
        List<Map<String, Object>> inputItems = new ArrayList<>();
        StringBuilder instructions = new StringBuilder();

        if (request.getMessages() != null) {
            ChatMessage lastMessage = request.getLastMessage();
            for (ChatMessage msg : request.getMessages()) {
                if (msg instanceof ChatSystemMessage) {
                    if (instructions.length() > 0) {
                        instructions.append("\n");
                    }
                    String c = msg.getContent();
                    if (c != null) {
                        instructions.append(c);
                    }
                } else {
                    Map<String, Object> item = convertMessage(msg, modelConfig, options);
                    if (msg == lastMessage && modelConfig != null) {
                        applyThinkingPromptToItem(item, modelConfig, options);
                    }
                    inputItems.add(item);
                }
            }
        }

        if (instructions.length() > 0) {
            body.put("instructions", instructions.toString());
        }
        body.put("input", inputItems);

        if (options != null) {
            applyOptionBindings(body, options, new LinkedHashMap<String, java.util.function.Supplier<Object>>() {{
                put("temperature", () -> options.getTemperature());
                put("top_p", () -> options.getTopP());
                put("max_output_tokens", () -> resolveMaxTokens(options, modelConfig));
            }});

            // responseFormat → text.format（design §3.4）
            ResponseFormat rf = options.getResponseFormatConfig();
            if (rf != null && rf.getType() != null) {
                Map<String, Object> format = new LinkedHashMap<>();
                format.put("type", rf.getType());
                if (rf.getSchema() != null) {
                    format.put("schema", rf.getSchema());
                }
                Map<String, Object> text = new LinkedHashMap<>();
                text.put("format", format);
                body.put("text", text);
            }

            // tools — 仅 function 类型，剥离 hosted tools（design §3 映射表 #2）
            if (options.getTools() != null && !options.getTools().isEmpty()) {
                List<Map<String, Object>> tools = convertToolDefinitions(options.getTools());
                if (tools != null && !tools.isEmpty()) {
                    body.put("tools", tools);
                }
            }

            if (options.getToolChoice() != null) {
                body.put("tool_choice", options.getToolChoice());
            }
        }

        return body;
    }

    /**
     * 对最后一条消息的文本 content part 应用思考模式提示词（与 OpenAiDialect 的
     * {@code applyThinkingPrompt} 语义一致，适配 Responses 的 content parts 结构）。
     */
    @SuppressWarnings("unchecked")
    private void applyThinkingPromptToItem(Map<String, Object> item, LlmModelModel modelConfig,
                                            ChatOptions options) {
        Object contentObj = item.get("content");
        if (contentObj instanceof List) {
            for (Object part : (List<?>) contentObj) {
                if (part instanceof Map) {
                    Map<String, Object> partMap = (Map<String, Object>) part;
                    Object text = partMap.get("text");
                    if (text instanceof String) {
                        partMap.put("text", applyThinkingPrompt((String) text, modelConfig, options));
                    }
                }
            }
        }
    }

    // ==================== convertMessage（消息 → input item） ====================

    @Override
    public Map<String, Object> convertMessage(ChatMessage message, LlmModelModel modelConfig,
                                               ChatOptions options) {
        if (message instanceof ChatUserMessage) {
            List<ContentPart> parts = ((ChatUserMessage) message).getParts();
            if (parts != null && !parts.isEmpty()) {
                // plan 2691 Phase 2（R3 激活）：存储型 parts 编码——text → input_text、
                // image → input_image（保序）；audio/reasoning/tool_call/tool_result 等
                // 非 text/image parts 仍 fail-loud（Plan 2670 WI2 D3-3 语义不削弱）。
                return buildMessageItem("user", encodeUserContentParts(parts));
            }
            // Plan 2670 WI2 (D3-3): fail loud on non-text parts — the
            // input_text encoding would silently drop image/audio parts.
            assertNoNonTextParts(message, getName());
            return buildMessageItem("user", "input_text", message.getContent());
        }
        if (message instanceof ChatAssistantMessage) {
            return buildMessageItem("assistant", "output_text", message.getContent());
        }
        if (message instanceof ChatReasoningMessage) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "reasoning");
            item.put("summary", buildContentParts("summary_text", message.getContent()));
            return item;
        }
        if (message instanceof ChatToolCallMessage) {
            ChatToolCallMessage tcm = (ChatToolCallMessage) message;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function_call");
            if (tcm.getCallId() != null) {
                item.put("call_id", tcm.getCallId());
            }
            item.put("name", tcm.getName());
            item.put("arguments", tcm.getArgumentsText() != null ? tcm.getArgumentsText() : "");
            return item;
        }
        if (message instanceof ChatToolResponseMessage) {
            ChatToolResponseMessage trm = (ChatToolResponseMessage) message;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function_call_output");
            if (trm.getCallId() != null) {
                item.put("call_id", trm.getCallId());
            }
            item.put("output", stringifyToolOutput(trm));
            return item;
        }
        // fallback：未知消息类型视为用户输入
        assertNoNonTextParts(message, getName());
        return buildMessageItem("user", "input_text", message.getContent());
    }

    /**
     * plan 2691 Phase 2：存储型 parts → Responses wire content 数组（保序）。
     * text → {@code {"type":"input_text","text":...}}；image →
     * {@code {"type":"input_image","image_url":<url-or-data>}}（{@code detail} 有值时携带）；
     * 其余型 fail-loud（audio 等仍拒绝——plan Non-Goals）。
     */
    private List<Map<String, Object>> encodeUserContentParts(List<ContentPart> parts) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (ContentPart part : parts) {
            if (ContentPart.TYPE_TEXT.equals(part.getType())) {
                Map<String, Object> textPart = new LinkedHashMap<>();
                textPart.put("type", "input_text");
                textPart.put("text", part.getText() != null ? part.getText() : "");
                result.add(textPart);
            } else if (ContentPart.TYPE_IMAGE.equals(part.getType())) {
                Map<String, Object> imagePart = new LinkedHashMap<>();
                imagePart.put("type", "input_image");
                imagePart.put("image_url", part.getImageUrl() != null ? part.getImageUrl() : part.getData());
                if (part.getDetail() != null) {
                    imagePart.put("detail", part.getDetail());
                }
                result.add(imagePart);
            } else {
                throw new NopAiException("Responses dialect cannot encode content part of type '"
                        + part.getType() + "' inside a user message (only text/image parts are supported here).");
            }
        }
        return result;
    }

    private Map<String, Object> buildMessageItem(String role,
                                                 List<Map<String, Object>> contentParts) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "message");
        item.put("role", role);
        item.put("content", contentParts);
        return item;
    }

    private Map<String, Object> buildMessageItem(String role, String textType, String text) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "message");
        item.put("role", role);
        item.put("content", buildContentParts(textType, text));
        return item;
    }

    private List<Map<String, Object>> buildContentParts(String textType, String text) {
        List<Map<String, Object>> parts = new ArrayList<>();
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("type", textType);
        part.put("text", text != null ? text : "");
        parts.add(part);
        return parts;
    }

    /**
     * 工具结果字符串化规则（design §3.4）：{@code function_call_output.output} 是普通字符串。
     * 结构化 result 对象 → JSON 序列化；否则使用 content 文本。
     */
    private String stringifyToolOutput(ChatToolResponseMessage trm) {
        if (trm.getResult() != null) {
            return JSON.stringify(trm.getResult());
        }
        String c = trm.getContent();
        return c != null ? c : "";
    }

    @Override
    public String getRole(ChatMessage message) {
        return getBaseRole(message);
    }

    // ==================== convertToolDefinitions（工具定义 → Responses 扁平格式） ====================

    /**
     * Responses function tools 使用扁平格式（type/name/description/parameters 直接平铺），
     * 非 Chat Completions 的嵌套 {@code {type, function:{...}}} 结构。
     * 剥离 hosted tools（web_search/file_search/code_interpreter）——上游第三方不支持（design §3）。
     */
    @Override
    public List<Map<String, Object>> convertToolDefinitions(List<ChatToolDefinition> tools) {
        if (tools == null || tools.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatToolDefinition tool : tools) {
            String type = tool.getType() != null ? tool.getType() : "function";
            if (!"function".equals(type)) {
                continue;
            }
            Map<String, Object> toolMap = new LinkedHashMap<>();
            toolMap.put("type", "function");
            toolMap.put("name", tool.getName());
            if (tool.getDescription() != null) {
                toolMap.put("description", tool.getDescription());
            }
            if (tool.getParameters() != null) {
                toolMap.put("parameters", tool.getParameters());
            }
            result.add(toolMap);
        }
        return result.isEmpty() ? null : result;
    }

    // ==================== parseResponse（响应方向） ====================

    @Override
    @SuppressWarnings("unchecked")
    public ChatResponse parseResponse(String responseBody, LlmModel config) {
        if (StringHelper.isEmpty(responseBody)) {
            return ChatResponse.error("NULL_RESPONSE", "Empty response body");
        }

        Map<String, Object> responseMap = (Map<String, Object>) JSON.parse(responseBody);
        ChatResponse response = new ChatResponse();

        response.setId(getStringByPath(responseMap, "id"));
        response.setModel(getStringByPath(responseMap, "model"));

        // output[] typed items → messages（按 type 分派，保留 output 顺序）
        List<ChatMessage> messages = new ArrayList<>();
        Object outputObj = responseMap.get("output");
        if (outputObj instanceof List) {
            for (Object item : (List<?>) outputObj) {
                if (!(item instanceof Map)) {
                    continue;
                }
                Map<String, Object> itemMap = (Map<String, Object>) item;
                String itemType = (String) itemMap.get("type");
                if ("message".equals(itemType)) {
                    ChatAssistantMessage am = new ChatAssistantMessage();
                    am.setContent(extractContentText(itemMap, "content"));
                    messages.add(am);
                } else if ("reasoning".equals(itemType)) {
                    ChatReasoningMessage rm = new ChatReasoningMessage();
                    rm.setSummary(extractContentText(itemMap, "summary"));
                    messages.add(rm);
                } else if ("function_call".equals(itemType)) {
                    String callId = (String) itemMap.get("call_id");
                    String name = (String) itemMap.get("name");
                    String argsStr = (String) itemMap.get("arguments");
                    messages.add(new ChatToolCallMessage(callId, name, parseArguments(argsStr)));
                }
            }
        }
        response.setMessages(messages);

        // 顶层 status → normalizeFinishReason（completed→stop, incomplete→length）
        String status = getStringByPath(responseMap, "status");
        response.setFinishReason(normalizeFinishReason(status));

        // usage: input_tokens/output_tokens → ChatUsage
        Object usageObj = responseMap.get("usage");
        if (usageObj instanceof Map) {
            response.setUsage(parseUsageFromResponses((Map<String, Object>) usageObj));
        }

        return response;
    }

    /**
     * 从 content/summary parts 数组中提取文本（拼接所有 part 的 text 字段）。
     */
    @SuppressWarnings("unchecked")
    private String extractContentText(Map<String, Object> itemMap, String fieldName) {
        Object partsObj = itemMap.get(fieldName);
        if (!(partsObj instanceof List)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Object part : (List<?>) partsObj) {
            if (!(part instanceof Map)) {
                continue;
            }
            Map<String, Object> partMap = (Map<String, Object>) part;
            Object text = partMap.get("text");
            if (text != null) {
                sb.append(text);
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    /** plan 2691 Phase 1：text parts 拼接（OpenAiDialect concatTextParts 同构；其余型忽略）。 */
    private String concatTextParts(List<ContentPart> parts) {
        if (parts == null || parts.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (ContentPart part : parts) {
            if (ContentPart.TYPE_TEXT.equals(part.getType()) && part.getText() != null) {
                if (sb.length() > 0) {
                    sb.append("\n");
                }
                sb.append(part.getText());
            }
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    /**
     * plan 2691 Phase 1：请求侧 content parts 解析（白名单 input_text / input_image，
     * OpenAiDialect decodeContentParts :719-755 同构语义）：
     * <ul>
     *   <li>{@code input_text} → {@link ContentPart#textOf}；</li>
     *   <li>{@code input_image} → {@code image_url} 字符串（或 {@code {url, detail}} 对象）
     *       按 {@code data:} 前缀走 {@link ContentPart#imageOfData} / {@link ContentPart#imageOfUrl}；</li>
     *   <li>其余型（含响应型 output_text / summary_text / reasoning 等出现在请求通道）
     *       fail-loud（{@link NopAiException}，不静默丢弃——rule #24）。</li>
     * </ul>
     * 请求侧独立于 {@link #extractContentText}（该函数保持 text-收集语义，被响应解析通道复用，
     * 改其白名单会破坏零回归——plan 2691 review Blocker 裁定）。
     */
    /**
     * plan 2691：assistant 历史 item 解析——历史 wire part 型为 {@code output_text}/
     * {@code summary_text}（响应回放），text 收集；带图（input_image 等）显式拒绝
     * （plan 2691：assistant 带图 fail-loud）。
     */
    private List<ContentPart> decodeAssistantContentParts(List<?> wireParts) {
        List<ContentPart> result = new ArrayList<>();
        for (Object item : wireParts) {
            if (!(item instanceof Map)) {
                throw new NopAiException("Responses dialect assistant content part is not an object: " + item);
            }
            Map<String, Object> wirePart = (Map<String, Object>) item;
            String type = (String) wirePart.get("type");
            if ("output_text".equals(type) || "summary_text".equals(type) || "input_text".equals(type)) {
                result.add(ContentPart.textOf((String) wirePart.get("text")));
            } else {
                throw new NopAiException("Responses dialect cannot decode assistant content part of type '"
                        + type + "' (assistant history supports text parts only in v1; image parts "
                        + "in assistant history are explicitly rejected).");
            }
        }
        return result;
    }

    private List<ContentPart> decodeRequestContentParts(List<?> wireParts, String role) {
        List<ContentPart> result = new ArrayList<>();
        for (Object item : wireParts) {
            if (!(item instanceof Map)) {
                throw new NopAiException("Responses dialect request content part is not an object: " + item);
            }
            Map<String, Object> wirePart = (Map<String, Object>) item;
            String type = (String) wirePart.get("type");
            if ("input_text".equals(type)) {
                result.add(ContentPart.textOf((String) wirePart.get("text")));
            } else if ("input_image".equals(type)) {
                Object urlObj = wirePart.get("image_url");
                String url;
                String detail = (String) wirePart.get("detail");
                if (urlObj instanceof Map) {
                    Map<String, Object> imageUrl = (Map<String, Object>) urlObj;
                    url = (String) imageUrl.get("url");
                    if (detail == null) {
                        detail = (String) imageUrl.get("detail");
                    }
                } else {
                    url = urlObj != null ? urlObj.toString() : null;
                }
                if (url == null) {
                    throw new NopAiException("Responses dialect input_image content part carries no image_url.");
                }
                if (url.startsWith("data:")) {
                    result.add(ContentPart.imageOfData(url));
                } else {
                    result.add(ContentPart.imageOfUrl(url, detail));
                }
            } else {
                throw new NopAiException("Responses dialect cannot decode request content part of type '"
                        + type + "' in a " + role + " message (only input_text/input_image parts are supported; "
                        + "response-only types such as output_text/summary_text are invalid in requests).");
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArguments(String argsStr) {
        if (StringHelper.isEmpty(argsStr)) {
            return null;
        }
        try {
            Object parsed = JSON.parse(argsStr);
            if (parsed instanceof Map) {
                return (Map<String, Object>) parsed;
            }
        } catch (Exception ignored) {
            // 容忍模型返回的畸形 arguments JSON：留空由调用方处理
        }
        return null;
    }

    private ChatUsage parseUsageFromResponses(Map<String, Object> usageMap) {
        ChatUsage usage = new ChatUsage();
        usage.setPromptTokens(toInt(usageMap.get("input_tokens")));
        usage.setCompletionTokens(toInt(usageMap.get("output_tokens")));
        Integer total = toInt(usageMap.get("total_tokens"));
        if (total == null && usage.getPromptTokens() != null && usage.getCompletionTokens() != null) {
            total = usage.getPromptTokens() + usage.getCompletionTokens();
        }
        usage.setTotalTokens(total);
        // Plan 2303 (WI21): cache observability — the Responses usage carries
        // the cached-token count under input_tokens_details; the usage map
        // itself is the raw audit view (shared by the non-stream and stream
        // paths via this parser)
        usage.setCacheHitTokens(toInt(BeanTool.tryGetComplexProperty(usageMap, "input_tokens_details.cached_tokens")));
        usage.setRawUsage(usageMap);
        return usage;
    }


    // ==================== parseStreamChunk（流式方向） ====================

    @Override
    @SuppressWarnings("unchecked")
    public ChatStreamChunk parseStreamChunk(String data) {
        if (data == null || data.isEmpty() || "[DONE]".equals(data)) {
            return null;
        }

        Map<String, Object> eventMap = (Map<String, Object>) JSON.parse(data);
        String type = (String) eventMap.get("type");
        if (type == null) {
            return null;
        }

        ChatStreamChunk chunk = new ChatStreamChunk();

        switch (type) {
            case EVENT_RESPONSE_CREATED:
            case EVENT_RESPONSE_IN_PROGRESS: {
                Object respObj = eventMap.get("response");
                if (respObj instanceof Map) {
                    Map<String, Object> respMap = (Map<String, Object>) respObj;
                    chunk.setId((String) respMap.get("id"));
                    chunk.setModel((String) respMap.get("model"));
                }
                return chunk;
            }
            case EVENT_OUTPUT_ITEM_ADDED: {
                Integer outputIndex = toInt(eventMap.get("output_index"));
                Object itemObj = eventMap.get("item");
                if (!(itemObj instanceof Map)) {
                    return null;
                }
                Map<String, Object> itemMap = (Map<String, Object>) itemObj;
                String itemType = (String) itemMap.get("type");
                if ("function_call".equals(itemType)) {
                    chunk.setItemType(StreamItemType.tool_call);
                    chunk.setItemIndex(outputIndex);
                    chunk.setCallId((String) itemMap.get("call_id"));
                    chunk.setPhase(StreamItemPhase.ADDED);
                    chunk.setDelta((String) itemMap.get("name"));
                } else if ("reasoning".equals(itemType)) {
                    chunk.setItemType(StreamItemType.reasoning);
                    chunk.setItemIndex(outputIndex);
                    chunk.setPhase(StreamItemPhase.ADDED);
                } else {
                    // message 或其他 → text
                    chunk.setItemType(StreamItemType.text);
                    chunk.setItemIndex(outputIndex);
                    chunk.setPhase(StreamItemPhase.ADDED);
                }
                return chunk;
            }
            case EVENT_OUTPUT_TEXT_DELTA: {
                chunk.setItemType(StreamItemType.text);
                chunk.setItemIndex(toInt(eventMap.get("output_index")));
                chunk.setPhase(StreamItemPhase.DELTA);
                chunk.setDelta((String) eventMap.get("delta"));
                return chunk;
            }
            case EVENT_REASONING_SUMMARY_DELTA: {
                chunk.setItemType(StreamItemType.reasoning);
                chunk.setItemIndex(toInt(eventMap.get("output_index")));
                chunk.setPhase(StreamItemPhase.DELTA);
                chunk.setDelta((String) eventMap.get("delta"));
                return chunk;
            }
            case EVENT_FUNCTION_CALL_ARGS_DELTA: {
                chunk.setItemType(StreamItemType.tool_call);
                chunk.setItemIndex(toInt(eventMap.get("output_index")));
                chunk.setPhase(StreamItemPhase.DELTA);
                chunk.setDelta((String) eventMap.get("delta"));
                return chunk;
            }
            case EVENT_RESPONSE_COMPLETED:
            case EVENT_RESPONSE_FAILED:
            case EVENT_RESPONSE_INCOMPLETE: {
                Object respObj = eventMap.get("response");
                if (respObj instanceof Map) {
                    Map<String, Object> respMap = (Map<String, Object>) respObj;
                    chunk.setId((String) respMap.get("id"));
                    chunk.setModel((String) respMap.get("model"));
                    chunk.setFinishReason(normalizeFinishReason((String) respMap.get("status")));
                    Object usageObj = respMap.get("usage");
                    if (usageObj instanceof Map) {
                        chunk.setUsage(parseUsageFromResponses((Map<String, Object>) usageObj));
                    }
                }
                chunk.setPhase(StreamItemPhase.DONE);
                return chunk;
            }
            default:
                return null;
        }
    }

    // ==================== 反向转换：ChatResponse → Provider 响应 Map ====================

    @Override
    public Map<String, Object> buildResponse(ChatResponse response) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (response.getId() != null) {
            result.put("id", response.getId());
        }
        if (response.getModel() != null) {
            result.put("model", response.getModel());
        }

        // messages 序列 → output[] typed items
        List<Map<String, Object>> output = new ArrayList<>();
        if (response.getMessages() != null) {
            for (ChatMessage msg : response.getMessages()) {
                if (msg instanceof ChatReasoningMessage) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "reasoning");
                    item.put("summary", buildContentParts("summary_text", msg.getContent()));
                    output.add(item);
                } else if (msg instanceof ChatToolCallMessage) {
                    ChatToolCallMessage tcm = (ChatToolCallMessage) msg;
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "function_call");
                    if (tcm.getCallId() != null) {
                        item.put("call_id", tcm.getCallId());
                    }
                    item.put("name", tcm.getName());
                    item.put("arguments", tcm.getArgumentsText() != null ? tcm.getArgumentsText() : "");
                    output.add(item);
                } else if (msg instanceof ChatAssistantMessage && msg.getContent() != null) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "message");
                    item.put("role", "assistant");
                    item.put("content", buildContentParts("output_text", msg.getContent()));
                    output.add(item);
                }
            }
        }
        result.put("output", output);

        // 归一化 finish_reason → Responses status（normalizeFinishReason 的逆映射）
        if (response.getFinishReason() != null) {
            result.put("status", reverseStatus(response.getFinishReason()));
        }

        // usage → input_tokens/output_tokens/total_tokens
        if (response.getUsage() != null) {
            Map<String, Object> usage = new LinkedHashMap<>();
            if (response.getUsage().getPromptTokens() != null) {
                usage.put("input_tokens", response.getUsage().getPromptTokens());
            }
            if (response.getUsage().getCompletionTokens() != null) {
                usage.put("output_tokens", response.getUsage().getCompletionTokens());
            }
            if (response.getUsage().getTotalTokens() != null) {
                usage.put("total_tokens", response.getUsage().getTotalTokens());
            }
            result.put("usage", usage);
        }
        return result;
    }

    /**
     * 归一化 finish_reason → Responses 原生 status（parseResponse 中 normalizeFinishReason(status) 的逆映射）。
     * 归一化有损点 (a) 裁定：roundtrip 样本仅使用归一化目标值；未知值原样透传。
     */
    private static final Map<String, String> REVERSE_STATUS = buildReverse_status();

    private static Map<String, String> buildReverse_status() {
        Map<String, String> table = new java.util.HashMap<>();
        table.put("stop", "completed");
        table.put("tool_calls", "completed");
        table.put("length", "incomplete");
        table.put("content_filter", "failed");
        return java.util.Collections.unmodifiableMap(table);
    }

    private String reverseStatus(String reason) {
        // plan 2435/WI8 表驱动化：default 透传语义逐字保留（roundtrip 样本钉）
        return reverseFinishReasonByTable(reason, REVERSE_STATUS);
    }

    @Override
    public Map<String, Object> buildStreamChunk(ChatStreamChunk chunk) {
        Map<String, Object> result = new LinkedHashMap<>();
        Integer index = chunk.getItemIndex();

        if (chunk.getPhase() == StreamItemPhase.DONE) {
            // 终止信号 → response.completed（status + usage）
            Map<String, Object> response = new LinkedHashMap<>();
            if (chunk.getId() != null) {
                response.put("id", chunk.getId());
            }
            if (chunk.getModel() != null) {
                response.put("model", chunk.getModel());
            }
            if (chunk.getFinishReason() != null) {
                response.put("status", reverseStatus(chunk.getFinishReason()));
            }
            if (chunk.getUsage() != null) {
                Map<String, Object> usage = new LinkedHashMap<>();
                if (chunk.getUsage().getPromptTokens() != null) {
                    usage.put("input_tokens", chunk.getUsage().getPromptTokens());
                }
                if (chunk.getUsage().getCompletionTokens() != null) {
                    usage.put("output_tokens", chunk.getUsage().getCompletionTokens());
                }
                if (chunk.getUsage().getTotalTokens() != null) {
                    usage.put("total_tokens", chunk.getUsage().getTotalTokens());
                }
                response.put("usage", usage);
            }
            result.put("type", EVENT_RESPONSE_COMPLETED);
            result.put("response", response);
            return result;
        }

        StreamItemType type = chunk.getItemType();
        if (type == null) {
            // 无 item 载荷（id/model 元数据块）→ response.created
            Map<String, Object> response = new LinkedHashMap<>();
            if (chunk.getId() != null) {
                response.put("id", chunk.getId());
            }
            if (chunk.getModel() != null) {
                response.put("model", chunk.getModel());
            }
            result.put("type", EVENT_RESPONSE_CREATED);
            result.put("response", response);
            return result;
        }

        if (chunk.getPhase() == StreamItemPhase.ADDED) {
            Map<String, Object> item = new LinkedHashMap<>();
            if (type == StreamItemType.reasoning) {
                item.put("type", "reasoning");
                item.put("summary", new ArrayList<>());
                result.put("type", EVENT_OUTPUT_ITEM_ADDED);
            } else if (type == StreamItemType.tool_call) {
                item.put("type", "function_call");
                if (chunk.getCallId() != null) {
                    item.put("call_id", chunk.getCallId());
                }
                item.put("name", chunk.getDelta());
                item.put("arguments", "");
                result.put("type", EVENT_OUTPUT_ITEM_ADDED);
            } else {
                item.put("type", "message");
                item.put("role", "assistant");
                item.put("content", new ArrayList<>());
                result.put("type", EVENT_OUTPUT_ITEM_ADDED);
            }
            if (index != null) {
                result.put("output_index", index);
            }
            result.put("item", item);
        } else {
            // DELTA 增量事件
            if (type == StreamItemType.reasoning) {
                result.put("type", EVENT_REASONING_SUMMARY_DELTA);
            } else if (type == StreamItemType.tool_call) {
                result.put("type", EVENT_FUNCTION_CALL_ARGS_DELTA);
            } else {
                result.put("type", EVENT_OUTPUT_TEXT_DELTA);
            }
            if (index != null) {
                result.put("output_index", index);
            }
            result.put("delta", chunk.getDelta());
        }
        return result;
    }

}
