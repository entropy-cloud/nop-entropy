package io.nop.ib.json;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestJsonIn {

    @Test
    void singleDocumentReturnsScalarValue() {
        Object v = JsonIn.silentParseSequence("{\"a\":1}");
        assertTrue(v instanceof Map);
        assertEquals(1, ((Map<?, ?>) v).get("a"));
    }

    @Test
    void multiDocumentSequenceReturnsArray() {
        Object v = JsonIn.silentParseSequence("{\"a\":1} {\"b\":2}");
        assertTrue(v instanceof List, "multi-doc sequence must return a list (audit F-part3-01)");
        List<?> list = (List<?>) v;
        assertEquals(2, list.size());
        assertEquals(1, ((Map<?, ?>) list.get(0)).get("a"));
        assertEquals(2, ((Map<?, ?>) list.get(1)).get("b"));
    }

    @Test
    void multiDocumentNewlineSeparated() {
        Object v = JsonIn.silentParseSequence("{\"a\":1}\n{\"b\":2}\n{\"c\":3}\n");
        assertTrue(v instanceof List);
        assertEquals(3, ((List<?>) v).size());
        assertNotNull(((List<?>) v).get(2));
    }

    @Test
    @SuppressWarnings("unchecked")
    void multiDocStringsWithEscapedNewlines() {
        Object v = JsonIn.silentParseSequence("{\"a\":\"x\\ny\"} {\"b\":\"z\"}");
        assertTrue(v instanceof List);
        List<Map<String, Object>> list = (List<Map<String, Object>>) v;
        assertEquals(2, list.size());
        assertEquals("x\ny", list.get(0).get("a"));
    }

    @Test
    void emptyInputReturnsNull() {
        assertNull(JsonIn.silentParseSequence(""));
        assertNull(JsonIn.silentParseSequence("   \n  "));
    }

    @Test
    void malformedTrailingSegmentReturnsNull() {
        assertNull(JsonIn.silentParseSequence("{\"a\":1} not-json"));
        assertNull(JsonIn.silentParseSequence("{\"a\":"));
    }

    @Test
    void plainSilentParseStillParsesSingleDocument() {
        Object v = JsonIn.silentParse("nope {\"a\":1}");
        assertNull(v, "silentParse must stay strict for malformed input");
        assertNotNull(JsonIn.silentParse("{\"a\":1}"));
    }
}
