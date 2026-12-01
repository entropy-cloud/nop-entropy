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
 * source 连接器 spec。connector 以声明名引用（连接器注册表解析）；split/脚本形态的
 * 连接器体以源码字符串保留。
 */
@DataBean
public class GraphSourceSpec {

    private String id;

    private String connector;

    private Map<String, Object> params = new TreeMap<>();

    private int parallelism = 1;

    /**
     * source 节点是否可按 split 分片扩展并行度（shardable 声明；design §3.5）。
     */
    private boolean shardable;

    private List<String> outputs = new ArrayList<>();

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getConnector() {
        return connector;
    }

    public void setConnector(String connector) {
        this.connector = connector;
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public void setParams(Map<String, Object> params) {
        this.params = params == null ? null : new TreeMap<>(params);
    }

    public int getParallelism() {
        return parallelism;
    }

    public void setParallelism(int parallelism) {
        this.parallelism = parallelism;
    }

    public boolean isShardable() {
        return shardable;
    }

    public void setShardable(boolean shardable) {
        this.shardable = shardable;
    }

    public List<String> getOutputs() {
        return outputs;
    }

    public void setOutputs(List<String> outputs) {
        this.outputs = outputs;
    }
}
