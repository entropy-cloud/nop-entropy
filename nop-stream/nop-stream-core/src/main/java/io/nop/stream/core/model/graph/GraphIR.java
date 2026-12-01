/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;
import io.nop.core.lang.json.JsonTool;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 图 IR（GraphIR）— nop-stream 语义的唯一事实源（graph-ir-and-builder-design.md §3.2）。
 *
 * <p>纯数据：不含算子实例、函数对象或已解引的 bean。DSL（.stream.xml / SQL）/ Java
 * DataStream API 的一切语义都归一化为本结构的 canonical 形态；指纹、部署一致性判定、
 * checkpoint 兼容门全部以本结构为对象。
 *
 * <p>不变量（design §3.2）：
 * <ol>
 *   <li>本包对 {@code io.nop.stream.**.operators}、函数接口、bean 类型零编译依赖
 *       （门禁：{@code TestGraphIRPurity} 与 {@code ai-dev/tools/check-stream-ir-purity.mjs}）。</li>
 *   <li>相同语义的 DSL 无论怎么写，normalize 结果逐字节相同（canonical form）。</li>
 *   <li>JSON 形态即持久化形态；金样文件入库作回归钉。</li>
 * </ol>
 */
@DataBean
public class GraphIR {

    /**
     * IR 结构版本。指纹版本升位、恢复兼容判定以此为基准（design §3.3：跨版本按显式迁移流程处理）。
     */
    public static final int IR_VERSION = 2;
        // v2 (2026-11-26): GraphNode.participant / GraphIR.lifecycle / GraphStream
        // edge-attribute fields added by the WI3 normalizer contract

    private int version = IR_VERSION;

    private List<GraphNode> operators = new ArrayList<>();

    /**
     * 命名边。分区策略是边的属性；不存在 keyBy 虚拟节点。
     */
    private List<GraphStream> streams = new ArrayList<>();

    private List<GraphSourceSpec> sources = new ArrayList<>();

    private List<GraphSinkSpec> sinks = new ArrayList<>();

    /**
     * 状态声明：状态是 IR 的一等公民，不是算子运行时的私有约定。
     */
    private List<GraphStateDecl> states = new ArrayList<>();

    /**
     * WI2 重开契约：运行需求纯枚举集合（{@link GraphRequirement}）——运行需求的唯一
     * canonical 集合。去重后按枚举声明顺序规范化；未知枚举名（字符串边界）与无法
     * 满足的组合 typed fail（校验入口 {@code io.nop.stream.core.model.GraphIRContracts}）。
     * {@code StreamModel}/{@code StreamComponents} 的需求列表只能由本集合投影，
     * 不得独立校验后覆盖。
     */
    private List<GraphRequirement> requirements = new ArrayList<>();

    /**
     * CEP 模式 spec（归一化后的 NFA 描述）；一个 CEP 节点可携带多个 pattern 并各自输出命名流。
     */
    private List<GraphPatternSpec> patterns = new ArrayList<>();

    /**
     * 生命周期回调（onStart/onEnd/onError 的 xpl 源码文本）；无声明为 null。
     */
    private Map<String, Object> lifecycle;

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public List<GraphNode> getOperators() {
        return operators;
    }

    public void setOperators(List<GraphNode> operators) {
        this.operators = operators;
    }

    public List<GraphStream> getStreams() {
        return streams;
    }

    public void setStreams(List<GraphStream> streams) {
        this.streams = streams;
    }

    public List<GraphSourceSpec> getSources() {
        return sources;
    }

    public void setSources(List<GraphSourceSpec> sources) {
        this.sources = sources;
    }

    public List<GraphSinkSpec> getSinks() {
        return sinks;
    }

    public void setSinks(List<GraphSinkSpec> sinks) {
        this.sinks = sinks;
    }

    public List<GraphStateDecl> getStates() {
        return states;
    }

    public void setStates(List<GraphStateDecl> states) {
        this.states = states;
    }

    public List<GraphRequirement> getRequirements() {
        return requirements;
    }

    public void setRequirements(List<GraphRequirement> requirements) {
        this.requirements = requirements;
    }

    public List<GraphPatternSpec> getPatterns() {
        return patterns;
    }

    public void setPatterns(List<GraphPatternSpec> patterns) {
        this.patterns = patterns;
    }

    public Map<String, Object> getLifecycle() {
        return lifecycle;
    }

    public void setLifecycle(Map<String, Object> lifecycle) {
        this.lifecycle = lifecycle;
    }

    /**
     * canonical JSON：确定性序列化结果。列表顺序由 normalize 保证；params 等 map 字段
     * 在 IR 类型内部按排序存放。同一语义的 IR 的此结果逐字节相同。
     */
    public String toCanonicalJson() {
        return JsonTool.serialize(this, false);
    }

    public static GraphIR parseCanonicalJson(String json) {
        return JsonTool.parseBeanFromText(json, GraphIR.class);
    }
}
