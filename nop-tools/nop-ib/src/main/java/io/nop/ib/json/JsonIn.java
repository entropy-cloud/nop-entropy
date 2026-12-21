package io.nop.ib.json;

import io.nop.api.core.util.SourceLocation;
import io.nop.commons.text.tokenizer.TextScanner;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.json.parse.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin delegate over the platform JSON stack (analysis
 * 2026-11-22-nop-ib-nop-git-platform-reuse): the hand-rolled parser this class
 * used to contain was a full duplicate of nop-core's JsonTool/JsonParser —
 * including its own surrogate-pair and escape handling — with zero behavioral
 * difference that ib relies on. Public surface kept stable (ib call sites
 * unchanged); NopIbJsonException kept as a marker for callers that catch it,
 * now thrown for shape mismatches only (JsonTool raises NopException itself).
 */
public final class JsonIn {
    private JsonIn() {
    }

    public static Object parse(String text) {
        try {
            return JsonTool.parse(text);
        } catch (Exception e) {
            // ib's error contract (exit 3 usage/config errors) keys off
            // NopIbJsonException; preserve original cause (DF-17 / ARCH-06).
            throw new NopIbJsonException(e.getMessage() == null ? "malformed JSON" : e.getMessage(), e);
        }
    }

    /** Convenience: parse and require a top-level object. */
    public static Map<String, Object> asMapOrEmpty(Object parsed) {
        if (parsed == null)
            return new LinkedHashMap<>();
        if (!(parsed instanceof Map))
            throw new NopIbJsonException("expected JSON object at top level");
        return JsonOut.asMap(parsed);
    }

    public static Map<String, Object> readAsMap(String text) {
        return asMapOrEmpty(parse(text));
    }

    /** Parse or return null on any malformed input (best-effort payload extraction). */
    public static Object silentParse(String text) {
        try {
            return parse(text);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Wave 10 service payload: CLI output is a whitespace-separated sequence of
     * JSON documents (NDJSON as emitted by JsonOut, strings escape-encoding newlines). Parses all
     * consecutive values via the platform JsonParser (checkEndAfterParse=false,
     * one scanner reused across values, a fresh parser per document —
     * parser/handler reuse corrupts the second document); returns a single
     * value when one, a list otherwise, null when any segment is malformed.
     */
    public static Object silentParseSequence(String text) {
        try {
            TextScanner sc = TextScanner.fromString(SourceLocation.UNKNOWN, text);
            List<Object> values = new ArrayList<>();
            while (!sc.isEnd()) {
                // a fresh parser/handler per document: reusing one across
                // documents makes the second parseJsonDoc throw and the
                // whole sequence collapse to null (audit F-part3-01)
                values.add(new JsonParser().checkEndAfterParse(false).parseJsonDoc(sc));
            }
            if (values.isEmpty())
                return null;
            return values.size() == 1 ? values.get(0) : values;
        } catch (Exception e) {
            // 非契约失败是预期路径：非 --json 的 CLI 输出（人类可读文本）到达
            // jobSnapshot 时必然解析失败并按 raw string 返回。不区分时每个此类
            // job 都会在服务日志打一大段 readerState 异常——只在输入看起来像
            // JSON 却解析失败时记录简短原因。
            String trimmed = text == null ? "" : text.trim();
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                String reason = e.toString();
                if (reason.length() > 200)
                    reason = reason.substring(0, 200);
                System.err.println("JsonIn.silentParseSequence failed: " + reason);
            }
            return null;
        }
    }

    public static class NopIbJsonException extends io.nop.ib.NopIbException {
        public NopIbJsonException(String message) {
            super(message);
        }

        public NopIbJsonException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
