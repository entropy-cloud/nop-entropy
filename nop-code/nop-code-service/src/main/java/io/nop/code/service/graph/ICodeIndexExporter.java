package io.nop.code.service.graph;

import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;

/**
 * 整索引导出：集合清单与字段显式白名单见 ai-dev/design/nop-code/index-export-design.md §3.3。
 * 读取源为 DAO（非查询期内存图），不受缓存边上限约束。
 */
public interface ICodeIndexExporter {

    /** 当前导出 schema 版本；加字段 = 兼容，删/改语义 = 升版本 */
    int FORMAT_VERSION = 1;

    ExportResultDTO exportIndex(String indexId, ExportOptions options);
}
