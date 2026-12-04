package io.nop.ib.model;

import io.nop.ib.NopIbException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit IB-A-010 pin (plan 2602 Phase 2): a model.json whose formatVersion is
 * missing or foreign must be rejected with recovery guidance — never silently
 * accepted (the version field used to be write-only).
 */
class TestModelFormatVersionGuard {

    @Test
    void missingFormatVersionIsRejected() {
        Map<String, Object> m = minimalModel();
        m.remove("formatVersion");
        NopIbException e = assertThrows(NopIbException.class, () -> IbModel.fromMap(m));
        assertTrue(e.getMessage().contains("formatVersion mismatch"), e.getMessage());
        assertTrue(e.getMessage().contains("model refresh"), e.getMessage());
    }

    @Test
    void foreignFormatVersionIsRejected() {
        Map<String, Object> m = minimalModel();
        m.put("formatVersion", "999");
        assertThrows(NopIbException.class, () -> IbModel.fromMap(m));
    }

    @Test
    void currentFormatVersionIsAccepted() {
        Map<String, Object> m = minimalModel();
        IbModel.fromMap(m); // must not throw
    }

    private static Map<String, Object> minimalModel() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("formatVersion", IbModel.FORMAT_VERSION);
        m.put("repoRoot", "/tmp/whatever");
        m.put("pomHashes", new LinkedHashMap<>());
        m.put("modules", new LinkedHashMap<>());
        return m;
    }
}
