package io.nop.jq.file;

import io.nop.jq.IJsonQuery;
import io.nop.jq.JqEngine;
import io.nop.jq.file.JqFileSupport.DataFormat;
import io.nop.jq.runtime.JqRuntimeException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TestJqFileSupport {

    @Test
    void testDataFormatIdAndFromText() {
        assertEquals("json", DataFormat.JSON.id());
        assertEquals("yaml", DataFormat.YAML.id());

        assertNull(DataFormat.fromText(null));
        assertNull(DataFormat.fromText("  "));
        assertEquals(DataFormat.JSON, DataFormat.fromText("json"));
        assertEquals(DataFormat.JSON, DataFormat.fromText("JSON5"));
        assertEquals(DataFormat.YAML, DataFormat.fromText("yaml"));
        assertEquals(DataFormat.YAML, DataFormat.fromText(" yML "));
        assertThrows(JqRuntimeException.class, () -> DataFormat.fromText("xml"));
    }

    @Test
    void testDetectFormatBySuffix() {
        assertEquals(DataFormat.YAML, JqFileSupport.detectFormat("config.yaml", null));
        assertEquals(DataFormat.YAML, JqFileSupport.detectFormat("config.yml", null));
        // fileExt (not fileType) keeps DSL names like foo.orm.yaml as YAML
        assertEquals(DataFormat.YAML, JqFileSupport.detectFormat("foo.orm.yaml", null));
        assertEquals(DataFormat.JSON, JqFileSupport.detectFormat("config.json", null));
        assertEquals(DataFormat.JSON, JqFileSupport.detectFormat("config.json5", null));
        assertEquals(DataFormat.JSON, JqFileSupport.detectFormat("config.txt", null));
        assertEquals(DataFormat.JSON, JqFileSupport.detectFormat("no-extension", null));
        assertEquals(DataFormat.JSON, JqFileSupport.detectFormat(null, null));
        assertEquals(DataFormat.YAML, JqFileSupport.detectFormat("CONFIG.YAML", null));
    }

    @Test
    void testExplicitFormatOverridesSuffix() {
        assertEquals(DataFormat.JSON, JqFileSupport.detectFormat("config.yaml", "json"));
        assertEquals(DataFormat.YAML, JqFileSupport.detectFormat("config.json", "yml"));
        assertEquals(DataFormat.YAML, JqFileSupport.detectFormat(null, "yaml"));
        assertThrows(JqRuntimeException.class,
                () -> JqFileSupport.detectFormat("config.json", "xml"));
    }

    @Test
    void testParseYamlAndUpdateNestedField() {
        Object root = JqFileSupport.parse("a:\n  b: 1\nitems:\n  - 2\n", DataFormat.YAML, false);
        assertInstanceOf(Map.class, root);

        IJsonQuery query = JqEngine.compile(".a.b = 2");
        List<Object> results = query.apply(root);
        JqFileSupport.requireSingleOutput(results);

        String json = JqFileSupport.serialize(
                JqFileSupport.normalizeNumbers(results.get(0)), DataFormat.JSON);
        assertTrue(json.contains("\"b\":2"), "jq update must reach the nested YAML field: " + json);
        assertFalse(json.contains("2.0"), "updated integer must not be written as a double: " + json);
    }

    @Test
    void testParseJsonStrictAndNonStrict() {
        Object strict = JqFileSupport.parse("{\"a\":1}", DataFormat.JSON, true);
        Object nonStrict = JqFileSupport.parse("{a:1}", DataFormat.JSON, false);
        assertInstanceOf(Map.class, strict);
        assertInstanceOf(Map.class, nonStrict);
    }

    @Test
    void testSerializeJsonAndYaml() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("a", 1);

        String json = JqFileSupport.serialize(value, DataFormat.JSON);
        assertTrue(json.contains("\"a\""), json);
        assertTrue(json.contains("1"), json);

        String yaml = JqFileSupport.serialize(value, DataFormat.YAML);
        assertTrue(yaml.contains("a: 1"), yaml);
    }

    @Test
    void testNormalizeNumbers() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("integer", 1.0);
        source.put("fraction", 2.5);
        source.put("nan", Double.NaN);
        source.put("inf", Double.POSITIVE_INFINITY);
        source.put("huge", 1e30);
        source.put("list", new ArrayList<>(Arrays.asList(3.0, 4.25, Double.NEGATIVE_INFINITY)));

        Object normalized = JqFileSupport.normalizeNumbers(source);
        assertNotSame(source, normalized);
        assertInstanceOf(Map.class, normalized);

        Map<String, Object> map = (Map<String, Object>) normalized;
        assertEquals(1L, map.get("integer"));
        assertEquals(2.5, map.get("fraction"));
        assertTrue(Double.isNaN((Double) map.get("nan")));
        assertEquals(Double.POSITIVE_INFINITY, map.get("inf"));
        assertEquals(1e30, map.get("huge"));

        List<?> list = (List<?>) map.get("list");
        assertEquals(3L, list.get(0));
        assertEquals(4.25, list.get(1));
        assertEquals(Double.NEGATIVE_INFINITY, list.get(2));

        // original tree is left untouched
        assertEquals(1.0, source.get("integer"));
        assertEquals(3.0, ((List<?>) source.get("list")).get(0));
    }

    @Test
    void testRequireSingleOutput() {
        JqFileSupport.requireSingleOutput(Arrays.asList((Object) "only"));

        JqRuntimeException empty = assertThrows(JqRuntimeException.class,
                () -> JqFileSupport.requireSingleOutput(new ArrayList<>()));
        assertEquals("jq produced no output; refusing to write an empty file", empty.getMessage());

        JqRuntimeException multi = assertThrows(JqRuntimeException.class,
                () -> JqFileSupport.requireSingleOutput(Arrays.asList((Object) 1, 2)));
        assertEquals("jq produced 2 outputs; refusing to write multiple documents", multi.getMessage());
    }
}
