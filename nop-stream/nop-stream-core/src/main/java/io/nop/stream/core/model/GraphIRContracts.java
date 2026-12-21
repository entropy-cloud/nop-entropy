/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model;

import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRRuntimeFace;
import io.nop.stream.core.model.graph.GraphRequirement;
import io.nop.stream.core.model.graph.GraphStateDecl;
import io.nop.stream.core.model.graph.GraphStateScope;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;

/**
 * WI2 重开契约（graph-ir roadmap）：GraphIR 需求集合与状态声明的 typed 校验入口。
 * IR 包（{@code io.nop.stream.core.model.graph}）保持纯数据——本类是允许引用
 * StreamException 的校验面；未知枚举名、未知 scope、悬空/重复状态引用与无法满足的
 * 需求组合在此 typed fail。
 *
 * <p>不保留第二需求语义源：{@code StreamModel}/{@code StreamComponents} 的需求
 * 列表只能由 {@link GraphIR#getRequirements()} 投影（见
 * {@link #projectRequirements(GraphIR)}），不得独立校验后覆盖 IR 声明。
 */
public final class GraphIRContracts {

    private GraphIRContracts() {
    }

    /**
     * 字符串边界（DSL / 配置面）→ 需求枚举：未知枚举名 typed fail，不允许静默忽略。
     */
    public static GraphRequirement parseRequirement(String name) {
        if (name == null || name.isEmpty()) {
            throw invalidRequirement("requirement name is blank");
        }
        try {
            return GraphRequirement.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw invalidRequirement("unknown StreamRequirement name '" + name
                    + "' (known values: " + knownNames() + ")");
        }
    }

    /**
     * canonical 需求集合：去重后按枚举声明顺序排序（design §3.2——稳定排序）。
     */
    public static List<GraphRequirement> canonicalRequirements(Collection<GraphRequirement> reqs) {
        if (reqs == null || reqs.isEmpty()) {
            return new ArrayList<>();
        }
        for (GraphRequirement r : reqs) {
            if (r == null) {
                throw invalidRequirement("requirements collection contains a null element");
            }
        }
        Set<GraphRequirement> distinct = new HashSet<>(reqs);
        List<GraphRequirement> out = new ArrayList<>(distinct);
        out.sort(Comparator.comparingInt(GraphRequirement::ordinal));
        return out;
    }

    /**
     * 需求组合校验（design §3.2：无法满足的需求组合 typed fail）：
     * <ul>
     *   <li>三种 processing guarantee（STRICT_EXACTLY_ONCE / EFFECTIVELY_ONCE /
     *       AT_LEAST_ONCE）两两互斥；</li>
     *   <li>INCREMENTAL_CHECKPOINT / UNALIGNED_CHECKPOINT 以 DURABLE_CHECKPOINT
     *       为前提。</li>
     * </ul>
     */
    public static List<GraphRequirement> validateRequirements(Collection<GraphRequirement> reqs) {
        List<GraphRequirement> canonical = canonicalRequirements(reqs);
        Set<GraphRequirement> set = new HashSet<>(canonical);
        int guarantees = 0;
        for (GraphRequirement g : new GraphRequirement[]{
                GraphRequirement.STRICT_EXACTLY_ONCE, GraphRequirement.EFFECTIVELY_ONCE,
                GraphRequirement.AT_LEAST_ONCE}) {
            if (set.contains(g)) {
                guarantees++;
            }
        }
        if (guarantees > 1) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "incompatible processing-guarantee requirements declared "
                            + "(STRICT_EXACTLY_ONCE / EFFECTIVELY_ONCE / AT_LEAST_ONCE are "
                            + "mutually exclusive): " + canonical);
        }
        if ((set.contains(GraphRequirement.INCREMENTAL_CHECKPOINT)
                || set.contains(GraphRequirement.UNALIGNED_CHECKPOINT))
                && !set.contains(GraphRequirement.DURABLE_CHECKPOINT)) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "INCREMENTAL_CHECKPOINT / UNALIGNED_CHECKPOINT require "
                            + "DURABLE_CHECKPOINT to be declared: " + canonical);
        }
        return canonical;
    }

    /**
     * IR → 旧模型需求列表的唯一投影方向（design §3.2 不变量：builder/runtime 只消费
     * IR；旧模型不得保留独立需求语义源）。
     */
    public static List<StreamRequirement> projectRequirements(GraphIR ir) {
        List<StreamRequirement> out = new ArrayList<>();
        // E3 R1 F5: the consumption path enforces the combination rules too — an
        // invalid combo cannot sneak through the only sanctioned legacy projection.
        for (GraphRequirement r : validateRequirements(ir.getRequirements())) {
            out.add(StreamRequirement.valueOf(r.name()));
        }
        return out;
    }

    /**
     * 状态声明闭环校验（WI2 数据模型面；三入口生产方在 WI3）：
     * <ul>
     *   <li>节点 id 唯一（重复 typed fail——确定性 stateName 派生以唯一 id 为前提）；</li>
     *   <li>名称唯一（重名 typed fail）；</li>
     *   <li>scope 必须是 {@link GraphStateScope} 的已知值（未知与未声明均 typed
     *       fail——E3 R1/R2 Major：三个 WI3 入口必须显式产出 scope，不存在静默兜底）；</li>
     *   <li>owner 必须引用 IR 内已声明的节点 id（悬空引用 typed fail）；</li>
     *   <li>反向闭环：{@code GraphNode.states[]} 引用的状态名必须已声明（双向悬空
     *       引用均 typed fail，E3 R1 F2）。</li>
     * </ul>
     */
    public static void validateStateDecls(GraphIR ir) {
        Map<String, String> nodeIds = new LinkedHashMap<>();
        if (ir.getOperators() != null) {
            for (var node : ir.getOperators()) {
                if (nodeIds.containsKey(node.getId())) {
                    throw invalidState("duplicate operator id '" + node.getId()
                            + "' (deterministic stateName derivation requires unique ids)");
                }
                nodeIds.put(node.getId(), node.getKind());
            }
        }
        // WI3: source/sink vertices own durable state too (enumerator/reader 位点、
        // participant 提交状态) — their ids are valid owner references.
        if (ir.getSources() != null) {
            for (var src : ir.getSources()) {
                // F-nop-stream-core-part2-04: source/sink ids participate in the
                // same uniqueness contract as operator ids — putIfAbsent silently
                // swallowed collisions, leaving state owner references ambiguous.
                if (nodeIds.containsKey(src.getId())) {
                    throw invalidState("source id '" + src.getId()
                            + "' duplicates an already declared node id");
                }
                nodeIds.put(src.getId(), "source");
            }
        }
        if (ir.getSinks() != null) {
            for (var sink : ir.getSinks()) {
                if (nodeIds.containsKey(sink.getId())) {
                    throw invalidState("sink id '" + sink.getId()
                            + "' duplicates an already declared node id");
                }
                nodeIds.put(sink.getId(), "sink");
            }
        }
        Set<String> declared = new HashSet<>();
        if (ir.getStates() != null) {
            for (GraphStateDecl d : ir.getStates()) {
                declared.add(d.getName());
            }
        }
        Set<String> seen = new HashSet<>();
        if (ir.getStates() == null) {
            return;
        }
        for (GraphStateDecl decl : ir.getStates()) {
            if (decl.getName() == null || decl.getName().isEmpty()) {
                throw invalidState("state decl is missing its name");
            }
            if (!seen.add(decl.getName())) {
                throw invalidState("duplicate state decl name '" + decl.getName() + "'");
            }
            if (decl.getScope() == null) {
                throw invalidState("state '" + decl.getName()
                        + "' declares no scope (WI2: every durable state declares its "
                        + "GraphStateScope — key/operator/enumerator/reader/participant)");
            }
            try {
                GraphStateScope.valueOf(decl.getScope());
            } catch (IllegalArgumentException e) {
                throw invalidState("state '" + decl.getName() + "' declares unknown scope '"
                        + decl.getScope() + "' (known values: key/operator/enumerator/reader/participant)");
            }
            if (decl.getOwner() == null || decl.getOwner().isEmpty()) {
                throw invalidState("state '" + decl.getName()
                        + "' is missing its owner node reference (WI2: every durable state "
                        + "declares its owning node id)");
            }
            if (!nodeIds.containsKey(decl.getOwner())) {
                throw invalidState("state '" + decl.getName() + "' references unknown owner node '"
                        + decl.getOwner() + "' (dangling state reference)");
            }
        }
        // E3 R1 F2: bidirectional closure — a node-referenced state name must be
        // declared (dangling node→state reference is the same contract hole).
        if (ir.getOperators() != null) {
            for (var node : ir.getOperators()) {
                // WI3: a framework-stateful node must NOT carry an empty states[]
                // sentinel entry rather than a complete declaration — derive() fills
                // these deterministically, so an empty list here means the declaration
                // was skipped, not that the node is stateless.
                if (GraphIRRuntimeFace.stateFamily(node.getKind()) != null
                        && (node.getStates() == null || node.getStates().isEmpty())) {
                    throw invalidState("stateful node '" + node.getId() + "' (kind '"
                            + node.getKind() + "') declares no state refs — an empty "
                            + "states[] must not stand in for a complete durable-state "
                            + "declaration (run GraphIRRuntimeFace.derive or declare states "
                            + "explicitly)");
                }
                if (node.getStates() == null) {
                    continue;
                }
                for (String ref : node.getStates()) {
                    if (!declared.contains(ref)) {
                        throw invalidState("node '" + node.getId() + "' references state '"
                                + ref + "' which is not declared in states[] (dangling "
                                + "node→state reference)");
                    }
                }
            }
        }
    }

    private static String knownNames() {
        StringBuilder sb = new StringBuilder();
        for (GraphRequirement r : GraphRequirement.values()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(r.name());
        }
        return sb.toString();
    }

    private static StreamException invalidRequirement(String detail) {
        return (StreamException) new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                "GraphIR requirements contract: " + detail);
    }

    private static StreamException invalidState(String detail) {
        return (StreamException) new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                "GraphIR state decl contract: " + detail);
    }
}
