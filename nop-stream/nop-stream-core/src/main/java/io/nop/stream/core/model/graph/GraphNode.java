/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * IR 算子节点。{@code kind} 是声明式算子种类名（字符串，非 Java 类型）；
 * 用户逻辑只以三种形态出现（design §一 5）：bean 名引用、表达式源码、声明式算子——
 * 均以字符串形式存于 {@code params}，IR 不解引、不持有任何可执行对象。
 *
 * <p>节点身份 = {@code id}（DSL 必填 / Java API 确定性派生）。节点通过 {@code as}
 * 产出命名流、通过 {@code input} 绑定消费命名流（Delta 友好：插入节点只需改写一个绑定）。
 */
@DataBean
public class GraphNode {

    private String id;

    private String kind;

    /**
     * 算子参数。bean 名 / xpl 源码原样保留为引用字符串。内部按 key 排序存放以保证 canonical 序列化稳定。
     */
    private Map<String, Object> params = new TreeMap<>();

    /**
     * 声明式分片能力（graph-ir design §3.5，WI5 新增声明属性，E3 人审面）：
     * {@code TRUE} = 端点声明了 per-subtask 分片语义；{@code FALSE} = 单写端点，
     * 禁止并行度 > 1；{@code null} = 未声明（builder 装配期按 bean 类型探测回填，
     * DSL 显式声明可覆盖；setup 期声明与实际能力不一致 fail-closed）。
     */
    private Boolean shardable;

    /**
     * keying 声明（keyBy 摊平后的归属）；null 表示非 keyed。
     */
    private KeyingSpec keying;

    /**
     * 窗口声明（窗口注册表内联展开后的全量 spec）；null 表示非窗口算子。
     */
    private WindowSpec window;

    /**
     * WI2 重开契约：join 结构参数 typed spec（窗口/超时改变 join 匹配与状态布局，
     * design §3.3 结构参数投影规则）；null 表示非 join 算子。
     */
    private JoinSpec join;

    /**
     * 引用的状态声明名（对应 {@link GraphIR#getStates()} 中的 name）。
     */
    private List<String> states = new ArrayList<>();

    private int parallelism = 1;

    private boolean parallelismLocked;

    /**
     * 声明：本节点参与 checkpoint 提交协议（DSL checkpointParticipants 命名后归一化为此标志）。
     */
    private boolean participant;

    /**
     * 本节点产出的命名流 id 列表。
     */
    private List<String> outputs = new ArrayList<>();

    /**
     * 消费的命名流 id（单输入节点）；多输入节点（join/union）用 {@code inputs}。
     */
    private String input;

    /**
     * 多输入节点的全部输入命名流 id（含 {@code input} 对应的那条）。
     */
    private List<String> inputs = new ArrayList<>();

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public Boolean getShardable() {
        return shardable;
    }

    public void setShardable(Boolean shardable) {
        this.shardable = shardable;
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public void setParams(Map<String, Object> params) {
        this.params = params == null ? null : new TreeMap<>(params);
    }

    public KeyingSpec getKeying() {
        return keying;
    }

    public void setKeying(KeyingSpec keying) {
        this.keying = keying;
    }

    public WindowSpec getWindow() {
        return window;
    }

    public void setWindow(WindowSpec window) {
        this.window = window;
    }

    public JoinSpec getJoin() {
        return join;
    }

    public void setJoin(JoinSpec join) {
        this.join = join;
    }

    public List<String> getStates() {
        return states;
    }

    public void setStates(List<String> states) {
        // F-nop-stream-core-part2-05: a null collection dereferenced later
        // (hashFace / derive / contracts) as a bare NPE — normalize to empty.
        this.states = states != null ? states : new ArrayList<>();
    }

    public int getParallelism() {
        return parallelism;
    }

    public void setParallelism(int parallelism) {
        this.parallelism = parallelism;
    }

    public boolean isParallelismLocked() {
        return parallelismLocked;
    }

    public void setParallelismLocked(boolean parallelismLocked) {
        this.parallelismLocked = parallelismLocked;
    }

    public boolean isParticipant() {
        return participant;
    }

    public void setParticipant(boolean participant) {
        this.participant = participant;
    }

    public List<String> getOutputs() {
        return outputs;
    }

    public void setOutputs(List<String> outputs) {
        this.outputs = outputs;
    }

    public String getInput() {
        return input;
    }

    public void setInput(String input) {
        this.input = input;
    }

    public List<String> getInputs() {
        return inputs;
    }

    public void setInputs(List<String> inputs) {
        this.inputs = inputs;
    }
}
