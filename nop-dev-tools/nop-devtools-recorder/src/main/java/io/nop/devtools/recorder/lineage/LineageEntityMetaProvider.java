package io.nop.devtools.recorder.lineage;

/**
 * 实体元数据适配器：宿主将平台 ORM 元模型映射为血缘求解所需视图。
 */
public interface LineageEntityMetaProvider {
    /** 返回实体元数据；未知实体返回 null（求解器按启发式兜底）。 */
    LineageEntityMeta meta(String entityName);
}
