/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;



import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * WI3 重开契约：框架自有 durable state 与运行需求从 GraphIR 声明特征的确定性派生
 * （单一实现，三个入口共用——DSL normalize、程序化 GraphIRBuilder、Java ApiIrGraph
 * 在编译/装配前各自调用 {@link #derive(GraphIR)}）。
 *
 * <p>派生规则（确定性：stateName = 节点 id + "-" + 用途后缀）：
 * <ul>
 *   <li>source → {@code <id>-enumerator-state}（ENUMERATOR）+ {@code <id>-reader-state}
 *       （READER）；</li>
 *   <li>window/aggregate/reduce 族算子 → {@code <id>-keyed-state}（KEYED）；</li>
 *   <li>join 族算子 → {@code <id>-join-state}（KEYED）；</li>
 *   <li>cep/pattern 族算子 → {@code <id>-pattern-state}（OPERATOR）；</li>
 *   <li>sink 且 commitProtocol ≠ none → {@code <id>-commit-state}（PARTICIPANT）。</li>
 * </ul>
 * 用户有状态 UDF 的 keyed state 无法静态派生——其缺声明由 Provider setup 期的
 * 声明/实际双向校验 typed fail（WI6 面），不在此处猜声明。
 *
 * <p>需求派生：存在框架状态 → STATEFUL_PROCESSING；存在 KEYED 状态 →
 * KEYED_STATE_PROCESSING；sink commitProtocol → 对应 commit 需求；commit 状态存在 →
 * DURABLE_CHECKPOINT。全部经 {@link GraphIRContracts} 规范化并在结束后 typed 校验
 * （派生结果必须自洽——这是「有状态算子缺声明 typed fail」的编译面形态）。
 */
public final class GraphIRRuntimeFace {

    private GraphIRRuntimeFace() {
    }

    public static GraphIR derive(GraphIR ir) {
        // Explicit user declarations are authoritative: derive NEVER mutates a
        // user-declared state (the pre-fix computeIfAbsent-then-overwrite hijacked
        // scope/owner of same-named declarations) and NEVER silently dedupes
        // duplicate user names (the pre-fix put-seeding last-wins collapsed two
        // same-named declarations with different schemas, making the documented
        // validateStateDecls duplicate-name typed-fail unreachable through the
        // pipeline — audit 2026-12-30). Duplicates are preserved in the output so
        // the authoritative validator (always invoked right after derive at the
        // three sanctioned entries) typed-fails on them.
        Map<String, GraphStateDecl> byName = new LinkedHashMap<>();
        java.util.Set<String> userDeclaredNames = new java.util.HashSet<>();
        List<GraphStateDecl> userStates = new ArrayList<>();
        if (ir.getStates() != null) {
            for (GraphStateDecl d : ir.getStates()) {
                userStates.add(d);
                userDeclaredNames.add(d.getName());
                byName.putIfAbsent(d.getName(), d);
            }
        }

        boolean hasOperatorState = false;
        boolean hasKeyedState = false;
        boolean hasCommitState = false;

        List<GraphStateDecl> frameworkStates = new ArrayList<>();

        if (ir.getSources() != null) {
            for (GraphSourceSpec src : ir.getSources()) {
                hasOperatorState = true;
                configureFrameworkState(ensureFrameworkState(frameworkStates, byName,
                        src.getId() + "-enumerator-state"), userDeclaredNames,
                        GraphStateScope.ENUMERATOR, "MAP", src.getId());
                configureFrameworkState(ensureFrameworkState(frameworkStates, byName,
                        src.getId() + "-reader-state"), userDeclaredNames,
                        GraphStateScope.READER, "MAP", src.getId());
            }
        }

        if (ir.getOperators() != null) {
            for (GraphNode node : ir.getOperators()) {
                String family = stateFamily(node.getKind());
                if (family == null) {
                    continue;
                }
                hasOperatorState = true;
                String name = node.getId() + "-" + family;
                GraphStateDecl decl = ensureFrameworkState(frameworkStates, byName, name);
                if (!userDeclaredNames.contains(name)) {
                    decl.setOwner(node.getId());
                    switch (family) {
                        case "keyed-state" -> {
                            decl.setScope(GraphStateScope.KEYED.name());
                            hasKeyedState = true;
                        }
                        case "join-state" -> {
                            decl.setScope(GraphStateScope.KEYED.name());
                            hasKeyedState = true;
                        }
                        default -> decl.setScope(GraphStateScope.OPERATOR.name());
                    }
                }
                // the node reference backfill always applies (bidirectional closure)
                if (!node.getStates().contains(name)) {
                    node.getStates().add(name);
                }
            }
        }

        if (ir.getSinks() != null) {
            for (GraphSinkSpec sink : ir.getSinks()) {
                String protocol = sink.getCommitProtocol();
                if (protocol == null || "none".equals(protocol)) {
                    continue;
                }
                hasOperatorState = true;
                hasCommitState = true;
                configureFrameworkState(ensureFrameworkState(frameworkStates, byName,
                        sink.getId() + "-commit-state"), userDeclaredNames,
                        GraphStateScope.PARTICIPANT, "VALUE", sink.getId());
            }
        }

        List<GraphStateDecl> states = new ArrayList<>(userStates);
        states.addAll(frameworkStates);
        states.sort((a, b) -> a.getName().compareTo(b.getName()));
        ir.setStates(states);

        List<GraphRequirement> reqs = new ArrayList<>(ir.getRequirements());
        if (hasOperatorState && !reqs.contains(GraphRequirement.STATEFUL_PROCESSING)) {
            reqs.add(GraphRequirement.STATEFUL_PROCESSING);
        }
        if (hasKeyedState && !reqs.contains(GraphRequirement.KEYED_STATE_PROCESSING)) {
            reqs.add(GraphRequirement.KEYED_STATE_PROCESSING);
        }
        if (hasCommitState && !reqs.contains(GraphRequirement.DURABLE_CHECKPOINT)) {
            reqs.add(GraphRequirement.DURABLE_CHECKPOINT);
        }
        if (ir.getSinks() != null) {
            for (GraphSinkSpec sink : ir.getSinks()) {
                GraphRequirement commit = commitRequirement(sink.getCommitProtocol());
                if (commit != null && !reqs.contains(commit)) {
                    reqs.add(commit);
                }
            }
        }
        ir.setRequirements(canonicalRequirements(reqs));

        // NOTE: purity gate — this type stays PURE. The typed contract checks
        // (validateStateDecls / validateRequirements) run at the non-pure call
        // sites (normalize / environment compile entries, model-package
        // GraphIRContracts). The derivation itself is deterministic and
        // self-consistent by construction.
        return ir;
    }

    /** pure canonical form: dedup + declaration order (mirror of GraphIRContracts
     *  canonicalRequirements; the model-package validator owns the typed checks). */
    private static List<GraphRequirement> canonicalRequirements(List<GraphRequirement> reqs) {
        java.util.Set<GraphRequirement> distinct = new java.util.HashSet<>(reqs);
        List<GraphRequirement> out = new ArrayList<>(distinct);
        out.sort(java.util.Comparator.comparingInt(GraphRequirement::ordinal));
        return out;
    }

    /**
     * Framework-declared state accessor. A name already declared by the user is
     * left UNTOUCHED (explicit declaration wins — same rule as GraphIRBuilder's
     * "explicit overrides still win" contract): no framework duplicate is created
     * and no scope/owner/kind is overwritten. The framework decl object is created
     * only when the name is not user-declared.
     */
    private static GraphStateDecl ensureFrameworkState(List<GraphStateDecl> frameworkStates,
                                                       Map<String, GraphStateDecl> byName, String name) {
        GraphStateDecl existing = byName.get(name);
        if (existing != null) {
            return existing;
        }
        GraphStateDecl d = new GraphStateDecl();
        d.setName(name);
        d.setKind("MAP");
        frameworkStates.add(d);
        byName.put(name, d);
        return d;
    }

    /**
     * Applies the framework's scope/kind/owner to a FRAMEWORK-declared state. A
     * user-declared same-named entry is deliberately left untouched — an incomplete
     * explicit declaration fails the contract validation (fail-closed), it is never
     * silently repaired here.
     */
    private static void configureFrameworkState(GraphStateDecl decl,
                                                java.util.Set<String> userDeclaredNames,
                                                GraphStateScope scope, String kind, String owner) {
        if (userDeclaredNames.contains(decl.getName())) {
            return;
        }
        decl.setScope(scope.name());
        decl.setKind(kind);
        decl.setOwner(owner);
    }

    /**
     * 框架自有状态的 kind 族名 → 状态名后缀；非框架状态算子返回 null（用户有状态
     * UDF 的声明归 Provider setup 双向校验）。public：编译面校验
     * {@code GraphIRContracts.validateStateDecls} 用同一分类禁止「空 states 占位
     * 冒充完整声明」。
     */
    public static String stateFamily(String kind) {
        if (kind == null) {
            return null;
        }
        String k = kind.toLowerCase(java.util.Locale.ROOT);
        if (k.contains("window") || k.contains("aggregate") || k.contains("reduce")) {
            return "keyed-state";
        }
        if (k.contains("join")) {
            return "join-state";
        }
        if (k.contains("cep") || k.contains("pattern")) {
            return "pattern-state";
        }
        return null;
    }

    private static GraphRequirement commitRequirement(String commitProtocol) {
        if (commitProtocol == null) {
            return null;
        }
        return switch (commitProtocol) {
            case "two-phase-commit" -> GraphRequirement.TWO_PHASE_COMMIT_SINK;
            case "staged-atomic-commit" -> GraphRequirement.STAGED_ATOMIC_COMMIT_SINK;
            case "outbox-epoch-log" -> GraphRequirement.OUTBOX_EPOCH_LOG_SINK;
            default -> null;
        };
    }
}
