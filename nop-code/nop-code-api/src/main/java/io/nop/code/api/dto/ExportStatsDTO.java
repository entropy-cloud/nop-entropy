package io.nop.code.api.dto;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

import io.nop.api.core.annotations.data.DataBean;
@DataBean
public class ExportStatsDTO implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 集合名 → 导出行数 */
    private Map<String, Integer> rowCount = new LinkedHashMap<>();
    /** 集合名 → 文件名（split 模式） */
    private Map<String, String> files = new LinkedHashMap<>();
    private long totalMs;

    public Map<String, Integer> getRowCount() {
        return rowCount;
    }

    public void setRowCount(Map<String, Integer> rowCount) {
        this.rowCount = rowCount;
    }

    public Map<String, String> getFiles() {
        return files;
    }

    public void setFiles(Map<String, String> files) {
        this.files = files;
    }

    public long getTotalMs() {
        return totalMs;
    }

    public void setTotalMs(long totalMs) {
        this.totalMs = totalMs;
    }
}
