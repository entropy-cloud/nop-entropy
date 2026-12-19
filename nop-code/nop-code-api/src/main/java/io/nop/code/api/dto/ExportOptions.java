package io.nop.code.api.dto;

import java.io.Serializable;
import java.util.List;

import io.nop.api.core.annotations.data.DataBean;
@DataBean
public class ExportOptions implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 导出集合名；缺省 = 全部集合（清单见 ai-dev/design/nop-code/index-export-design.md §3.3） */
    private List<String> collections;
    /** true → NDJSON 多文件 artifact；false → 单 JSON 字符串 */
    private boolean split = false;
    /** true → 附带解析中间字段（rawReturnType/rawFieldType/modifiers/extData/sourceCode） */
    private boolean debug = false;
    /** false → 跳过语义边集合 */
    private boolean includeSemanticEdges = true;

    public List<String> getCollections() {
        return collections;
    }

    public void setCollections(List<String> collections) {
        this.collections = collections;
    }

    public boolean isSplit() {
        return split;
    }

    public void setSplit(boolean split) {
        this.split = split;
    }

    public boolean isDebug() {
        return debug;
    }

    public void setDebug(boolean debug) {
        this.debug = debug;
    }

    public boolean isIncludeSemanticEdges() {
        return includeSemanticEdges;
    }

    public void setIncludeSemanticEdges(boolean includeSemanticEdges) {
        this.includeSemanticEdges = includeSemanticEdges;
    }
}
