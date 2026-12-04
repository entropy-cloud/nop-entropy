package io.nop.devtools.recorder.causality;

import io.nop.devtools.recorder.lineage.RecordedStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 因果 DAG 构建器（plan 2598 Phase 4）：结合 clientSeq/serverSeq、血缘数据依赖边、
 * 写-读 / 写-写表锁边与 Lamport 逻辑屏障边，产出 causality.json 结构。
 */
public class CausalityDagBuilder {

    /**
     * @param lineageBindings IRecordingLineageResolver 输出的 bindings（含 stepIndex/kind/varName）
     * @param dataDepEdges 显式数据依赖边（from/to 均为 stepIndex）：请求入参引用前置步骤产出变量
     */
    public Map<String, Object> build(List<RecordedStep> steps, List<Map<String, Object>> lineageBindings,
                                     List<int[]> dataDepEdges) {
        List<Map<String, Object>> apiCalls = new ArrayList<>();
        List<Map<String, Object>> dbOps = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        Set<String> edgeKeys = new LinkedHashSet<>();

        for (RecordedStep step : steps) {
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("stepIndex", step.index());
            call.put("requestId", step.requestId());
            call.put("protocol", step.protocol());
            call.put("operationName", step.operationName());
            call.put("clientSeq", step.clientSeq());
            call.put("serverSeq", step.serverSeq());
            apiCalls.add(call);

            for (Map<String, Object> write : step.committedWrites()) {
                Map<String, Object> dbOp = new LinkedHashMap<>();
                dbOp.put("id", "db-" + step.index() + "-" + dbOps.size());
                dbOp.put("stepIndex", step.index());
                dbOp.put("entity", write.get("entity"));
                dbOp.put("rowKey", write.get("rowKey"));
                dbOp.put("op", write.get("op"));
                dbOps.add(dbOp);
            }
        }

        // Lamport 逻辑屏障边：按步骤顺序串行化（逻辑时钟推进）
        for (int i = 1; i < steps.size(); i++) {
            addEdge(edges, edgeKeys, steps.get(i - 1).index(), steps.get(i).index(), "lamport-barrier");
        }

        // 血缘数据依赖边：本步骤请求绑定（kind=request）引用的前置步骤产出变量
        if (lineageBindings != null) {
            for (Map<String, Object> binding : lineageBindings) {
                if (!"request".equals(binding.get("kind")))
                    continue;
                Integer target = toInt(binding.get("stepIndex"));
                if (target == null)
                    continue;
                List<int[]> sources = dataDepEdges == null ? List.of() : dataDepEdges;
                for (int[] edge : sources) {
                    if (edge[1] == target)
                        addEdge(edges, edgeKeys, edge[0], edge[1], "data-dep");
                }
            }
        }

        // 写-读 / 写-写表锁边
        Map<String, List<Integer>> writesByEntity = new LinkedHashMap<>();
        Map<String, List<Integer>> readsByEntity = new LinkedHashMap<>();
        for (RecordedStep step : steps) {
            for (Map<String, Object> write : step.committedWrites()) {
                writesByEntity.computeIfAbsent(String.valueOf(write.get("entity")),
                        k -> new ArrayList<>()).add(step.index());
            }
            for (String entity : step.readEntities()) {
                readsByEntity.computeIfAbsent(entity, k -> new ArrayList<>()).add(step.index());
            }
        }
        for (Map.Entry<String, List<Integer>> entry : readsByEntity.entrySet()) {
            List<Integer> writes = writesByEntity.getOrDefault(entry.getKey(), List.of());
            for (Integer readStep : entry.getValue()) {
                for (Integer writeStep : writes) {
                    if (writeStep < readStep)
                        addEdge(edges, edgeKeys, writeStep, readStep, "write-read");
                }
            }
        }
        for (Map.Entry<String, List<Integer>> entry : writesByEntity.entrySet()) {
            List<Integer> writes = entry.getValue();
            for (int i = 0; i < writes.size(); i++)
                for (int j = i + 1; j < writes.size(); j++)
                    if (writes.get(i) < writes.get(j))
                        addEdge(edges, edgeKeys, writes.get(i), writes.get(j), "write-write");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("interactions", List.of());
        result.put("apiCalls", apiCalls);
        result.put("dbOps", dbOps);
        result.put("causalEdges", edges);
        return result;
    }

    private void addEdge(List<Map<String, Object>> edges, Set<String> keys, int from, int to, String kind) {
        String key = from + "->" + to + ":" + kind;
        if (!keys.add(key))
            return;
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("from", from);
        edge.put("to", to);
        edge.put("kind", kind);
        edges.add(edge);
    }

    private Integer toInt(Object value) {
        if (value instanceof Number number)
            return number.intValue();
        if (value instanceof String str) {
            try {
                return Integer.valueOf(str);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
