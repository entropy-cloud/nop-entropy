/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * GraphIR 的程序化构建器（design §3.7：DataStream API 降级为 IR 的简便构造手段，
 * 程序化用户也可直接构建 IR）。与 DSL normalize 通路产出同一 IR——同一作业用
 * DSL 声明与用本构建器编写，canonical JSON 逐字节相同（WI3 互钉金样）。
 *
 * <p>构建顺序无关：IR 列表最终按 id 排序（与 normalize 的 canonical 约定一致）。
 */
public class GraphIRBuilder {

    private final List<GraphNode> operators = new ArrayList<>();
    private final List<GraphStream> streams = new ArrayList<>();
    private final List<GraphSourceSpec> sources = new ArrayList<>();
    private final List<GraphSinkSpec> sinks = new ArrayList<>();
    private final List<GraphStateDecl> states = new ArrayList<>();
    private final List<GraphPatternSpec> patterns = new ArrayList<>();
    private Map<String, Object> lifecycle;

    public GraphIRBuilder operator(String id, String kind, Consumer<GraphNode> config) {
        GraphNode n = new GraphNode();
        n.setId(id);
        n.setKind(kind);
        config.accept(n);
        operators.add(n);
        return this;
    }

    public GraphIRBuilder source(String id, Consumer<GraphSourceSpec> config) {
        GraphSourceSpec s = new GraphSourceSpec();
        s.setId(id);
        config.accept(s);
        sources.add(s);
        return this;
    }

    public GraphIRBuilder sink(String id, Consumer<GraphSinkSpec> config) {
        GraphSinkSpec s = new GraphSinkSpec();
        s.setId(id);
        config.accept(s);
        sinks.add(s);
        return this;
    }

    /** 命名边：显式分区策略。keyBy 语义 = HASH 分区 + 下游 keying（不存在 keyBy 节点）。 */
    public GraphIRBuilder stream(String id, String from, String to, Consumer<GraphStream> config) {
        GraphStream s = new GraphStream();
        s.setId(id);
        s.setFromOperator(from);
        s.setToOperator(to);
        if (s.getPartitioning() == null) {
            EdgePartitioning p = new EdgePartitioning();
            p.setType("FORWARD");
            s.setPartitioning(p);
        }
        config.accept(s);
        streams.add(s);
        return this;
    }

    public GraphIRBuilder state(String name, Consumer<GraphStateDecl> config) {
        GraphStateDecl s = new GraphStateDecl();
        s.setName(name);
        config.accept(s);
        states.add(s);
        return this;
    }

    public GraphIRBuilder pattern(String id, String operatorId, Consumer<GraphPatternSpec> config) {
        GraphPatternSpec p = new GraphPatternSpec();
        p.setId(id);
        p.setOperatorId(operatorId);
        config.accept(p);
        patterns.add(p);
        return this;
    }

    public GraphIRBuilder lifecycle(String hook, String xplSource) {
        if (lifecycle == null)
            lifecycle = new TreeMap<>();
        lifecycle.put(hook, xplSource);
        return this;
    }

    public GraphIR build() {
        // Bindings derived from the flattened edges are the single source of
        // truth (same rule as StreamModelNormalizer.attachBindings): a HASH
        // edge with keyExpr means the downstream node is keyed, and a node's
        // inputs/outputs come from its incident streams. Fill only what the
        // programmatic caller left unset so explicit overrides still win.
        for (GraphNode n : operators) {
            // F-nop-stream-core-part2-05: null ids used to surface as bare NPEs
            // (n.getId().equals(...) / Comparator.comparing(getId)) — fail with a
            // contextual message instead.
            if (n.getId() == null || n.getId().isEmpty()) {
                throw new IllegalArgumentException("GraphIRBuilder: operator id is required"
                        + " (kind=" + n.getKind() + ")");
            }
            List<String> incoming = new ArrayList<>();
            List<String> outgoing = new ArrayList<>();
            for (GraphStream s : streams) {
                if (n.getId().equals(s.getToOperator()))
                    incoming.add(s.getId());
                if (n.getId().equals(s.getFromOperator()))
                    outgoing.add(s.getId());
            }
            if (n.getInputs().isEmpty() && !incoming.isEmpty()) {
                n.setInputs(incoming);
                if (incoming.size() == 1)
                    n.setInput(incoming.get(0));
            }
            if (n.getOutputs().isEmpty() && !outgoing.isEmpty())
                n.setOutputs(outgoing);
            if (n.getKeying() == null) {
                for (String sid : incoming) {
                    GraphStream s = streams.stream().filter(x -> sid.equals(x.getId()))
                            .findFirst().orElse(null);
                    if (s != null && s.getPartitioning() != null
                            && "HASH".equals(s.getPartitioning().getType())
                            && s.getPartitioning().getKeyExpr() != null) {
                        KeyingSpec k = new KeyingSpec();
                        k.setKeyExpr(s.getPartitioning().getKeyExpr());
                        n.setKeying(k);
                        break;
                    }
                }
            }
        }
        GraphIR ir = new GraphIR();
        for (GraphStream s : streams) {
            if (s.getId() == null || s.getId().isEmpty() || s.getFromOperator() == null
                    || s.getToOperator() == null) {
                throw new IllegalArgumentException("GraphIRBuilder: stream requires non-empty"
                        + " id/from/to (id=" + s.getId() + ", from=" + s.getFromOperator()
                        + ", to=" + s.getToOperator() + ")");
            }
        }
        for (GraphSourceSpec s : sources) {
            if (s.getId() == null || s.getId().isEmpty()) {
                throw new IllegalArgumentException("GraphIRBuilder: source id is required");
            }
        }
        for (GraphSinkSpec s : sinks) {
            if (s.getId() == null || s.getId().isEmpty()) {
                throw new IllegalArgumentException("GraphIRBuilder: sink id is required");
            }
        }
        ir.setOperators(sorted(operators, GraphNode::getId));
        ir.setStreams(sorted(streams, GraphStream::getId));
        ir.setSources(sorted(sources, GraphSourceSpec::getId));
        ir.setSinks(sorted(sinks, GraphSinkSpec::getId));
        ir.setStates(sorted(states, GraphStateDecl::getName));
        ir.setPatterns(sorted(patterns, GraphPatternSpec::getId));
        if (lifecycle != null)
            ir.setLifecycle(lifecycle);
        // WI3 重开契约：与 DSL normalize 共用同一确定性派生（框架状态声明 + 运行需求）
        GraphIRRuntimeFace.derive(ir);
        return ir;
    }

    private static <T> List<T> sorted(List<T> list, java.util.function.Function<T, String> key) {
        List<T> out = new ArrayList<>(list);
        out.sort(java.util.Comparator.comparing(key));
        return out;
    }
}
