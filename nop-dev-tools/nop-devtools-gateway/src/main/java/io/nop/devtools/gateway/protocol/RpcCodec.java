/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.protocol;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID;

/**
 * M0 RPC envelope 编解码（plan 2594 Phase 1）：入站消息按 rpc-envelope schema 校验
 * 后路由；出站 response/event 构造保证 schema 合规。协议变更必须回 flux 仓库 M0
 * schema 两端同步（M0 红线）。
 */
public final class RpcCodec {
    public static final String RPC_ENVELOPE = "rpc-envelope.schema.json";
    public static final String INTERCEPT_FRAME = "intercept-frame.schema.json";
    public static final String METHODS = "methods.schema.json";
    public static final String SCREENSHOT_RESULT = "screenshot-result.schema.json";
    public static final String DEV_SESSION = "dev-session.schema.json";
    public static final String VISUAL_BASELINE = "visual-baseline.schema.json";

    private RpcCodec() {
    }

    /** 解析入站 RPC 请求（{id, method, params?}），schema 违例抛 ERR_DEVTOOLS_PROTOCOL_INVALID。 */
    public static Map<String, Object> parseRequest(String text) {
        Map<String, Object> message = parseObject(text);
        requireValid(message, RPC_ENVELOPE, "definitions/rpcRequest");
        return message;
    }

    public static Map<String, Object> parseObject(String text) {
        try {
            return JsonTool.parseMap(text);
        } catch (Exception e) {
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("detail", "invalid JSON: " + e.getMessage());
        }
    }

    /** 校验实例对 schema 定义（{file}#/{pointer}，pointer 形如 definitions/<name>，或整个文件）的合规性。 */
    public static void requireValid(Object instance, String schemaFile, String definitionPointer) {
        Map<String, Object> schema = definitionPointer == null ? ProtocolSchemas.load(schemaFile)
                : ProtocolSchemas.resolve(schemaFile + "#/" + definitionPointer);
        List<String> errors = ProtocolSchemas.validator().validate(instance, schema);
        if (!errors.isEmpty()) {
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("detail", String.join("; ", errors));
        }
    }

    public static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String str) || str.isEmpty())
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID)
                    .param("detail", "missing or non-string field " + key);
        return str;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> requireParams(Map<String, Object> request) {
        Object params = request.get("params");
        if (!(params instanceof Map)) {
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("detail", "missing params object");
        }
        return (Map<String, Object>) params;
    }

    public static String responseResult(String id, Object result) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("id", id);
        response.put("result", result);
        requireValid(response, RPC_ENVELOPE, "definitions/rpcResponse");
        return JsonTool.stringify(response);
    }

    public static String responseError(String id, String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("id", id);
        response.put("error", error);
        requireValid(response, RPC_ENVELOPE, "definitions/rpcResponse");
        return JsonTool.stringify(response);
    }

    public static String event(String event, Map<String, Object> payload) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("event", event);
        frame.put("payload", payload);
        requireValid(frame, RPC_ENVELOPE, "definitions/rpcEvent");
        return JsonTool.stringify(frame);
    }
}
