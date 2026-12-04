package io.nop.devtools.recorder.lineage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 血缘求解结果（plan 2598 §6.2）：producers / bindings / ambiguityWarnings 与
 * 变量化后的期望落库行。
 */
public class LineageResult {
    private final List<LineageProducer> producers = new ArrayList<>();
    /** 每项：path / varName / stepIndex / kind(request|response) / stdDataType */
    private final List<Map<String, Object>> bindings = new ArrayList<>();
    /** 每项：stepIndex / path / candidateVarNames / reason */
    private final List<Map<String, Object>> ambiguityWarnings = new ArrayList<>();
    /** stepIndex → entityName → 变量化后期望行列表（含 _chgType） */
    private final Map<Integer, Map<String, List<Map<String, Object>>>> expectedRows = new LinkedHashMap<>();

    public List<LineageProducer> producers() {
        return producers;
    }

    public List<Map<String, Object>> bindings() {
        return bindings;
    }

    public List<Map<String, Object>> ambiguityWarnings() {
        return ambiguityWarnings;
    }

    public Map<Integer, Map<String, List<Map<String, Object>>>> expectedRows() {
        return expectedRows;
    }

    public void addExpectedRow(int stepIndex, String entity, Map<String, Object> row) {
        expectedRows.computeIfAbsent(stepIndex, k -> new LinkedHashMap<>())
                .computeIfAbsent(entity, k -> new ArrayList<>()).add(new LinkedHashMap<>(row));
    }

    public LineageProducer producerByName(String varName) {
        for (LineageProducer producer : producers) {
            if (producer.varName().equals(varName))
                return producer;
        }
        return null;
    }
}
