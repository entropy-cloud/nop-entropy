/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

import java.util.Map;
import java.util.TreeMap;

/**
 * CEP 模式 spec：归一化后的 NFA 声明描述。一个 CEP 节点可携带多个 pattern 并各自
 * 输出命名流（消除「多模式复制整条链」）。
 */
@DataBean
public class GraphPatternSpec {

    private String id;

    /**
     * 所属 CEP 节点 id。
     */
    private String operatorId;

    /**
     * pattern 声明内容（名称、conditions 中的表达式源码、quantifier、within 等——均为纯数据）。
     */
    private Map<String, Object> spec = new TreeMap<>();

    /**
     * 本 pattern 的输出命名流 id。
     */
    private String output;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(String operatorId) {
        this.operatorId = operatorId;
    }

    public Map<String, Object> getSpec() {
        return spec;
    }

    public void setSpec(Map<String, Object> spec) {
        this.spec = spec == null ? null : new TreeMap<>(spec);
    }

    public String getOutput() {
        return output;
    }

    public void setOutput(String output) {
        this.output = output;
    }
}
