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
 * sink 连接器 spec。2PC/提交协议能力是**显式声明**（design §3.2：参与者在 IR 层是
 * 声明而非推导——现状由运行时探测 function 实例得出的机制废止）；setup 期校验实际
 * function 能力与声明一致，不一致 fail-fast。
 */
@DataBean
public class GraphSinkSpec {

    private String id;

    private String connector;

    private Map<String, Object> params = new TreeMap<>();

    private int parallelism = 1;

    /**
     * 消费的命名流 id。
     */
    private String input;

    /**
     * 声明：本 sink 是否为事务参与者（exactly-once 2PC 提交协议）。
     */
    private boolean participant;

    /**
     * 声明的提交协议（如 none / two-phase-commit / idempotent-upsert）。
     */
    private String commitProtocol;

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

    public String getInput() {
        return input;
    }

    public void setInput(String input) {
        this.input = input;
    }

    public boolean isParticipant() {
        return participant;
    }

    public void setParticipant(boolean participant) {
        this.participant = participant;
    }

    public String getCommitProtocol() {
        return commitProtocol;
    }

    public void setCommitProtocol(String commitProtocol) {
        this.commitProtocol = commitProtocol;
    }
}
