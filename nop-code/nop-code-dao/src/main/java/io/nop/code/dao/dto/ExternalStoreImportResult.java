package io.nop.code.dao.dto;

import io.nop.api.core.annotations.data.DataBean;

import java.util.List;

/**
 * 外部 analysis-store 导入结果（NopCodeIndex__importExternalStore 的返回 DTO）。
 *
 * <p>imported/gapEdges 为实际写入的 resolved 边与 gap 行数；dedupedEdges 为同 5 列键同载荷被折叠的重复行数；
 * isolatedNodes 为不被任何 edge/gap 引用的已声明节点数；bridgedNodes 有界 100 条，bridgedNodeCount 为全量计数。
 */
@DataBean
public class ExternalStoreImportResult {

    private int imported;
    private int gapEdges;
    private int isolatedNodes;
    private int dedupedEdges;
    private List<BridgedNode> bridgedNodes;
    private int bridgedNodeCount;
    private String formatVersion;
    private String sourceSystem;

    public int getImported() {
        return imported;
    }

    public void setImported(int imported) {
        this.imported = imported;
    }

    public int getGapEdges() {
        return gapEdges;
    }

    public void setGapEdges(int gapEdges) {
        this.gapEdges = gapEdges;
    }

    public int getIsolatedNodes() {
        return isolatedNodes;
    }

    public void setIsolatedNodes(int isolatedNodes) {
        this.isolatedNodes = isolatedNodes;
    }

    public int getDedupedEdges() {
        return dedupedEdges;
    }

    public void setDedupedEdges(int dedupedEdges) {
        this.dedupedEdges = dedupedEdges;
    }

    public List<BridgedNode> getBridgedNodes() {
        return bridgedNodes;
    }

    public void setBridgedNodes(List<BridgedNode> bridgedNodes) {
        this.bridgedNodes = bridgedNodes;
    }

    public int getBridgedNodeCount() {
        return bridgedNodeCount;
    }

    public void setBridgedNodeCount(int bridgedNodeCount) {
        this.bridgedNodeCount = bridgedNodeCount;
    }

    public String getFormatVersion() {
        return formatVersion;
    }

    public void setFormatVersion(String formatVersion) {
        this.formatVersion = formatVersion;
    }

    public String getSourceSystem() {
        return sourceSystem;
    }

    public void setSourceSystem(String sourceSystem) {
        this.sourceSystem = sourceSystem;
    }

    /**
     * 桥接节点：外部 node id 命中了平台已有 id 集合。
     */
    @DataBean
    public static class BridgedNode {
        private String nodeId;
        private String externalType;
        private List<String> platformKinds;

        public BridgedNode() {
        }

        public BridgedNode(String nodeId, String externalType, List<String> platformKinds) {
            this.nodeId = nodeId;
            this.externalType = externalType;
            this.platformKinds = platformKinds;
        }

        public String getNodeId() {
            return nodeId;
        }

        public void setNodeId(String nodeId) {
            this.nodeId = nodeId;
        }

        public String getExternalType() {
            return externalType;
        }

        public void setExternalType(String externalType) {
            this.externalType = externalType;
        }

        public List<String> getPlatformKinds() {
            return platformKinds;
        }

        public void setPlatformKinds(List<String> platformKinds) {
            this.platformKinds = platformKinds;
        }
    }
}
