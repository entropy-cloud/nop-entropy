package io.nop.devtools.recorder.replay;

import io.nop.devtools.recorder.lineage.LineageProducer;
import io.nop.devtools.recorder.lineage.LineageResult;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 回放期变量提取器（plan 2598 §6.3）：按 vars-lineage 记录的 responseJsonPaths
 * 从实际响应中提取新生成变量写入私有 replayScope；请求侧按 stdDataType 还原原生类型。
 */
public class ReplayVarExtractor {

    /** stepIndex 处产出的变量，从实际响应提取（路径兜底通道）。 */
    public Map<String, Object> extract(int stepIndex, LineageResult lineage, Object actualResponse) {
        Map<String, Object> extracted = new LinkedHashMap<>();
        for (LineageProducer producer : lineage.producers()) {
            if (producer.stepIndex() != stepIndex)
                continue;
            if (producer.responseJsonPaths().isEmpty())
                continue;
            for (String path : producer.responseJsonPaths()) {
                Object value = resolvePath(actualResponse, path);
                if (value != null) {
                    extracted.put(producer.varName(), value);
                    break;
                }
            }
        }
        return extracted;
    }

    /** 按 stdDataType 将变量值还原为原生 Long/Integer/Double/Boolean/String。 */
    public Object restoreType(Object value, String stdDataType) {
        if (value == null)
            return null;
        String type = stdDataType == null ? "" : stdDataType;
        if (type.equalsIgnoreCase("Long")) {
            if (value instanceof Number number)
                return number.longValue();
            return Long.valueOf(value.toString());
        }
        if (type.equalsIgnoreCase("Integer") || type.equalsIgnoreCase("INT")) {
            if (value instanceof Number number)
                return number.intValue();
            return Integer.valueOf(value.toString());
        }
        if (type.equalsIgnoreCase("Double") || type.equalsIgnoreCase("FLOAT")) {
            if (value instanceof Number number)
                return number.doubleValue();
            return Double.valueOf(value.toString());
        }
        if (type.equalsIgnoreCase("Boolean")) {
            if (value instanceof Boolean bool)
                return bool;
            return Boolean.valueOf(value.toString());
        }
        if (type.equalsIgnoreCase("String"))
            return value.toString();
        return value;
    }

    /** 数值等价解析（响应里 Long 可能回传为 String/Double）。 */
    public static boolean numericEquals(Object a, Object b) {
        BigDecimal ba = toBigDecimal(a);
        BigDecimal bb = toBigDecimal(b);
        return ba != null && bb != null && ba.compareTo(bb) == 0;
    }

    private static BigDecimal toBigDecimal(Object value) {
        try {
            if (value instanceof Number number)
                return new BigDecimal(number.toString());
            if (value instanceof String str && !str.isEmpty())
                return new BigDecimal(str);
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    /** dot/index 路径解析：data.order[0].id。 */
    @SuppressWarnings("unchecked")
    public static Object resolvePath(Object node, String path) {
        if (node == null || path == null || path.isEmpty())
            return null;
        Object current = node;
        for (String segment : path.split("\\.")) {
            if (current == null)
                return null;
            String seg = segment;
            String indexSuffix = null;
            int bracket = seg.indexOf('[');
            if (bracket >= 0) {
                indexSuffix = seg.substring(bracket + 1, seg.length() - 1);
                seg = seg.substring(0, bracket);
            }
            if (!seg.isEmpty()) {
                if (current instanceof Map<?, ?> map)
                    current = map.get(seg);
                else
                    return null;
            }
            if (indexSuffix != null) {
                if (current instanceof List<?> list)
                    current = list.get(Integer.parseInt(indexSuffix));
                else
                    return null;
            }
        }
        return current;
    }
}
