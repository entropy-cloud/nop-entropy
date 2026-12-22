package io.nop.db.migration.core;

import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.json.handler.BuildObjectJsonHandler;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic canonical projection of a migration model; the input of the
 * semantic checksum (design 02 §6).
 *
 * <p>Contract:
 * <ul>
 *   <li>Non-semantic fields are excluded: description, author, contexts, labels, ignore,
 *       runOn, failOnError, comments, XML namespace declarations, and the root {@code type}
 *       (derived from the file name).</li>
 *   <li>Map keys are sorted; list order is preserved (change order is semantic).</li>
 *   <li>EQL-bearing text fields have whitespace normalized (trim + collapse). Token-level
 *       normalization (case, comments, string literals) belongs to the checksum algorithm
 *       implementation.</li>
 * </ul>
 */
public final class MigrationCanonicalizer {
    private static final Set<String> EXCLUDED_KEYS = Set.of(
        "description", "author", "contexts", "labels", "ignore", "runOn", "failOnError",
        "comment", "location", "xdslSchema", "xdslTransform", "importExprs", "xmlns", "x:schema");

    /** Text fields carried as EQL / SQL where whitespace is not semantic. */
    private static final Set<String> NORMALIZED_TEXT_KEYS = Set.of(
        "body", "where", "selectSql", "implementation");

    private MigrationCanonicalizer() {
    }

    public static String canonicalize(DbMigrationModel model) {
        Map<String, Object> root = toJsonMap(model);
        // derived from the file name, not user content
        root.remove("type");
        return JsonTool.stringify(normalize(root, null));
    }

    /**
     * Single-change projection (D9, owned by WI2). The change {@code id} and
     * {@code type} are kept: unlike the migration root {@code type} (derived from
     * the file name) they are the change's own identity and operation kind, and
     * dropping them would make two different changes of the same shape collide.
     * Every other rule is the migration-level rule: non-semantic keys are
     * excluded, map keys are sorted, list order is preserved, and EQL-bearing
     * text is whitespace normalized. Nested changes (e.g. {@code dbTypeFilter})
     * are projected by the same recursion.
     */
    public static String canonicalizeChange(DbChangeModel change) {
        return JsonTool.stringify(normalize(toJsonMap(change), null));
    }

    private static Map<String, Object> toJsonMap(AbstractComponentModel model) {
        BuildObjectJsonHandler handler = new BuildObjectJsonHandler();
        model.serializeToJson(handler);

        @SuppressWarnings("unchecked")
        Map<String, Object> json = (Map<String, Object>) handler.getResult();
        return new TreeMap<>(json);
    }

    private static Object normalize(Object value, String key) {
        if (value instanceof Map) {
            Map<String, Object> source = (Map<String, Object>) value;
            Map<String, Object> result = new TreeMap<>();
            for (Map.Entry<String, Object> entry : source.entrySet()) {
                if (isExcludedKey(entry.getKey())) {
                    continue;
                }
                result.put(entry.getKey(), normalize(entry.getValue(), entry.getKey()));
            }
            return result;
        }
        if (value instanceof List) {
            List<Object> result = new ArrayList<>();
            for (Object item : (List<Object>) value) {
                result.add(normalize(item, key));
            }
            return result;
        }
        if (value instanceof String && key != null && NORMALIZED_TEXT_KEYS.contains(key)) {
            return normalizeText((String) value);
        }
        return value;
    }

    private static boolean isExcludedKey(String key) {
        return EXCLUDED_KEYS.contains(key) || key.startsWith("xmlns:");
    }

    private static String normalizeText(String text) {
        return text.trim().replaceAll("\\s+", " ");
    }
}
