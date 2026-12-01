/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.cluster;

import java.io.Serializable;

import io.nop.api.core.annotations.data.DataBean;

@DataBean
public class NodeInfo implements Serializable {

    private static final long serialVersionUID = 1L;

    private String nodeId;
    private String endpoint;
    private int capacity;
    private long registeredAt;
    private long lastHeartbeatAt;
    /**
     * WI6 节点替换恢复（fenced-rotation 专项）：TM 进程实例 id（每次进程启动生成
     * UUID）。同名节点重启会产生新 instanceId——coordinator 据此区分「同一进程
     * 续租」与「进程已被替换」，后者触发节点替换恢复（fencing rotation），堵住
     * 续租掩蔽 lease 过期的检测缺口。空 = 旧版本注册（视为同一实例）。
     */
    private String instanceId;

    public NodeInfo() {
    }

    public NodeInfo(String nodeId, String endpoint, int capacity, long registeredAt, long lastHeartbeatAt) {
        this.nodeId = nodeId;
        this.endpoint = endpoint;
        this.capacity = capacity;
        this.registeredAt = registeredAt;
        this.lastHeartbeatAt = lastHeartbeatAt;
    }

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public int getCapacity() {
        return capacity;
    }

    public void setCapacity(int capacity) {
        this.capacity = capacity;
    }

    public long getRegisteredAt() {
        return registeredAt;
    }

    public void setRegisteredAt(long registeredAt) {
        this.registeredAt = registeredAt;
    }

    public long getLastHeartbeatAt() {
        return lastHeartbeatAt;
    }

    public void setLastHeartbeatAt(long lastHeartbeatAt) {
        this.lastHeartbeatAt = lastHeartbeatAt;
    }
}
