/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.protocol;

import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M0 协议 Java 符合性测试（plan 2594 Phase 1，M0 验收 Java 半边）：以 flux 仓库
 * packages/nop-debugger/protocol/fixtures.json 共享语料（快照入本仓 test resources）
 * 逐 fixture 校验——有效样本全部通过、无效样本逐一被拒（正反双向判别）。
 */
class TestProtocolConformance {
    private final Map<String, Object> fixtures = ProtocolSchemas.load("fixtures.json");

    @Test
    void missingSchemaResourceFailsExplicitly() {
        // P2 triage F-09：资源缺失显式模块错误码并携带文件名（原实现 NPE 且不带文件名）
        NopException error = assertThrows(NopException.class,
                () -> ProtocolSchemas.load("no-such.schema.json"));
        assertEquals("no-such.schema.json", error.getParam("file"));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> samples() {
        return (List<Map<String, Object>>) fixtures.get("samples");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> schemaOf(Map<String, Object> sample) {
        return ProtocolSchemas.resolve((String) sample.get("schema"));
    }

    @Test
    void allValidSamplesPass() {
        int total = 0;
        for (Map<String, Object> sample : samples()) {
            Map<String, Object> schema = schemaOf(sample);
            for (Object valid : (List<Object>) sample.get("valid")) {
                List<String> errors = ProtocolSchemas.validator().validate(valid, schema);
                assertTrue(errors.isEmpty(), sample.get("name") + " valid sample rejected: " + errors);
                total++;
            }
        }
        assertTrue(total >= 15, "expected >=15 valid fixtures, got " + total);
    }

    @Test
    void allInvalidSamplesRejected() {
        int total = 0;
        for (Map<String, Object> sample : samples()) {
            Map<String, Object> schema = schemaOf(sample);
            for (Map<String, Object> invalid : (List<Map<String, Object>>) sample.get("invalid")) {
                Object instance = invalid.get("sample");
                List<String> errors = ProtocolSchemas.validator().validate(instance, schema);
                assertTrue(!errors.isEmpty(),
                        sample.get("name") + " invalid sample NOT rejected: " + invalid.get("reason"));
                total++;
            }
        }
        assertTrue(total >= 21, "expected >=21 invalid fixtures, got " + total);
    }

    @Test
    void codecRoundTripPreservesEnvelope() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", "req-1");
        request.put("method", "session.attach");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("sessionId", "s-1");
        params.put("appVersion", "1.0.0");
        request.put("params", params);
        String text = JsonStringHelper.stringify(request);
        Map<String, Object> parsed = RpcCodec.parseRequest(text);
        assertEquals("session.attach", parsed.get("method"));
    }

    @Test
    void codecRejectsSchemaViolatingRequest() {
        // fixtures rpc-request-attach invalid #1：缺 method
        assertThrows(NopException.class, () -> RpcCodec.parseRequest("{\"id\":\"req-3\"}"));
        // 未知额外字段（additionalProperties:false）
        assertThrows(NopException.class, () -> RpcCodec.parseRequest(
                "{\"id\":\"req-9\",\"method\":\"session.attach\",\"bogus\":1}"));
    }

    @Test
    void codecBuildsSchemaCompliantResponses() {
        String ok = RpcCodec.responseResult("req-1", java.util.Map.of("ok", true));
        assertTrue(ok.contains("\"result\""));
        String err = RpcCodec.responseError("req-2", "nop.err.devtools.test", "boom");
        assertTrue(err.contains("\"error\""));
        String event = RpcCodec.event("log.appended", java.util.Map.of("n", 1));
        assertTrue(event.contains("\"event\""));
    }

    private static class JsonStringHelper {
        static String stringify(Object value) {
            return io.nop.core.lang.json.JsonTool.stringify(value);
        }
    }
}
