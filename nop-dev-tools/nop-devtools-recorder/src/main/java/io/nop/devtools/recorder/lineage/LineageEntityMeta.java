package io.nop.devtools.recorder.lineage;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 血缘求解所需的实体元数据视图（plan 2598 Phase 4）。由宿主从平台 ORM 元模型
 * （IEntityModel / IColumnModel / IEntityRelationModel）适配注入，求解器不直接依赖 ORM 类型。
 */
public class LineageEntityMeta {
    private final String name;
    private final Map<String, ColumnMeta> columns = new LinkedHashMap<>();
    /** 外键列 → 目标实体/目标列 */
    private final Map<String, FkMeta> relations = new LinkedHashMap<>();

    public LineageEntityMeta(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    public String shortName() {
        int pos = name.lastIndexOf('.');
        return pos < 0 ? name : name.substring(pos + 1);
    }

    public LineageEntityMeta column(String code, ColumnMeta meta) {
        columns.put(code, meta);
        return this;
    }

    public LineageEntityMeta relation(String fkColumn, String targetEntity, String targetColumn) {
        relations.put(fkColumn, new FkMeta(targetEntity, targetColumn));
        return this;
    }

    public ColumnMeta column(String code) {
        return columns.get(code);
    }

    public FkMeta relation(String fkColumn) {
        return relations.get(fkColumn);
    }

    public Map<String, FkMeta> relations() {
        return relations;
    }

    public Map<String, ColumnMeta> columns() {
        return columns;
    }

    public List<String> pkColumns() {
        return columns.entrySet().stream().filter(e -> e.getValue().isPk())
                .map(Map.Entry::getKey).toList();
    }

    public static class ColumnMeta {
        private final String propName;
        private final String stdDataType;
        private final boolean pk;
        private final boolean generated;
        private final Integer precision;

        public ColumnMeta(String propName, String stdDataType, boolean pk, boolean generated) {
            this(propName, stdDataType, pk, generated, null);
        }

        public ColumnMeta(String propName, String stdDataType, boolean pk, boolean generated, Integer precision) {
            this.propName = propName;
            this.stdDataType = stdDataType;
            this.pk = pk;
            this.generated = generated;
            this.precision = precision;
        }

        public String propName() {
            return propName;
        }

        public String stdDataType() {
            return stdDataType;
        }

        public boolean isPk() {
            return pk;
        }

        public boolean isGenerated() {
            return generated;
        }

        public Integer precision() {
            return precision;
        }
    }

    public record FkMeta(String targetEntity, String targetColumn) {
    }
}
