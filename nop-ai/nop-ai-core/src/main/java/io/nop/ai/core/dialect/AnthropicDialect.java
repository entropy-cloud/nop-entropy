package io.nop.ai.core.dialect;

import io.nop.ai.api.chat.ChatOptions;
import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.api.chat.ChatResponse;
import io.nop.ai.api.chat.messages.ChatAssistantMessage;
import io.nop.ai.api.chat.messages.ChatMessage;
import io.nop.ai.api.chat.messages.ChatReasoningMessage;
import io.nop.ai.api.chat.messages.ChatSystemMessage;
import io.nop.ai.api.chat.messages.ChatToolCall;
import io.nop.ai.api.chat.messages.ChatToolCallMessage;
import io.nop.ai.api.chat.messages.ContentPart;
import io.nop.ai.api.chat.messages.ChatToolResponseMessage;
import io.nop.ai.api.chat.messages.ChatToolDefinition;
import io.nop.ai.api.exceptions.NopAiException;
import io.nop.ai.api.chat.messages.ChatUserMessage;
import io.nop.ai.api.chat.messages.ChatUsage;
import io.nop.ai.core.model.LlmModel;
import io.nop.ai.core.model.LlmModelModel;
import io.nop.ai.core.model.LlmResponseModel;
import io.nop.ai.api.chat.stream.ChatStreamChunk;
import io.nop.ai.api.chat.stream.StreamItemPhase;
import io.nop.ai.api.chat.stream.StreamItemType;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.json.JSON;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.json.JsonTool;
import io.nop.http.api.client.HttpRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

import static io.nop.ai.core.NopAiCoreErrors.ERR_AI_INVALID_RESPONSE;

/**
 * Anthropic (Claude) 方言实现。
 * <p>
 * 处理 Claude API 格式：
 * <pre>
 * Request:
 * {
 *   "model": "claude-3-5-sonnet",
 *   "system": "You are a helpful assistant",
 *   "messages": [{"role": "user", "content": [{"type": "text", "text": "..."}]}],
 *   "max_tokens": 4096,
 *   "temperature": 0.7,
 *   "stream": true
 * }
 *
 * Response:
 * {
 *   "id": "msg_...",
 *   "content": [{"type": "text", "text": "..."}],
 *   "role": "assistant",
 *   "stop_reason": "end_turn",
 *   "usage": {"input_tokens": 10, "output_tokens": 20}
 * }
 * </pre>
 */
public class AnthropicDialect extends AbstractLlmDialect implements ILlmDialect {
    private static final Logger LOG = LoggerFactory.getLogger(AnthropicDialect.class);


    @Override
    public String getName() {
        return "anthropic";
    }

    @Override
    @SuppressWarnings("unchecked")
    public ChatRequest parseRequestBody(Map<String, Object> body) {
        ChatRequest request = new ChatRequest();
        List<ChatMessage> messages = new ArrayList<>();

        // 顶层 system 字段 → 首位 ChatSystemMessage（与 buildBody 的 system 分离逆向）
        Object system = body.get("system");
        if (system != null) {
            messages.add(new ChatSystemMessage(system.toString()));
        }

        List<Map<String, Object>> rawMessages = (List<Map<String, Object>>) body.get("messages");
        if (rawMessages != null) {
            for (Map<String, Object> raw : rawMessages) {
                String role = (String) raw.get("role");
                List<Map<String, Object>> blocks = (List<Map<String, Object>>) raw.get("content");
                if (blocks == null) {
                    // 极简格式：content 为纯文本（部分兼容实现）
                    if ("assistant".equals(role) || "model".equals(role)) {
                        messages.add(new ChatAssistantMessage(raw.get("content") != null
                                ? raw.get("content").toString() : null));
                    } else {
                        messages.add(new ChatUserMessage(raw.get("content") != null
                                ? raw.get("content").toString() : null));
                    }
                    continue;
                }
                // content blocks：text/thinking/tool_use/tool_result
                StringBuilder textBuilder = new StringBuilder();
                String reasoning = null;
                List<ChatToolCall> toolUses = new ArrayList<>();
                String toolResultId = null;
                StringBuilder toolResultContent = new StringBuilder();
                boolean hasToolResult = false;
                boolean hasImageBlock = false;
                for (Map<String, Object> block : blocks) {
                    if (!(block instanceof Map)) {
                        continue;
                    }
                    String type = (String) block.get("type");
                    if ("text".equals(type)) {
                        String text = block.get("text") != null ? block.get("text").toString() : null;
                        if (text != null) {
                            if (textBuilder.length() > 0) {
                                textBuilder.append("\n");
                            }
                            textBuilder.append(text);
                        }
                    } else if ("thinking".equals(type)) {
                        if (block.get("thinking") != null) {
                            if (reasoning == null) {
                                reasoning = block.get("thinking").toString();
                            } else {
                                reasoning += "\n" + block.get("thinking");
                            }
                        }
                    } else if ("tool_use".equals(type)) {
                        ChatToolCall call = new ChatToolCall();
                        call.setId((String) block.get("id"));
                        call.setName((String) block.get("name"));
                        Object input = block.get("input");
                        if (input instanceof Map) {
                            call.setArguments((Map<String, Object>) input);
                        } else if (input instanceof String) {
                            // 字符串形态（部分兼容实现）→ 解析为 Map，畸形时 fail-fast
                            call.setArguments(parseToolInput(input));
                        }
                        toolUses.add(call);
                    } else if ("tool_result".equals(type)) {
                        hasToolResult = true;
                        toolResultId = (String) block.get("tool_use_id");
                        Object content = block.get("content");
                        if (content != null) {
                            if (toolResultContent.length() > 0) {
                                toolResultContent.append("\n");
                            }
                            toolResultContent.append(content.toString());
                        }
                    } else if ("image".equals(type)) {
                        // Plan 2670 WI2: image block decode — assistant-side
                        // images are not a canonical model capability, fail loud
                        // instead of silently dropping the block (D3-3).
                        if ("assistant".equals(role) || "model".equals(role)) {
                            throw new NopAiException(
                                    "Anthropic dialect cannot decode an image content block in an assistant message"
                                            + " (image parts are only supported on user messages).");
                        }
                        hasImageBlock = true;
                    }
                }
                if (hasToolResult) {
                    // tool_result 是 user 角色的工具结果消息
                    messages.add(new ChatToolResponseMessage(toolResultId, null, toolResultContent.toString()));
                } else {
                    if (reasoning != null) {
                        messages.add(new ChatReasoningMessage(reasoning));
                    }
                    if ("assistant".equals(role) || "model".equals(role)) {
                        // convertMessage 伪影检测：ChatToolCallMessage.getContent()=arguments JSON，
                        // 与 tool_use 同发的 text block 若等于某 tool_use input 的 JSON 序列化则丢弃
                        boolean textIsToolCallArtifact = false;
                        if (textBuilder.length() > 0 && !toolUses.isEmpty()) {
                            String text = textBuilder.toString();
                            for (ChatToolCall call : toolUses) {
                                if (call.getArgumentsText() != null && call.getArgumentsText().equals(text)) {
                                    textIsToolCallArtifact = true;
                                    break;
                                }
                            }
                        }
                        if (!textIsToolCallArtifact && (toolUses.isEmpty() || textBuilder.length() > 0)) {
                            messages.add(new ChatAssistantMessage(
                                    textBuilder.length() > 0 ? textBuilder.toString() : null));
                        }
                        for (ChatToolCall call : toolUses) {
                            messages.add(ChatToolCallMessage.fromChatToolCall(call));
                        }
                    } else {
                        if (hasImageBlock) {
                            // Plan 2670 WI2 (D2): user role keeps stored parts —
                            // decode text/image blocks into ContentPart parts in
                            // block order (previously image blocks were silently dropped).
                            ChatUserMessage user = new ChatUserMessage();
                            user.setParts(decodeUserContentBlocks(blocks));
                            messages.add(user);
                        } else {
                            messages.add(new ChatUserMessage(
                                    textBuilder.length() > 0 ? textBuilder.toString() : null));
                        }
                    }
                }
            }
        }
        if (!messages.isEmpty()) {
            request.setMessages(messages);
        }

        // 顶层 options：max_tokens/temperature/top_p/top_k/stop_sequences
        ChatOptions options = new ChatOptions();
        if (body.get("max_tokens") instanceof Number) {
            options.setMaxTokens(((Number) body.get("max_tokens")).intValue());
        }
        if (body.get("temperature") instanceof Number) {
            options.setTemperature(((Number) body.get("temperature")).floatValue());
        }
        if (body.get("top_p") instanceof Number) {
            options.setTopP(((Number) body.get("top_p")).floatValue());
        }
        if (body.get("top_k") instanceof Number) {
            options.setTopK(((Number) body.get("top_k")).intValue());
        }
        if (body.get("stop_sequences") instanceof List) {
            options.setStop((List<String>) body.get("stop_sequences"));
        }
        request.setOptions(options);

        // tools：Anthropic 扁平格式（name/description/input_schema）
        List<Map<String, Object>> rawTools = (List<Map<String, Object>>) body.get("tools");
        if (rawTools != null && !rawTools.isEmpty()) {
            List<ChatToolDefinition> tools = new ArrayList<>();
            for (Map<String, Object> raw : rawTools) {
                ChatToolDefinition def = new ChatToolDefinition();
                def.setName((String) raw.get("name"));
                def.setDescription((String) raw.get("description"));
                if (raw.get("input_schema") instanceof Map) {
                    def.setParameters((Map<String, Object>) raw.get("input_schema"));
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
                httpRequest.setHeader("x-api-key", apiKey);  // Claude 使用 x-api-key
                httpRequest.setHeader("anthropic-version", "2023-06-01");
            }
        }
    }

    @Override
    public Map<String, Object> buildBody(ChatRequest request, LlmModel config,
                                          LlmModelModel modelConfig, String model, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", stream);

        // Claude 要求必须指定 max_tokens
        Integer maxTokens = resolveMaxTokens(request.getOptions(), modelConfig);
        if (maxTokens == null) {
            maxTokens = 4096; // Claude 默认值
        }
        body.put("max_tokens", maxTokens);

        ChatOptions options = request.getOptions();
        if (options != null) {
            applyOptionBindings(body, options, new LinkedHashMap<String, java.util.function.Supplier<Object>>() {{
                put("temperature", () -> options.getTemperature());
                put("top_p", () -> options.getTopP());
                put("top_k", () -> options.getTopK());
                put("stop_sequences", () -> options.getStop());
            }});

            if (options.getTools() != null && !options.getTools().isEmpty()) {
                body.put("tools", convertToolDefinitions(options.getTools()));
            }
        }

        // 分离 system 消息到单独字段；相邻同角色消息合并为单一轮（plan 2284
        // 请求侧形态修正：Anthropic 轮以 role 交替承载——assistant 轮收纳 text+
        // tool_use 块、user 轮收纳 tool_result+后续文本块，块序保持消息序）。
        List<Map<String, Object>> messages = new ArrayList<>();
        ChatMessage lastMessage = request.getLastMessage();
        Map<String, Object> currentTurn = null;
        String currentRole = null;
        Map<String, Object> turnWithLastMessage = null;
        for (ChatMessage msg : request.getMessages()) {
            if (msg instanceof io.nop.ai.api.chat.messages.ChatSystemMessage) {
                body.put("system", msg.getContent());
                continue;
            }
            String role = getRole(msg);
            if (currentTurn == null || !role.equals(currentRole)) {
                currentTurn = new LinkedHashMap<>();
                currentTurn.put("role", role);
                currentTurn.put("content", new ArrayList<Map<String, Object>>());
                messages.add(currentTurn);
                currentRole = role;
                turnWithLastMessage = null;
            }
            if (msg == lastMessage) {
                turnWithLastMessage = currentTurn;
            }
            Map<String, Object> msgMap = convertMessage(msg, modelConfig, options);
            ((List<Map<String, Object>>) currentTurn.get("content")).addAll(
                    (List<Map<String, Object>>) msgMap.get("content"));
            // Plan 2302 (WI20): the merged-turn top-level cache_control
            // retention (former providerHints passthrough) was removed —
            // breakpoints are engine-placed at the content-block level
            // (applyCacheBreakpoints), never as a turn-level key.
        }

        if (turnWithLastMessage != null && modelConfig != null) {
            applyThinkingToContentBlocks(turnWithLastMessage, modelConfig, options);
        }

        // Plan 2302 (WI20): request-side cache breakpoint engine — replaces
        // the providerHints cache_control passthrough (removed below, the
        // autonomous-WI8 top-level placement defect). Config-gated: zero
        // breakpoints = byte-identical request shape.
        applyCacheBreakpoints(body, messages, modelConfig);

        if (!messages.isEmpty()) {
            body.put("messages", messages);
        }

        return body;
    }

    /**
     * Plan 2302 (WI20): deterministic cache breakpoint placement at the
     * content-block level (the only position Anthropic accepts).
     *
     * <ul>
     *   <li>system: the string form becomes a single-element block array with
     *       the breakpoint on that block (skipped when no system key is
     *       present);</li>
     *   <li>messages: the last {@code cacheBreakpoints} non-empty turns each
     *       get the breakpoint on their last cache-control-carryable block
     *       (thinking blocks are skipped — the Anthropic contract forbids
     *       cache_control on thinking; a turn with only thinking blocks is
     *       skipped and does not count toward N).</li>
     * </ul>
     *
     * <p>Negative configuration equals off (debug log — the knob is never a
     * failure surface). Same message sequence → same breakpoint positions
     * (serialization determinism, llm-layer §3.2).
     */
    @SuppressWarnings("unchecked")
    private void applyCacheBreakpoints(Map<String, Object> body,
                                       List<Map<String, Object>> turns,
                                       LlmModelModel modelConfig) {
        int breakpoints = modelConfig != null && modelConfig.getCacheBreakpoints() != null
                ? modelConfig.getCacheBreakpoints() : 0;
        if (breakpoints <= 0) {
            if (breakpoints < 0) {
                LOG.debug("AnthropicDialect: negative cacheBreakpoints={} treated as off", breakpoints);
            }
            return;
        }

        Object systemObj = body.get("system");
        if (systemObj instanceof String && !((String) systemObj).isEmpty()) {
            Map<String, Object> systemBlock = new LinkedHashMap<>();
            systemBlock.put("type", "text");
            systemBlock.put("text", systemObj);
            systemBlock.put("cache_control", cacheControlValue(modelConfig));
            List<Map<String, Object>> systemBlocks = new ArrayList<>(1);
            systemBlocks.add(systemBlock);
            body.put("system", systemBlocks);
        }

        int placed = 0;
        for (int i = turns.size() - 1; i >= 0 && placed < breakpoints; i--) {
            List<Map<String, Object>> blocks = (List<Map<String, Object>>) turns.get(i).get("content");
            if (blocks == null || blocks.isEmpty()) {
                continue; // empty turn — skipped, does not count toward N
            }
            Map<String, Object> target = null;
            for (int b = blocks.size() - 1; b >= 0; b--) {
                Map<String, Object> block = blocks.get(b);
                if (!"thinking".equals(block.get("type"))) {
                    target = block;
                    break;
                }
            }
            if (target == null) {
                continue; // only thinking blocks — skipped, does not count
            }
            target.put("cache_control", cacheControlValue(modelConfig));
            placed++;
        }
    }

    private Map<String, Object> cacheControlValue(LlmModelModel modelConfig) {
        Map<String, Object> cacheControl = new LinkedHashMap<>();
        cacheControl.put("type", "ephemeral");
        String ttl = modelConfig.getCacheBreakpointTtl();
        if (ttl != null && !ttl.isEmpty()) {
            cacheControl.put("ttl", ttl);
        }
        return cacheControl;
    }

    @Override
    public ChatResponse parseResponse(String responseBody, LlmModel config) {
        if (StringHelper.isEmpty(responseBody)) {
            return ChatResponse.error("NULL_RESPONSE", "Empty response body");
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> responseMap = (Map<String, Object>) JSON.parse(responseBody);
        LlmResponseModel responseConfig = config.getResponse();

        ChatResponse response = new ChatResponse();

        // 解析内容块（可能包含 text, thinking, tool_use）
        StringBuilder contentBuilder = new StringBuilder();
        StringBuilder thinkingBuilder = new StringBuilder();
        List<ChatToolCall> toolCalls = new ArrayList<>();

        Object contentObj = responseMap.get("content");
        if (contentObj instanceof List) {
            for (Object block : (List<?>) contentObj) {
                if (block instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> blockMap = (Map<String, Object>) block;
                    String type = (String) blockMap.get("type");

                    if ("text".equals(type)) {
                        String text = (String) blockMap.get("text");
                        if (text != null) {
                            if (contentBuilder.length() > 0) {
                                contentBuilder.append("\n");
                            }
                            contentBuilder.append(text);
                        }
                    } else if ("thinking".equals(type)) {
                        // Extended Thinking 模式的思考内容
                        String thinking = (String) blockMap.get("thinking");
                        if (thinking != null) {
                            if (thinkingBuilder.length() > 0) {
                                thinkingBuilder.append("\n");
                            }
                            thinkingBuilder.append(thinking);
                        }
                    } else if ("tool_use".equals(type)) {
                        ChatToolCall toolCall = new ChatToolCall();
                        toolCall.setId((String) blockMap.get("id"));
                        toolCall.setName((String) blockMap.get("name"));
                        toolCall.setArguments(parseToolInput(blockMap.get("input")));
                        toolCalls.add(toolCall);
                    }
                }
            }
        }

        ChatAssistantMessage message = new ChatAssistantMessage();
        message.setContent(contentBuilder.length() > 0 ? contentBuilder.toString() : null);

        // Plan 329：单一拆分模型产出。reasoning → ChatReasoningMessage、assistant 文本 → ChatAssistantMessage、
        // 每个 tool_use block → 独立 ChatToolCallMessage。
        List<ChatMessage> messages = new ArrayList<>();
        if (thinkingBuilder.length() > 0) {
            messages.add(new ChatReasoningMessage(thinkingBuilder.toString()));
        }
        messages.add(message);
        for (ChatToolCall toolCall : toolCalls) {
            messages.add(ChatToolCallMessage.fromChatToolCall(toolCall));
        }
        response.setMessages(messages);

        // 解析元数据
        response.setId(getStringByPath(responseMap, "id"));
        response.setModel(getStringByPath(responseMap, "model"));

        // 解析结束原因
        String statusPath = responseConfig != null && responseConfig.getStatusPath() != null
                ? responseConfig.getStatusPath() : "stop_reason";
        response.setFinishReason(normalizeFinishReason(getStringByPath(responseMap, statusPath)));

        // 解析 Usage（使用基类通用方法，支持缓存 token；plan 2303/WI21 补
        // rawUsage 保留——hit/creation 由下方 Anthropic 专用字段映射承载）
        ChatUsage usage = parseUsage(responseMap, responseConfig,
                "usage.input_tokens", "usage.output_tokens", null, null, null, "usage");

        // Anthropic Prompt Caching 专用字段
        // cache_creation_input_tokens: 创建缓存时消耗的 token
        // cache_read_input_tokens: 从缓存读取的 token（缓存命中）
        Integer cacheCreationTokens = getIntByPath(responseMap, "usage.cache_creation_input_tokens");
        Integer cacheReadTokens = getIntByPath(responseMap, "usage.cache_read_input_tokens");

        // 将 Anthropic 的字段映射到通用字段
        // cache_read_input_tokens -> cacheHitTokens (缓存命中)
        // cache_creation_input_tokens -> cacheCreationTokens (创建缓存时消耗)
        if (cacheReadTokens != null) {
            usage.setCacheHitTokens(cacheReadTokens);
        }
        if (cacheCreationTokens != null) {
            usage.setCacheCreationTokens(cacheCreationTokens);
        }

        response.setUsage(usage);

        return response;
    }

    /**
     * 解析 Anthropic API tool_use 块的 input 字段。
     * <p>
     * input 的合法形态为 JSON object；部分兼容实现以 JSON 字符串形式返回 input，
     * 使用与网关/方言层一致的 String → parseMap 降级规则。
     * input 缺失或形态不符时显式抛错，避免把畸形响应静默降级为空 Map。
     */
    private Map<String, Object> parseToolInput(Object input) {
        if (input instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> inputMap = (Map<String, Object>) input;
            return inputMap;
        }

        if (input instanceof String) {
            Map<String, Object> inputMap = JsonTool.parseMap(input.toString());
            if (inputMap == null)
                throw new NopException(ERR_AI_INVALID_RESPONSE);
            return inputMap;
        }

        throw new NopException(ERR_AI_INVALID_RESPONSE);
    }

    @Override
    public ChatStreamChunk parseStreamChunk(String data) {
        if (data == null || data.isEmpty() || "[DONE]".equals(data)) {
            return null;
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> dataMap = (Map<String, Object>) JSON.parse(data);
        String eventType = (String) dataMap.get("type");

        ChatStreamChunk chunk = new ChatStreamChunk();

        switch (eventType) {
            case "message_start":
                // 消息开始，可以获取模型信息
                Object message = dataMap.get("message");
                if (message instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> messageMap = (Map<String, Object>) message;
                    chunk.setModel((String) messageMap.get("model"));
                    // Plan 2519 (裁定⑧/C3-030): message_start usage mapping —
                    // input tokens + cache creation/read tokens are announced
                    // HERE (message_delta only carries output_tokens), so the
                    // streaming usage chain gets the full picture (aligned with
                    // the non-streaming mapping).
                    Object startUsage = messageMap.get("usage");
                    if (startUsage instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> startUsageMap = (Map<String, Object>) startUsage;
                        ChatUsage chunkUsage = new ChatUsage();
                        chunkUsage.setPromptTokens(getIntByPath(startUsageMap, "input_tokens"));
                        chunkUsage.setCacheCreationTokens(getIntByPath(startUsageMap, "cache_creation_input_tokens"));
                        chunkUsage.setCacheHitTokens(getIntByPath(startUsageMap, "cache_read_input_tokens"));
                        chunk.setUsage(chunkUsage);
                    }
                }
                break;

            case "content_block_start":
                // 内容块声明（ADDED）：thinking/text/tool_use
                Object contentBlock = dataMap.get("content_block");
                Integer blockIndex = toInt(dataMap.get("index"));
                if (contentBlock instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> blockMap = (Map<String, Object>) contentBlock;
                    String blockType = (String) blockMap.get("type");
                    if ("thinking".equals(blockType)) {
                        chunk.setItemType(StreamItemType.reasoning);
                        chunk.setItemIndex(blockIndex);
                        chunk.setPhase(StreamItemPhase.ADDED);
                        chunk.setDelta((String) blockMap.get("thinking"));
                    } else if ("text".equals(blockType)) {
                        chunk.setItemType(StreamItemType.text);
                        chunk.setItemIndex(blockIndex);
                        chunk.setPhase(StreamItemPhase.ADDED);
                        chunk.setDelta((String) blockMap.get("text"));
                    } else if ("tool_use".equals(blockType)) {
                        chunk.setItemType(StreamItemType.tool_call);
                        chunk.setItemIndex(blockIndex);
                        chunk.setCallId((String) blockMap.get("id"));
                        chunk.setPhase(StreamItemPhase.ADDED);
                        chunk.setDelta((String) blockMap.get("name"));
                    }
                }
                break;

            case "content_block_delta":
                // 内容增量（DELTA）
                Object delta = dataMap.get("delta");
                Integer deltaIndex = toInt(dataMap.get("index"));
                if (delta instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> deltaMap = (Map<String, Object>) delta;
                    String deltaType = (String) deltaMap.get("type");
                    if ("text_delta".equals(deltaType)) {
                        chunk.setItemType(StreamItemType.text);
                        chunk.setItemIndex(deltaIndex);
                        chunk.setPhase(StreamItemPhase.DELTA);
                        chunk.setDelta((String) deltaMap.get("text"));
                    } else if ("thinking_delta".equals(deltaType)) {
                        chunk.setItemType(StreamItemType.reasoning);
                        chunk.setItemIndex(deltaIndex);
                        chunk.setPhase(StreamItemPhase.DELTA);
                        chunk.setDelta((String) deltaMap.get("thinking"));
                    } else if ("input_json_delta".equals(deltaType)) {
                        // 工具调用参数增量（partial_json）
                        String partialJson = (String) deltaMap.get("partial_json");
                        if (partialJson != null) {
                            chunk.setItemType(StreamItemType.tool_call);
                            chunk.setItemIndex(deltaIndex);
                            chunk.setPhase(StreamItemPhase.DELTA);
                            chunk.setDelta(partialJson);
                        }
                    }
                }
                break;

            case "content_block_stop":
                // 内容块结束：无 payload，跳过（item 收尾由 message_stop 的 DONE 标记）
                break;

            case "message_delta":
                // 消息增量，包含停止原因和 usage
                Object usage = dataMap.get("usage");
                if (usage instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> usageMap = (Map<String, Object>) usage;
                    ChatUsage chunkUsage = new ChatUsage();
                    chunkUsage.setPromptTokens(getIntByPath(usageMap, "input_tokens"));
                    chunkUsage.setCompletionTokens(getIntByPath(usageMap, "output_tokens"));
                    chunkUsage.setCacheHitTokens(getIntByPath(usageMap, "cache_read_input_tokens"));
                    chunkUsage.setCacheCreationTokens(getIntByPath(usageMap, "cache_creation_input_tokens"));
                    chunk.setUsage(chunkUsage);
                }
                Object deltaObj = dataMap.get("delta");
                if (deltaObj instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> deltaMap = (Map<String, Object>) deltaObj;
                    String stopReason = (String) deltaMap.get("stop_reason");
                    if (stopReason != null) {
                        chunk.setPhase(StreamItemPhase.DONE);
                        chunk.setFinishReason(normalizeFinishReason(stopReason));
                    }
                }
                break;

            case "message_stop":
                // 消息结束
                chunk.setPhase(StreamItemPhase.DONE);
                chunk.setFinishReason("stop");
                break;

            case "ping":
                // 心跳消息，忽略
                return null;

            case "error":
                // Plan 2519 (裁定⑧/C3-032): typed in-band error chunk — the
                // old shape rendered the error as a "[ERROR] ..." text DELTA,
                // polluting the assistant content. The typed chunk carries the
                // error explicitly (no text payload) and stays a well-formed
                // terminal chunk for base-class consumers.
                Object error = dataMap.get("error");
                if (error instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> errorMap = (Map<String, Object>) error;
                    String errorType = (String) errorMap.get("type");
                    String errorMsg = (String) errorMap.get("message");
                    if (errorMsg == null) {
                        errorMsg = errorMap.toString();
                    }
                    return new DialectErrorChunk(errorType, errorMsg);
                }
                return new DialectErrorChunk(null, String.valueOf(dataMap));
        }

        return chunk;
    }


    @Override
    public Map<String, Object> convertMessage(ChatMessage message, LlmModelModel modelConfig,
                                               ChatOptions options) {
        Map<String, Object> msgMap = new LinkedHashMap<>();

        msgMap.put("role", getRole(message));

        List<Map<String, Object>> contentBlocks = new ArrayList<>();

        if (message instanceof ChatToolResponseMessage) {
            // plan 2284 请求侧形态修正：tool_result 块先于同轮文本块（Anthropic
            // 契约要求 tool_result 位于 user 轮前部）；工具输出内容仅承载于
            // tool_result 块——不再重复产出携带同一文本的 text 块（旧形态双份内容）。
            ChatToolResponseMessage toolMsg = (ChatToolResponseMessage) message;
            Map<String, Object> toolResultBlock = new LinkedHashMap<>();
            toolResultBlock.put("type", "tool_result");
            toolResultBlock.put("tool_use_id", toolMsg.getCallId());
            toolResultBlock.put("content", toolMsg.getContent());
            contentBlocks.add(toolResultBlock);
        } else if (message instanceof ChatToolCallMessage) {
            // plan 2284：仅产出 tool_use 块——getContent()（arguments JSON）是
            // 寄居伪影，参数已由 tool_use.input 承载，不再重复产出 text 块
            // （旧伪影在 parse 侧已有等值丢弃兜底，此处源头清除保证合并轮 roundtrip 等价）。
            ChatToolCallMessage toolCallMsg = (ChatToolCallMessage) message;
            Map<String, Object> toolBlock = new LinkedHashMap<>();
            toolBlock.put("type", "tool_use");
            toolBlock.put("id", toolCallMsg.getCallId());
            toolBlock.put("name", toolCallMsg.getName());
            toolBlock.put("input", toolCallMsg.getArguments());
            contentBlocks.add(toolBlock);
        } else if (message instanceof ChatReasoningMessage) {
            // P1-6.7-002 (Anthropic, the 4th dialect): reasoning is carried by
            // the thinking block ONLY. Emitting a text block with the same
            // getContent() first (the old fall-through branch) double-emitted
            // the reasoning payload in the request body.
            Map<String, Object> thinkingBlock = new LinkedHashMap<>();
            thinkingBlock.put("type", "thinking");
            thinkingBlock.put("thinking", message.getContent());
            contentBlocks.add(thinkingBlock);
        } else {
            // Plan 2670 WI2 (D3-2): parts-first, String fallback. Parts present ->
            // encode each part as a content block (text -> text block, image ->
            // image source block); empty parts keep today's getContent() text
            // block path verbatim (zero regression).
            List<ContentPart> parts = message.getParts();
            if (parts != null && !parts.isEmpty()) {
                for (ContentPart part : parts) {
                    contentBlocks.add(encodeContentPart(part));
                }
            } else {
                String textContent = message.getContent();
                if (textContent != null && !textContent.isEmpty()) {
                    Map<String, Object> textBlock = new LinkedHashMap<>();
                    textBlock.put("type", "text");
                    textBlock.put("text", textContent);
                    contentBlocks.add(textBlock);
                }
            }
        }

        // Plan 2302 (WI20): the providerHints cache_control passthrough was
        // removed — a top-level message-map key is not a position Anthropic
        // accepts (the autonomous-WI8 placement defect). Cache breakpoints
        // are engine-constructed at the content-block level
        // (applyCacheBreakpoints, model-config gated).
        msgMap.put("content", contentBlocks);
        return msgMap;
    }

    @SuppressWarnings("unchecked")
    private void applyThinkingToContentBlocks(Map<String, Object> msgMap,
                                               LlmModelModel modelConfig, ChatOptions options) {
        List<Map<String, Object>> contentBlocks = (List<Map<String, Object>>) msgMap.get("content");
        if (contentBlocks != null) {
            for (Map<String, Object> block : contentBlocks) {
                if ("text".equals(block.get("type"))) {
                    String text = (String) block.get("text");
                    block.put("text", applyThinkingPrompt(text, modelConfig, options));
                    break;
                }
            }
        }
    }

    // ==================== parts 编解码（plan 2670 WI2 Phase A） ====================

    /**
     * 单个 ContentPart → Anthropic wire content block。text → text block，
     * image → image source block（URL source 或 base64 source）。其余 part 型
     * （audio / reasoning / tool_call / tool_result 作为消息内 part 出现）不在
     * 本方言消息级编码面内，fail-loud（D3-3）。
     */
    private Map<String, Object> encodeContentPart(ContentPart part) {
        if (ContentPart.TYPE_TEXT.equals(part.getType())) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "text");
            block.put("text", part.getText() != null ? part.getText() : "");
            return block;
        }
        if (ContentPart.TYPE_IMAGE.equals(part.getType())) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "image");
            block.put("source", encodeImageSource(part));
            return block;
        }
        throw new NopAiException("Anthropic dialect cannot encode content part of type '"
                + part.getType() + "' inside a message (only text/image parts are supported here).");
    }

    private Map<String, Object> encodeImageSource(ContentPart part) {
        Map<String, Object> source = new LinkedHashMap<>();
        if (part.getImageUrl() != null && !part.getImageUrl().isEmpty()) {
            source.put("type", "url");
            source.put("url", part.getImageUrl());
            return source;
        }
        String data = part.getData();
        if (data == null || data.isEmpty()) {
            throw new NopAiException(
                    "Anthropic dialect image content part carries neither imageUrl nor data.");
        }
        // data URL 形态（data:<media_type>;base64,<payload>）→ base64 source；
        // 非 data URL 形态 fail-loud，避免猜测 media type 静默错编。
        if (!data.startsWith("data:")) {
            throw new NopAiException(
                    "Anthropic dialect image data must be a data URL of the form"
                            + " 'data:<media_type>;base64,<payload>' for base64 encoding.");
        }
        int semi = data.indexOf(';');
        int comma = data.indexOf(',');
        if (semi < 0 || comma < semi || !data.regionMatches(semi + 1, "base64,", 0, "base64,".length())) {
            throw new NopAiException(
                    "Anthropic dialect image data URL is malformed (expected 'data:<media_type>;base64,<payload>').");
        }
        source.put("type", "base64");
        source.put("media_type", data.substring("data:".length(), semi));
        source.put("data", data.substring(comma + 1));
        return source;
    }

    /**
     * Anthropic user 轮 content blocks → ContentPart 列表（按 block 序，text + image；
     * thinking/tool_use/tool_result 由既有结构化路径处理，不进入 parts 视图）。
     */
    @SuppressWarnings("unchecked")
    private List<ContentPart> decodeUserContentBlocks(List<Map<String, Object>> blocks) {
        List<ContentPart> parts = new ArrayList<>();
        for (Map<String, Object> block : blocks) {
            String type = (String) block.get("type");
            if ("text".equals(type)) {
                String text = block.get("text") != null ? block.get("text").toString() : null;
                if (text != null) {
                    parts.add(ContentPart.textOf(text));
                }
            } else if ("image".equals(type)) {
                Object sourceObj = block.get("source");
                if (!(sourceObj instanceof Map)) {
                    throw new NopAiException(
                            "Anthropic dialect image content block carries no source object.");
                }
                Map<String, Object> source = (Map<String, Object>) sourceObj;
                String sourceType = (String) source.get("type");
                if ("url".equals(sourceType)) {
                    parts.add(ContentPart.imageOfUrl((String) source.get("url"), null));
                } else if ("base64".equals(sourceType)) {
                    String mediaType = (String) source.get("media_type");
                    String data = (String) source.get("data");
                    parts.add(ContentPart.imageOfData("data:" + mediaType + ";base64," + data));
                } else {
                    throw new NopAiException("Anthropic dialect cannot decode image source type '"
                            + sourceType + "' (only url/base64 sources are supported).");
                }
            }
        }
        return parts;
    }

    @Override
    public String getRole(ChatMessage message) {
        if (message instanceof ChatToolResponseMessage) {
            // Anthropic Messages API 只接受 user/assistant 两种角色：tool_result
            // 搭载于 tool_use 之后紧跟的 user 轮（plan 2284 请求侧形态修正）
            return "user";
        }
        String role = getBaseRole(message);
        // P1-6.7-001（plan 2399）：Anthropic Messages API 请求侧只接受 user/assistant
        // （model 仅出现在响应侧）——assistant→model 映射使多轮对话第二轮起必 400。
        return role;
    }

    /**
     * 转换工具定义为 Anthropic 格式
     * <p>
     * Anthropic 使用 input_schema 而不是 parameters：
     * <pre>
     * {
     *   "name": "get_weather",
     *   "description": "获取天气",
     *   "input_schema": {
     *     "type": "object",
     *     "properties": {...}
     *   }
     * }
     * </pre>
     */
    @Override
    public List<Map<String, Object>> convertToolDefinitions(List<ChatToolDefinition> tools) {
        if (tools == null || tools.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (ChatToolDefinition tool : tools) {
            Map<String, Object> toolMap = new LinkedHashMap<>();
            toolMap.put("name", tool.getName());
            toolMap.put("description", tool.getDescription());
            // Anthropic 使用 input_schema 而不是 parameters
            if (tool.getParameters() != null) {
                toolMap.put("input_schema", tool.getParameters());
            }
            result.add(toolMap);
        }
        return result;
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
        result.put("role", "assistant");

        // messages 序列 → content blocks（reasoning→thinking / assistant→text / tool_call→tool_use）
        List<Map<String, Object>> blocks = new ArrayList<>();
        if (response.getMessages() != null) {
            for (ChatMessage msg : response.getMessages()) {
                if (msg instanceof ChatReasoningMessage) {
                    Map<String, Object> block = new LinkedHashMap<>();
                    block.put("type", "thinking");
                    block.put("thinking", msg.getContent());
                    blocks.add(block);
                } else if (msg instanceof ChatToolCallMessage) {
                    ChatToolCallMessage tcm = (ChatToolCallMessage) msg;
                    Map<String, Object> block = new LinkedHashMap<>();
                    block.put("type", "tool_use");
                    if (tcm.getCallId() != null) {
                        block.put("id", tcm.getCallId());
                    }
                    block.put("name", tcm.getName());
                    if (tcm.getArguments() != null) {
                        block.put("input", tcm.getArguments());
                    }
                    blocks.add(block);
                } else if (msg instanceof ChatAssistantMessage && msg.getContent() != null) {
                    Map<String, Object> block = new LinkedHashMap<>();
                    block.put("type", "text");
                    block.put("text", msg.getContent());
                    blocks.add(block);
                }
            }
        }
        result.put("content", blocks);

        // finish_reason（归一化值）→ Anthropic 原生 stop_reason
        if (response.getFinishReason() != null) {
            result.put("stop_reason", reverseFinishReason(response.getFinishReason()));
        }

        // usage → Anthropic usage（含 cache 字段）
        if (response.getUsage() != null) {
            Map<String, Object> usage = new LinkedHashMap<>();
            if (response.getUsage().getPromptTokens() != null) {
                usage.put("input_tokens", response.getUsage().getPromptTokens());
            }
            if (response.getUsage().getCompletionTokens() != null) {
                usage.put("output_tokens", response.getUsage().getCompletionTokens());
            }
            if (response.getUsage().getCacheCreationTokens() != null) {
                usage.put("cache_creation_input_tokens", response.getUsage().getCacheCreationTokens());
            }
            if (response.getUsage().getCacheHitTokens() != null) {
                usage.put("cache_read_input_tokens", response.getUsage().getCacheHitTokens());
            }
            result.put("usage", usage);
        }
        return result;
    }

    /**
     * 归一化 finish_reason → Anthropic 原生 stop_reason（normalizeFinishReason 的逆映射）。
     * 归一化有损点 (a) 裁定：roundtrip 样本仅使用归一化目标值；未知值原样透传。
     */
    private static final Map<String, String> REVERSE_FINISH_REASON = buildReverse_finish_reason();

    private static Map<String, String> buildReverse_finish_reason() {
        Map<String, String> table = new java.util.HashMap<>();
        table.put("stop", "end_turn");
        table.put("length", "max_tokens");
        table.put("tool_calls", "tool_use");
        return java.util.Collections.unmodifiableMap(table);
    }

    private String reverseFinishReason(String reason) {
        // plan 2435/WI8 表驱动化：default 透传语义逐字保留（roundtrip 样本钉）
        return reverseFinishReasonByTable(reason, REVERSE_FINISH_REASON);
    }

    @Override
    public Map<String, Object> buildStreamChunk(ChatStreamChunk chunk) {
        Map<String, Object> result = new LinkedHashMap<>();
        Integer index = chunk.getItemIndex() != null ? chunk.getItemIndex() : 0;

        StreamItemType type = chunk.getItemType();
        if (type == StreamItemType.text) {
            if (chunk.getPhase() == StreamItemPhase.ADDED) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "text");
                block.put("text", chunk.getDelta());
                result.put("type", "content_block_start");
                result.put("index", index);
                result.put("content_block", block);
            } else {
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("type", "text_delta");
                if (chunk.getDelta() != null) {
                    delta.put("text", chunk.getDelta());
                }
                result.put("type", "content_block_delta");
                result.put("index", index);
                result.put("delta", delta);
            }
        } else if (type == StreamItemType.reasoning) {
            if (chunk.getPhase() == StreamItemPhase.ADDED) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "thinking");
                block.put("thinking", chunk.getDelta());
                result.put("type", "content_block_start");
                result.put("index", index);
                result.put("content_block", block);
            } else {
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("type", "thinking_delta");
                if (chunk.getDelta() != null) {
                    delta.put("thinking", chunk.getDelta());
                }
                result.put("type", "content_block_delta");
                result.put("index", index);
                result.put("delta", delta);
            }
        } else if (type == StreamItemType.tool_call) {
            if (chunk.getPhase() == StreamItemPhase.ADDED) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "tool_use");
                if (chunk.getCallId() != null) {
                    block.put("id", chunk.getCallId());
                }
                block.put("name", chunk.getDelta());
                result.put("type", "content_block_start");
                result.put("index", index);
                result.put("content_block", block);
            } else {
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("type", "input_json_delta");
                if (chunk.getDelta() != null) {
                    delta.put("partial_json", chunk.getDelta());
                }
                result.put("type", "content_block_delta");
                result.put("index", index);
                result.put("delta", delta);
            }
        } else if (chunk.getPhase() == StreamItemPhase.DONE) {
            // 终止信号 → message_delta（stop_reason + usage）
            Map<String, Object> delta = new LinkedHashMap<>();
            if (chunk.getFinishReason() != null) {
                delta.put("stop_reason", reverseFinishReason(chunk.getFinishReason()));
            }
            result.put("type", "message_delta");
            result.put("delta", delta);
            if (chunk.getUsage() != null) {
                Map<String, Object> usage = new LinkedHashMap<>();
                if (chunk.getUsage().getPromptTokens() != null) {
                    usage.put("input_tokens", chunk.getUsage().getPromptTokens());
                }
                if (chunk.getUsage().getCompletionTokens() != null) {
                    usage.put("output_tokens", chunk.getUsage().getCompletionTokens());
                }
                if (chunk.getUsage().getCacheHitTokens() != null) {
                    usage.put("cache_read_input_tokens", chunk.getUsage().getCacheHitTokens());
                }
                if (chunk.getUsage().getCacheCreationTokens() != null) {
                    usage.put("cache_creation_input_tokens", chunk.getUsage().getCacheCreationTokens());
                }
                result.put("usage", usage);
            }
        } else {
            // 无 item 载荷（id/model 元数据块）→ message_start
            Map<String, Object> message = new LinkedHashMap<>();
            if (chunk.getId() != null) {
                message.put("id", chunk.getId());
            }
            if (chunk.getModel() != null) {
                message.put("model", chunk.getModel());
            }
            result.put("type", "message_start");
            result.put("message", message);
        }
        return result;
    }
}
