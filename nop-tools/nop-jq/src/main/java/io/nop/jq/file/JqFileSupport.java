package io.nop.jq.file;

import io.nop.commons.util.StringHelper;
import io.nop.core.lang.json.JsonTool;
import io.nop.jq.runtime.JqRuntimeException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared JSON/YAML support for nop-jq file oriented entry points. The jq engine itself stays
 * purely structural; format detection, parsing, serialization and output discipline live here
 * so that CLI and AI tool callers do not duplicate them.
 */
public final class JqFileSupport {

    private JqFileSupport() {
    }

    public enum DataFormat {
        JSON, YAML;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static DataFormat fromText(String text) {
            if (StringHelper.isBlank(text))
                return null;

            String value = text.trim().toLowerCase(Locale.ROOT);
            if ("json".equals(value) || "json5".equals(value))
                return JSON;
            if ("yaml".equals(value) || "yml".equals(value))
                return YAML;

            throw new JqRuntimeException("Unsupported data format: " + text);
        }
    }

    public static DataFormat detectFormat(String path, String explicitFormat) {
        DataFormat explicit = DataFormat.fromText(explicitFormat);
        if (explicit != null)
            return explicit;

        // use fileExt, not fileType: foo.orm.yaml must be recognized as YAML
        String ext = StringHelper.fileExt(path);
        if (ext != null && JsonTool.isYamlFileExt(ext.toLowerCase(Locale.ROOT)))
            return DataFormat.YAML;

        return DataFormat.JSON;
    }

    public static Object parse(String text, DataFormat format, boolean strict) {
        if (format == DataFormat.YAML)
            return JsonTool.parseYaml(null, text);

        return strict ? JsonTool.parse(text) : JsonTool.parseNonStrict(null, text);
    }

    public static String serialize(Object value, DataFormat format) {
        if (format == DataFormat.YAML)
            return JsonTool.serializeToYaml(value);

        return JsonTool.stringify(value);
    }

    /**
     * jq represents all numbers as double; copy the tree and turn finite integral doubles back
     * into Long so that writing an integer does not produce {@code 1.0}. Values outside the
     * long range, NaN, infinity and non-integral numbers are left untouched.
     */
    public static Object normalizeNumbers(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(entry.getKey(), normalizeNumbers(entry.getValue()));
            }
            return result;
        }

        if (value instanceof List<?> list) {
            List<Object> result = new ArrayList<>(list.size());
            for (Object item : list) {
                result.add(normalizeNumbers(item));
            }
            return result;
        }

        if (value instanceof Double d && !d.isNaN() && !d.isInfinite()) {
            double v = d.doubleValue();
            if (v == Math.rint(v) && v >= (double) Long.MIN_VALUE && v < (double) Long.MAX_VALUE) {
                return (long) v;
            }
        }

        return value;
    }

    public static void requireSingleOutput(List<Object> results) {
        if (results == null || results.isEmpty()) {
            throw new JqRuntimeException("jq produced no output; refusing to write an empty file");
        }
        if (results.size() > 1) {
            throw new JqRuntimeException("jq produced " + results.size()
                    + " outputs; refusing to write multiple documents");
        }
    }
}
