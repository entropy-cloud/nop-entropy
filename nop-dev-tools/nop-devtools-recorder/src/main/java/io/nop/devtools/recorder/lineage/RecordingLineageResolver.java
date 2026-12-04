package io.nop.devtools.recorder.lineage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 三步离线血缘变量化求解器（plan 2598 Phase 4 / 设计 §6.2）：
 * Producer 收集 → 因果正向替换 → 泛值与歧义护栏。
 */
public class RecordingLineageResolver implements IRecordingLineageResolver {

    private static final Set<String> AUDIT_TIME_COLUMNS = Set.of("createTime", "updateTime");

    @Override
    public LineageResult resolve(List<RecordedStep> steps, LineageEntityMetaProvider metaProvider) {
        LineageResult result = new LineageResult();
        collectProducers(steps, metaProvider, result);
        replaceSteps(steps, result);
        buildExpectedRows(steps, metaProvider, result);
        return result;
    }

    // ---------------- Step 1: Producer Registry ----------------

    private void collectProducers(List<RecordedStep> steps, LineageEntityMetaProvider metaProvider,
                                  LineageResult result) {
        Set<String> usedVarNames = new HashSet<>();
        Map<String, LineageEntityMeta> metaCache = new HashMap<>();

        for (RecordedStep step : steps) {
            Map<String, Integer> insertOrdinal = new LinkedHashMap<>();
            for (Map<String, Object> write : step.committedWrites()) {
                String op = String.valueOf(write.get("op"));
                if (!"insert".equals(op) && !"A".equals(op) && !"A".equals(write.get("firstOp")))
                    continue;
                String entity = String.valueOf(write.get("entity"));
                LineageEntityMeta meta = metaCache.computeIfAbsent(entity, e ->
                        metaProvider == null ? null : metaProvider.meta(e));
                int ordinal = insertOrdinal.merge(entity, 1, Integer::sum);

                Object rawData = write.get("afterData");
                if (!(rawData instanceof Map))
                    continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> afterData = (Map<String, Object>) rawData;
                for (Map.Entry<String, Object> entry : afterData.entrySet()) {
                    String col = entry.getKey();
                    Object value = entry.getValue();
                    LineageEntityMeta.ColumnMeta colMeta = meta == null ? null : meta.column(col);
                    boolean pkOrFk = pkOrFkSemantics(meta, colMeta, col);
                    if (!isDynamicProducerColumn(meta, colMeta, col))
                        continue;
                    if (!LineageValueGuard.isEligibleProducerValue(value, pkOrFk))
                        continue;
                    String propName = colMeta != null && colMeta.propName() != null ? colMeta.propName() : col;
                    String varName = allocateUniqueVarName(usedVarNames,
                            meta != null ? meta.shortName() : shortName(entity), propName);
                    LineageProducer producer = new LineageProducer(varName, value, step.index(),
                            stdDataTypeOf(colMeta, value), "orm-insert", entity, col, propName, ordinal, null);
                    locateMatchingPaths(step.response(), value, "", producer.responseJsonPaths());
                    result.producers().add(producer);
                }
            }

            for (Map<String, Object> explicitVar : step.explicitVars()) {
                String name = String.valueOf(explicitVar.get("name"));
                Object value = explicitVar.get("value");
                if (!LineageValueGuard.isEligibleProducerValue(value, false))
                    continue;
                String varName = allocateUniqueVarName(usedVarNames, "var", name);
                LineageProducer producer = new LineageProducer(varName, value, step.index(),
                        String.valueOf(value.getClass().getSimpleName()), "explicit-var",
                        null, null, name, 0, name);
                locateMatchingPaths(step.response(), value, "", producer.responseJsonPaths());
                result.producers().add(producer);
            }
        }
    }

    private boolean isDynamicProducerColumn(LineageEntityMeta meta, LineageEntityMeta.ColumnMeta colMeta, String col) {
        if (colMeta != null)
            return colMeta.isGenerated();
        // 无元数据时的启发式：id / xxxId / uuid 形态
        String lower = col.toLowerCase();
        return lower.equals("id") || lower.endsWith("id") || lower.equals("uuid");
    }

    private boolean pkOrFkSemantics(LineageEntityMeta meta, LineageEntityMeta.ColumnMeta colMeta, String col) {
        if (colMeta != null && colMeta.isPk())
            return true;
        return meta != null && meta.relation(col) != null;
    }

    private String stdDataTypeOf(LineageEntityMeta.ColumnMeta colMeta, Object value) {
        if (colMeta != null && colMeta.stdDataType() != null)
            return colMeta.stdDataType();
        if (value instanceof Number)
            return "Long";
        return value.getClass().getSimpleName();
    }

    private String shortName(String entityName) {
        int pos = entityName.lastIndexOf('.');
        return pos < 0 ? entityName : entityName.substring(pos + 1);
    }

    private String allocateUniqueVarName(Set<String> used, String entityShortName, String propName) {
        String base = entityShortName + "_" + propName;
        String name = base;
        int ordinal = 1;
        while (!used.add(name)) {
            ordinal++;
            name = base + "_" + ordinal;
        }
        return name;
    }

    /** 在响应 JSON 中定位与产出值相等的叶子路径（提取兜底定位器）。 */
    private void locateMatchingPaths(Object node, Object target, String path, List<String> out) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String child = path.isEmpty() ? String.valueOf(entry.getKey())
                        : path + "." + entry.getKey();
                locateMatchingPaths(entry.getValue(), target, child, out);
            }
        } else if (node instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++)
                locateMatchingPaths(list.get(i), target, path + "[" + i + "]", out);
        } else if (LineageValueGuard.valuesEqual(node, target)) {
            out.add(path);
        }
    }

    // ---------------- Step 2: Causal Forward Replacement ----------------

    private void replaceSteps(List<RecordedStep> steps, LineageResult result) {
        for (RecordedStep step : steps) {
            // 深拷贝为可变结构后再原地替换（录制条目常含不可变 Map.of 嵌套）
            step.setRequest(asMutableMap(step.request()));
            step.setResponse(asMutableMap(step.response()));
            replaceJsonFields(step.request(), result, step.index(), false, "request");
            replaceJsonFields(step.response(), result, step.index(), true, "response");
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMutableMap(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> map)
                copy.put(entry.getKey(), asMutableMap((Map<String, Object>) map));
            else if (value instanceof List<?> list)
                copy.put(entry.getKey(), asMutableList(list));
            else
                copy.put(entry.getKey(), value);
        }
        return copy;
    }

    private List<Object> asMutableList(List<?> source) {
        List<Object> copy = new ArrayList<>(source.size());
        for (Object item : source) {
            if (item instanceof Map<?, ?> map)
                copy.add(asMutableMap((Map<String, Object>) map));
            else if (item instanceof List<?> list)
                copy.add(asMutableList(list));
            else
                copy.add(item);
        }
        return copy;
    }

    private void replaceJsonFields(Object node, LineageResult result, int stepIndex,
                                   boolean allowSameStep, String kind) {
        replaceRecursive(node, "", stepIndex, allowSameStep, kind, result);
    }

    private void replaceRecursive(Object node, String path, int stepIndex, boolean allowSameStep,
                                  String kind, LineageResult result) {
        if (node instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<Object, Object> mutable = (Map<Object, Object>) node;
            for (Map.Entry<?, ?> entry : new LinkedHashMap<>(map).entrySet()) {
                String fieldName = String.valueOf(entry.getKey());
                String childPath = path.isEmpty() ? fieldName : path + "." + fieldName;
                Object value = entry.getValue();
                if (value instanceof Map || value instanceof List) {
                    replaceRecursive(value, childPath, stepIndex, allowSameStep, kind, result);
                } else if (tryReplaceLeaf(mutable, fieldName, entry.getKey(), value, childPath,
                        stepIndex, allowSameStep, kind, result)) {
                    // replaced in place
                }
            }
        } else if (node instanceof List<?> list) {
            int size = list.size();
            for (int i = 0; i < size; i++)
                replaceRecursive(list.get(i), path + "[" + i + "]", stepIndex, allowSameStep, kind, result);
        }
    }

    private boolean tryReplaceLeaf(Map<Object, Object> parent, String fieldName, Object key, Object value,
                                   String path, int stepIndex, boolean allowSameStep, String kind,
                                   LineageResult result) {
        if (value == null || LineageValueGuard.isForbiddenConsumerField(fieldName))
            return false;

        List<LineageProducer> candidates = new ArrayList<>();
        for (LineageProducer producer : result.producers()) {
            boolean causalOk = allowSameStep ? producer.stepIndex() <= stepIndex : producer.stepIndex() < stepIndex;
            if (causalOk && LineageValueGuard.valuesEqual(producer.value(), value))
                candidates.add(producer);
        }
        if (candidates.isEmpty())
            return false;

        LineageProducer chosen;
        if (candidates.size() == 1) {
            chosen = candidates.get(0);
        } else {
            int bestScore = -1;
            List<LineageProducer> tied = new ArrayList<>();
            for (LineageProducer producer : candidates) {
                int score = LineageValueGuard.nameMatchScore(fieldName, producer);
                if (score > bestScore) {
                    bestScore = score;
                    tied.clear();
                    tied.add(producer);
                } else if (score == bestScore) {
                    tied.add(producer);
                }
            }
            if (tied.size() == 1 && bestScore > 0) {
                chosen = tied.get(0);
            } else {
                // 并列：优先最近因果前置（最大 stepIndex），仍无法区分则保留字面量并登记歧义
                int maxStep = Integer.MIN_VALUE;
                List<LineageProducer> nearest = new ArrayList<>();
                for (LineageProducer producer : tied) {
                    if (producer.stepIndex() > maxStep) {
                        maxStep = producer.stepIndex();
                        nearest.clear();
                        nearest.add(producer);
                    } else if (producer.stepIndex() == maxStep) {
                        nearest.add(producer);
                    }
                }
                if (nearest.size() != 1) {
                    Map<String, Object> warning = new LinkedHashMap<>();
                    warning.put("stepIndex", stepIndex);
                    warning.put("path", path);
                    List<String> candidateNames = new ArrayList<>();
                    for (LineageProducer producer : candidates)
                        candidateNames.add(producer.varName());
                    warning.put("candidateVarNames", candidateNames);
                    warning.put("reason", "ambiguous-multi-producer");
                    result.ambiguityWarnings().add(warning);
                    return false;
                }
                chosen = nearest.get(0);
            }
        }

        parent.put(key, "@var:" + chosen.varName());
        Map<String, Object> binding = new LinkedHashMap<>();
        binding.put("path", path);
        binding.put("varName", chosen.varName());
        binding.put("stepIndex", stepIndex);
        binding.put("kind", kind);
        binding.put("stdDataType", chosen.stdDataType());
        result.bindings().add(binding);
        return true;
    }

    // ---------------- Step 3: Expected Row Replacement ----------------

    private void buildExpectedRows(List<RecordedStep> steps, LineageEntityMetaProvider metaProvider,
                                   LineageResult result) {
        Map<String, LineageEntityMeta> metaCache = new HashMap<>();
        // plan 2598 Phase 5：同一行多次写以最后一次为准（净效果语义）——
        // 会话内 insert 后又 update 的行只保留最终值，避免期望表与终态冲突
        Map<String, int[]> mergedOrder = new LinkedHashMap<>();
        Map<String, Map<String, Object>> mergedRows = new LinkedHashMap<>();
        Map<String, String> mergedEntities = new LinkedHashMap<>();
        for (RecordedStep step : steps) {
            for (Map<String, Object> write : step.committedWrites()) {
                String entity = String.valueOf(write.get("entity"));
                String op = String.valueOf(write.get("op"));
                LineageEntityMeta meta = metaCache.computeIfAbsent(entity, e ->
                        metaProvider == null ? null : metaProvider.meta(e));

                @SuppressWarnings("unchecked")
                Map<String, Object> source = switch (op) {
                    case "delete", "D" -> (Map<String, Object>) write.get("beforeData");
                    default -> (Map<String, Object>) write.get("afterData");
                };
                if (source == null)
                    continue;
                Map<String, Object> row = new LinkedHashMap<>(source);
                row.put("_chgType", toChgType(op));

                for (Map.Entry<String, Object> entry : row.entrySet()) {
                    String col = entry.getKey();
                    Object value = entry.getValue();
                    LineageEntityMeta.ColumnMeta colMeta = meta == null ? null : meta.column(col);

                    if (isAuditTimeColumn(col, colMeta)) {
                        entry.setValue("*");
                        continue;
                    }
                    if ("delVersion".equalsIgnoreCase(col) && isNonZero(value)) {
                        entry.setValue("*");
                        continue;
                    }
                    // FK 列优先沿关系精确映射到目标实体 PK 的 producer；自身 PK/var 列走精确映射
                    LineageEntityMeta.FkMeta fk = meta == null ? null : meta.relation(col);
                    boolean ownIsPk = colMeta != null && colMeta.isPk();
                    if (fk != null && !ownIsPk) {
                        LineageProducer fkProducer = findProducer(result, fk.targetEntity(), fk.targetColumn(),
                                step.index(), false);
                        if (fkProducer != null) {
                            entry.setValue("@var:" + fkProducer.varName());
                            continue;
                        }
                    }
                    LineageProducer own = findProducer(result, entity, col, step.index(), true);
                    if (own != null) {
                        entry.setValue("@var:" + own.varName());
                        continue;
                    }
                    if (fk != null) {
                        LineageProducer fkProducer = findProducer(result, fk.targetEntity(), fk.targetColumn(),
                                step.index(), false);
                        if (fkProducer != null)
                            entry.setValue("@var:" + fkProducer.varName());
                    }
                }
                String mergeKey = entity + "#" + mergePk(meta, row);
                int[] order = mergedOrder.get(mergeKey);
                if (order == null) {
                    mergedOrder.put(mergeKey, new int[]{step.index()});
                } else {
                    order[0] = step.index();
                }
                mergedRows.put(mergeKey, row);
                mergedEntities.put(mergeKey, entity);
            }
        }
        for (Map.Entry<String, Map<String, Object>> entry : mergedRows.entrySet()) {
            result.addExpectedRow(mergedOrder.get(entry.getKey())[0], mergedEntities.get(entry.getKey()),
                    entry.getValue());
        }
    }

    /** 行合并键：单主键取 PK 值；复合/无主键退化为整行内容键。 */
    private Object mergePk(LineageEntityMeta meta, Map<String, Object> row) {
        List<String> pkColumns = meta == null ? null : meta.pkColumns();
        if (pkColumns == null || pkColumns.isEmpty() || pkColumns.size() > 1) {
            return String.valueOf(row);
        }
        Object pk = row.get(pkColumns.get(0));
        return pk == null ? String.valueOf(row) : pk;
    }

    private boolean isAuditTimeColumn(String col, LineageEntityMeta.ColumnMeta colMeta) {
        if (AUDIT_TIME_COLUMNS.contains(col))
            return true;
        return colMeta != null && AUDIT_TIME_COLUMNS.contains(colMeta.propName());
    }

    private boolean isNonZero(Object value) {
        if (value == null)
            return false;
        try {
            return new java.math.BigDecimal(value.toString()).signum() != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private String toChgType(String op) {
        return switch (op) {
            case "insert", "A" -> "A";
            case "delete", "D" -> "D";
            default -> "U";
        };
    }

    private LineageProducer findProducer(LineageResult result, String originEntity, String originCol,
                                         int stepIndex, boolean sameStepOnly) {
        LineageProducer best = null;
        for (LineageProducer producer : result.producers()) {
            if (originEntity != null && !originEntity.equals(producer.originEntity()))
                continue;
            if (originCol != null && !originCol.equals(producer.originCol()))
                continue;
            boolean ok = sameStepOnly ? producer.stepIndex() == stepIndex : producer.stepIndex() <= stepIndex;
            if (ok && (best == null || producer.stepIndex() > best.stepIndex()))
                best = producer;
        }
        return best;
    }
}
