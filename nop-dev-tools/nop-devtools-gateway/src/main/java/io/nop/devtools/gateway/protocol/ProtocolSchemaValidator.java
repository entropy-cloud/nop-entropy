/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.protocol;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * M0 冻结协议的 JSON Schema 校验子集（plan 2594 Phase 1，审查 F6 裁决：手写校验、
 * 不引第三方 validator）。仅实现 M0 schema 实际使用的 keyword 面：type / properties /
 * required / additionalProperties:false / enum / const / oneOf / $ref（file#/defs 指针）/
 * minLength / minItems / exclusiveMinimum / uniqueItems / items。
 *
 * <p>输入为 {@code Map<String,Object>}（JsonTool.parseMap 产物）或 Java 原生值；错误以
 * 点位路径列表返回，便于 fixtures 逐条断言拒绝原因。
 */
public final class ProtocolSchemaValidator {
    private final Resolver resolver;

    public ProtocolSchemaValidator(Resolver resolver) {
        this.resolver = resolver;
    }

    /** 解析 {@code <file>.schema.json#/definitions/<name>} 形态的 $ref。 */
    public interface Resolver {
        Map<String, Object> resolve(String ref);
    }

    public List<String> validate(Object instance, Map<String, Object> schema) {
        List<String> errors = new ArrayList<>();
        validate(instance, schema, "$", errors);
        return errors;
    }

    @SuppressWarnings("unchecked")
    private void validate(Object instance, Map<String, Object> schema, String path, List<String> errors) {
        if (schema.containsKey("$ref")) {
            Map<String, Object> resolved = resolver.resolve(String.valueOf(schema.get("$ref")));
            if (resolved == null) {
                errors.add(path + ": unresolvable $ref " + schema.get("$ref"));
                return;
            }
            validate(instance, resolved, path, errors);
            return;
        }

        Object typeObj = schema.get("type");
        if (typeObj != null && !matchesType(instance, String.valueOf(typeObj))) {
            errors.add(path + ": expected type " + typeObj + " but got " + typeName(instance));
            return;
        }

        Object constObj = schema.get("const");
        if (constObj != null && !constObj.equals(instance)) {
            errors.add(path + ": expected const " + constObj + " but got " + instance);
        }

        Object enumObj = schema.get("enum");
        if (enumObj instanceof Collection<?> allowed && !containsEqual(allowed, instance)) {
            errors.add(path + ": enum violation, got " + instance);
        }

        Object oneOfObj = schema.get("oneOf");
        if (oneOfObj instanceof Collection<?> alternatives) {
            int matched = 0;
            for (Object alt : alternatives) {
                List<String> sub = new ArrayList<>();
                validate(instance, (Map<String, Object>) alt, path, sub);
                if (sub.isEmpty())
                    matched++;
            }
            if (matched != 1)
                errors.add(path + ": oneOf matched " + matched + " alternatives, expected exactly 1");
        }

        if (instance instanceof Map<?, ?> map) {
            validateObject(map, schema, path, errors);
        }
        if (instance instanceof Collection<?> coll) {
            validateArray(coll, schema, path, errors);
        }
        if (instance instanceof String str) {
            Object minLength = schema.get("minLength");
            if (minLength instanceof Number min && str.length() < min.intValue()) {
                errors.add(path + ": minLength " + min + " violated");
            }
        }
        if (instance instanceof Number num) {
            Object exclusiveMinimum = schema.get("exclusiveMinimum");
            if (exclusiveMinimum instanceof Number min && num.doubleValue() <= min.doubleValue()) {
                errors.add(path + ": exclusiveMinimum " + min + " violated, got " + num);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void validateObject(Map<?, ?> map, Map<String, Object> schema, String path, List<String> errors) {
        Object requiredObj = schema.get("required");
        if (requiredObj instanceof Collection<?> required) {
            for (Object key : required) {
                if (!map.containsKey(key))
                    errors.add(path + ": missing required property " + key);
            }
        }

        Object additional = schema.get("additionalProperties");
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        if (Boolean.FALSE.equals(additional)) {
            for (Object key : map.keySet()) {
                if (properties == null || !properties.containsKey(key)) {
                    errors.add(path + ": additional property not allowed: " + key);
                }
            }
        }
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                if (map.containsKey(entry.getKey())) {
                    validate(map.get(entry.getKey()), (Map<String, Object>) entry.getValue(),
                            path + "." + entry.getKey(), errors);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void validateArray(Collection<?> coll, Map<String, Object> schema, String path, List<String> errors) {
        Object minItems = schema.get("minItems");
        if (minItems instanceof Number min && coll.size() < min.intValue()) {
            errors.add(path + ": minItems " + min + " violated");
        }
        if (Boolean.TRUE.equals(schema.get("uniqueItems")) && coll.size() > 1) {
            Set<Object> seen = new java.util.HashSet<>();
            for (Object item : coll) {
                if (!seen.add(item))
                    errors.add(path + ": uniqueItems violated");
            }
        }
        Object itemsObj = schema.get("items");
        if (itemsObj instanceof Map<?, ?> itemsSchema) {
            int i = 0;
            for (Object item : coll) {
                validate(item, (Map<String, Object>) itemsSchema, path + "[" + i + "]", errors);
                i++;
            }
        }
    }

    private boolean matchesType(Object instance, String type) {
        return switch (type) {
            case "object" -> instance instanceof Map;
            case "array" -> instance instanceof Collection;
            case "string" -> instance instanceof String;
            case "number" -> instance instanceof Number && !(instance instanceof Boolean);
            case "integer" -> instance instanceof Integer || instance instanceof Long;
            case "boolean" -> instance instanceof Boolean;
            case "null" -> instance == null;
            default -> true;
        };
    }

    private static boolean containsEqual(Collection<?> collection, Object value) {
        for (Object item : collection) {
            if (item == value || (item != null && item.equals(value)))
                return true;
        }
        return false;
    }

    private static String typeName(Object instance) {
        if (instance == null)
            return "null";
        if (instance instanceof Map)
            return "object";
        if (instance instanceof Collection)
            return "array";
        if (instance instanceof String)
            return "string";
        if (instance instanceof Number)
            return "number";
        if (instance instanceof Boolean)
            return "boolean";
        return instance.getClass().getSimpleName();
    }
}
