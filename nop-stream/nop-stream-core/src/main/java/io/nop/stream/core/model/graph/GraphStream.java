/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

/**
 * IR 命名边。分区策略是边的属性（design §3.2：不存在 keyBy 虚拟节点——keyBy 顶点
 * 在 normalize 时摊平为上游边的 partitioning）。边有 schema 声明时参与构建期兼容性校验。
 */
@DataBean
public class GraphStream {

    private String id;

    private String fromOperator;

    private String toOperator;

    private EdgePartitioning partitioning;

    /**
     * 边行 schema（可选；声明后参与相邻边 schema 兼容性校验）。
     */
    private String schema;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getFromOperator() {
        return fromOperator;
    }

    public void setFromOperator(String fromOperator) {
        this.fromOperator = fromOperator;
    }

    public String getToOperator() {
        return toOperator;
    }

    public void setToOperator(String toOperator) {
        this.toOperator = toOperator;
    }

    public EdgePartitioning getPartitioning() {
        return partitioning;
    }

    public void setPartitioning(EdgePartitioning partitioning) {
        this.partitioning = partitioning;
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        this.schema = schema;
    }
}
