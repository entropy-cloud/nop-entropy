/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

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
    public static final int CLASSIFICATION_VERSION = 2;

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
            "name", "displayName", "description", "bean", "sinkBean",
            // 值级元数据声明（INSERT 记录 stamping 的 tableId）——输出数据面，
            // 不改变持久状态布局/恢复位点（WI6 source tableId 值级元数据优先）
            "declaredTableId",
            // xpl/逻辑引用与类型声明面（非恢复/提交语义）
            "source", "outputType", "inputType");

    /** sink 连接器：提交边界类（STRUCTURAL）。 */
    private static final Set<String> SINK_STRUCTURAL = Set.of(
            "topic", "partitions", "ledgerNamespace", "ledgerTable",
            "commitOrdering", "transactionBoundary", "table", "schemaVersion");

    /** join 暂留 params 的结构键（typed spec 为 JoinSpec；此处兜底历史 DSL 形态）。 */
    private static final Set<String> JOIN_STRUCTURAL = Set.of(
            "windowMs", "timeoutMs", "window", "timeout",
            // join 类型（inner/outer）改变匹配语义与缓冲状态边界
            "joinType",
            // join 键表达式改变匹配语义与缓冲状态 keying（DSL leftKey/rightKey 暂留形态）
            "leftKeyExprs", "rightKeyExprs", "leftKey", "rightKey",
            // 双侧超时（DSL inlineJoin 归一产物）——匹配语义与缓冲状态边界
            "leftTimeout", "rightTimeout",
            // Plan 2648: 显式 side 绑定（指向入边 id 的引用面）——join side 分派契约
            // 是声明结构面；引用的边 id 变化即拓扑/语义变化，必须入指纹投影。
            // （分类为 structural：改绑 left/right 输入改变匹配与缓冲语义。）
            "leftInput", "rightInput");

    /** keyBy / 窗口 / CEP 节点：布局键已由 typed spec 承载，params 侧仅排除引用面。 */
    private static final Set<String> STATEFUL_EXCLUDED = Set.of(
            "bean", "script", "name", "displayName", "description",
            // xpl 逻辑源引用（DSL <source> 文本体）——与无状态面同一豁免（E3 R1 m1）
            "source",
            // 函数对象引用（API 面 functionRef / legacy function 键）——逻辑引用面
            "function", "fn", "windowFn", "aggFn", "keySelector",
            // 聚合表达式文本（SQL 入口 <aggregate expr>）——逻辑引用面，状态布局由
            // 累加器类型决定而非表达式文本
            "expr",
            // 函数注册表 id（SQL/声明注册表引用）——逻辑引用面
            "fnId", "schemaId",
            // 声明注册表引用（pattern 在 patterns[] 规范化投影中单独入面）
            "patternRef",
            // joinSideTag 侧标记函数的键表达式引用——join 键的结构面已由 join 节点的
            // leftKeyExprs/rightKeyExprs 入面，此处仅为逻辑引用（重复投影无语义增量）
            "keyExprs",
            // joinSideTag 侧别标记（left/right 侧路由标签）——逻辑引用面
            "side");

    private static final Map<String, Set<String>> STRUCTURAL_BY_KIND_PREFIX = Map.of(
            "join", JOIN_STRUCTURAL);

    /**
     * 跨 kind 显式结构键：改变结果语义的确定性参数（E3 R1 m5——不允许依赖
     * 无状态面「未知即排除」的隐式兜底）。{@code watermarkInterval} 改变窗口
     * 触发/迟到语义，必须进入指纹投影。
     */
    private static final Set<String> GLOBAL_STRUCTURAL = Set.of("watermarkInterval");

    /**
     * 键分类。{@code kind} 为节点 kind 或连接器 kind（source/sink 的 connector 值）；
     * {@code isConnectorSource}/{@code isConnectorSink} 仅在连接器面为 true。
     * 返回 UNKNOWN 表示无法归类——调用方对有状态 kind 必须 typed fail。
     */
    public static Category classify(String kind, String key,
                                    boolean isConnectorSource, boolean isConnectorSink) {
        if (key == null) {
            return Category.UNKNOWN;
        }
        // kind 为 null（未声明 connector kind）时仍按键表分类——裸 spec fixture
        // 与旧版 IR 不因缺 connector 声明而逃过 fail-closed 判定
        String k = kind == null ? "" : kind.toLowerCase();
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
        if (isJoinFamily(k)) {
            if (JOIN_STRUCTURAL.contains(key) || GLOBAL_STRUCTURAL.contains(key)) {
                // E3 R2 Minor-1：GLOBAL_STRUCTURAL 与 join 白名单同一谓词面——
                // structuralWhitelist 已向 join 族通告全局结构键，classify 必须一致
                return Category.STRUCTURAL;
            }
            if (STATEFUL_EXCLUDED.contains(key)) {
                return Category.EXCLUDED;
            }
            return Category.UNKNOWN;
        }
        if (GLOBAL_STRUCTURAL.contains(key)) {
            return Category.STRUCTURAL;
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
        if (isJoinFamily(kind == null ? null : kind.toLowerCase())) {
            Set<String> out = new java.util.TreeSet<>(JOIN_STRUCTURAL);
            out.addAll(GLOBAL_STRUCTURAL);
            return out;
        }
        return GLOBAL_STRUCTURAL;
    }

    /** kind 族名匹配：族名可为前缀（join）或词位（equi-join），统一按包含匹配——
     *  classify 与 structuralWhitelist 必须使用同一谓词（E3 R1/R2 Major：两处
     *  匹配不一致会让 WI4 白名单投影静默漏掉 equi-join 的结构参数）。 */
    private static boolean isJoinFamily(String k) {
        return k != null && k.contains("join");
    }
}
