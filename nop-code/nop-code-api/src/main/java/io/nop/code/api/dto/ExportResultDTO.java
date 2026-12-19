package io.nop.code.api.dto;

import java.io.Serializable;

import io.nop.api.core.annotations.data.DataBean;
@DataBean
public class ExportResultDTO implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 序列化兜底默认值；权威为 ICodeIndexExporter.FORMAT_VERSION，exporter 总会覆盖 */
    private int formatVersion = 1;
    private String indexId;
    /** split=false 时填充：单文件 JSON 字符串 */
    private String singleJson;
    /** split=true 时填充：artifact 目录 <artifactRoot>/<indexId>-<epochMillis> */
    private String artifactDir;
    private ExportStatsDTO stats;

    public int getFormatVersion() {
        return formatVersion;
    }

    public void setFormatVersion(int formatVersion) {
        this.formatVersion = formatVersion;
    }

    public String getIndexId() {
        return indexId;
    }

    public void setIndexId(String indexId) {
        this.indexId = indexId;
    }

    public String getSingleJson() {
        return singleJson;
    }

    public void setSingleJson(String singleJson) {
        this.singleJson = singleJson;
    }

    public String getArtifactDir() {
        return artifactDir;
    }

    public void setArtifactDir(String artifactDir) {
        this.artifactDir = artifactDir;
    }

    public ExportStatsDTO getStats() {
        return stats;
    }

    public void setStats(ExportStatsDTO stats) {
        this.stats = stats;
    }
}
