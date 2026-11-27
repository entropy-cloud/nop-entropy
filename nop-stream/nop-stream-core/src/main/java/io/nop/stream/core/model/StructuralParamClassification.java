/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model;

import java.util.Map;
import java.util.Set;

/**
 * WI2 重开契约（graph-ir-and-builder-design.md §3.3 结构参数投影规则 / 连接器参数
 * 分类）：GraphNode.params 与 source/sink params 的按 kind 版本化分类表。
 *
 * <ul>
 *   <li>{@link Category#STRUCTURAL}——改变持久状态布局 / key group / 窗口解释 /
 *       join 匹配与超时 / source-sink 恢复位点或提交边界，必须进入指纹投影
 *       （typed spec 优先；暂留 params 的键按本表白名单投影，WI4 接线）；</li>
 *   <li>{@link Category#EXCLUDED}——逻辑引用（bean/xpl 源码）、显示名、流控与
 *       部署调优、连接地址/凭据/网络参数，不进入指纹；</li>
 *   <li>{@link Category#UNKNOWN}——无法归类的键。对<b>有状态</b> kind typed fail，
 *       禁止以"当前未投影"放行恢复。</li>
 * </ul>
 *
 * <p>影响状态布局或部署合法性的新键加入分类时必须升位 {@link #CLASSIFICATION_VERSION}，
 * 并触发 hashFace 升位（design §3.3）。typed spec 字段（WindowSpec / JoinSpec /
 * KeyingSpec / GraphPatternSpec）不在本表内——它们天然结构化。
 */
public final class StructuralParamClassification {

    /**
     * 分类表版本：任何键的类别变更（尤其 EXCLUDED→STRUCTURAL）都必须升位，
     * 并联动 hashFaceVersion 升位（WI4）。
     */
    public static final int CLASSIFICATION_VERSION = 1;

    public enum Category { STRUCTURAL, EXCLUDED, UNKNOWN }

    private StructuralParamClassification() {
    }

    /** 无状态执行面的参数（map/filter/process 的逻辑引用与显示名等）。 */
    private static final Set<String> STATELESS_EXCLUDED = Set.of(
            "bean", "script", "source", "name", "displayName", "description",
            "outputName");

    /** source 连接器：恢复位点/提交边界类（STRUCTURAL）。 */
    private static final Set<String> SOURCE_STRUCTURAL = Set.of(
            "topic", "partitions", "startOffset", "startupMode", "splitBounds",
            "ledgerNamespace", "ledgerTable", "groupId");

    /** source/sink 共有：连接与部署参数（EXCLUDED）。 */
    private static final Set<String> CONNECTOR_EXCLUDED = Set.of(
            "bootstrapServers", "endpoint", "url", "address", "host", "port",
            "username", "password", "credential", "secret", "certPath", "token",
            "retry", "poolSize", "timeoutMs", "requestTimeoutMs",
            "name", "displayName", "description", "bean", "sinkBean");

    /** sink 连接器：提交边界类（STRUCTURAL）。 */
    private static final Set<String> SINK_STRUCTURAL = Set.of(
            "topic", "partitions", "ledgerNamespace", "ledgerTable",
            "commitOrdering", "transactionBoundary", "table", "schemaVersion");

    /** join 暂留 params 的结构键（typed spec 为 JoinSpec；此处兜底历史 DSL 形态）。 */
    private static final Set<String> JOIN_STRUCTURAL = Set.of(
            "windowMs", "timeoutMs", "window", "timeout");

    /** keyBy / 窗口 / CEP 节点：布局键已由 typed spec 承载，params 侧仅排除引用面。 */
    private static final Set<String> STATEFUL_EXCLUDED = Set.of(
            "bean", "script", "source", "name", "displayName", "description");

    private static final Map<String, Set<String>> STRUCTURAL_BY_KIND_PREFIX = Map.of(
            "join", JOIN_STRUCTURAL);

    /**
     * 键分类。{@code kind} 为节点 kind 或连接器 kind（source/sink 的 connector 值）；
     * {@code isConnectorSource}/{@code isConnectorSink} 仅在连接器面为 true。
     * 返回 UNKNOWN 表示无法归类——调用方对有状态 kind 必须 typed fail。
     */
    public static Category classify(String kind, String key,
                                    boolean isConnectorSource, boolean isConnectorSink) {
        if (kind == null || key == null) {
            return Category.UNKNOWN;
        }
        String k = kind.toLowerCase();
        if (isConnectorSource || isConnectorSink) {
            if (CONNECTOR_EXCLUDED.contains(key)) {
                return Category.EXCLUDED;
            }
            if (isConnectorSource && SOURCE_STRUCTURAL.contains(key)) {
                return Category.STRUCTURAL;
            }
            if (isConnectorSink && SINK_STRUCTURAL.contains(key)) {
                return Category.STRUCTURAL;
            }
            return Category.UNKNOWN;
        }
        for (Map.Entry<String, Set<String>> e : STRUCTURAL_BY_KIND_PREFIX.entrySet()) {
            // kind 族名可为前缀（join）或词位（equi-join），按包含匹配
            if (k.contains(e.getKey())) {
                if (e.getValue().contains(key)) {
                    return Category.STRUCTURAL;
                }
                if (STATEFUL_EXCLUDED.contains(key)) {
                    return Category.EXCLUDED;
                }
                return Category.UNKNOWN;
            }
        }
        if (SOURCE_STRUCTURAL.contains(key) || SINK_STRUCTURAL.contains(key)) {
            // 连接器结构键出现在非连接器 kind 上属于误用：交由调用方按有状态/无状态裁定
            return Category.UNKNOWN;
        }
        if (STATEFUL_EXCLUDED.contains(key) || STATELESS_EXCLUDED.contains(key)) {
            return Category.EXCLUDED;
        }
        return Category.UNKNOWN;
    }

    /**
     * 某一 kind 暂留 params 的结构参数白名单（design §3.3：按 kind 版本化显式白名单）。
     */
    public static Set<String> structuralWhitelist(String kind) {
        for (Map.Entry<String, Set<String>> e : STRUCTURAL_BY_KIND_PREFIX.entrySet()) {
            if (kind != null && kind.toLowerCase().startsWith(e.getKey())) {
                return e.getValue();
            }
        }
        return Set.of();
    }
}
