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
 * 状态声明：CEP、窗口、join、用户 keyed/operator state、source enumerator/reader
 * 位点与 sink participant 持久状态的统一表达（design §3.2——状态是 IR 的一等公民）。
 * keySchema/valueSchema 进入指纹哈希面（design §3.3：顶层状态声明仅投影
 * name/kind/keySchema/valueSchema，TTL 不参与）。
 */
@DataBean
public class GraphStateDecl {

    private String name;

    /**
     * VALUE / LIST / MAP / REDUCING 等（状态类型轴）。
     */
    private String kind;

    /**
     * WI2 重开契约：durable state 归属类别（{@link GraphStateScope} 的 name——
     * KEYED/OPERATOR/ENUMERATOR/READER/PARTICIPANT）；null = 未声明（由校验入口
     * 按契约兜底或 typed fail，IR 包保持纯数据）。
     */
    private String scope;

    /**
     * WI2 重开契约：所属节点的稳定引用（对应 {@link GraphNode#getId()}）。
     * 悬空引用 typed fail（校验入口在 model 包）。
     */
    private String owner;

    private String keySchema;

    private String valueSchema;

    private Long ttlMs;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        this.kind = kind;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public String getOwner() {
        return owner;
    }

    public void setOwner(String owner) {
        this.owner = owner;
    }

    public String getKeySchema() {
        return keySchema;
    }

    public void setKeySchema(String keySchema) {
        this.keySchema = keySchema;
    }

    public String getValueSchema() {
        return valueSchema;
    }

    public void setValueSchema(String valueSchema) {
        this.valueSchema = valueSchema;
    }

    public Long getTtlMs() {
        return ttlMs;
    }

    public void setTtlMs(Long ttlMs) {
        this.ttlMs = ttlMs;
    }
}
