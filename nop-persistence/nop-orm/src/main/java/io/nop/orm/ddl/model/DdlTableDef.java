/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl.model;

import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.IEntityModel;
import io.nop.orm.model.IEntityPropModel;
import io.nop.orm.model.OrmIndexColumnModel;
import io.nop.orm.model.OrmIndexModel;
import io.nop.orm.model.OrmEntityModel;
import io.nop.orm.model.OrmUniqueKeyModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * WI15 plan 2677 / 设计 03 §4.2：最小 DDL 输入模型之表定义。
 *
 * <p>纯数据对象，不携带执行器与 ORM 会话语义，也<b>不是</b>新的 SPI：它是 nop-orm
 * 内部的渲染输入契约，db-migration 经 {@code DdlSqlCreator} 公共入口消费，不直接注入
 * 实现（plan D1）。除数据字段外，仅暴露 xlib DDL 标签（{@code ddl.xlib}）消费的只读
 * 属性面（{@code tableName/columns/idProp/compositePk/useTenant/globalUniqueId/
 * tableView/containsTag/tenantProp/uniqueKeys/indexes/...}）。</p>
 *
 * <p><b>规范顺序</b>（设计 03 §4.2 确定性要求）：列按声明顺序（列顺序是建表语义）、
 * 主键列按声明顺序；索引/唯一键/外键按逻辑名排序（null 名排最后）。渲染两次必须字节
 * 相等，由测试门禁保证。</p>
 *
 * <p>视图实体（{@code tableView}）不进入建表模型：从 {@link IEntityModel} 适配时
 * {@code tableView} 恒为 {@code false}，由调用方（如 {@code CreateTables} 兼容重载）
 * 先行过滤。</p>
 */
public class DdlTableDef {
    private final String tableName;
    private final String displayName;
    private final String comment;
    private final boolean useTenant;
    private final List<DdlColumnDef> columns;
    private final List<String> pkColumnNames;
    private final List<DdlUniqueKeyDef> uniqueKeys;
    private final List<DdlForeignKeyDef> foreignKeys;
    private final List<DdlIndexDef> indexes;

    private static final Comparator<DdlUniqueKeyDef> UNIQUE_KEY_ORDER = Comparator
            .comparing(DdlUniqueKeyDef::getName, Comparator.nullsFirst(Comparator.naturalOrder()));
    private static final Comparator<DdlForeignKeyDef> FOREIGN_KEY_ORDER = Comparator
            .comparing(DdlForeignKeyDef::getName, Comparator.nullsFirst(Comparator.naturalOrder()));
    private static final Comparator<DdlIndexDef> INDEX_ORDER = Comparator
            .comparing(DdlIndexDef::getName, Comparator.nullsFirst(Comparator.naturalOrder()));

    public DdlTableDef(String tableName, String displayName, String comment, boolean useTenant,
                       List<DdlColumnDef> columns, List<String> pkColumnNames,
                       List<DdlUniqueKeyDef> uniqueKeys, List<DdlForeignKeyDef> foreignKeys,
                       List<DdlIndexDef> indexes) {
        this.tableName = tableName;
        this.displayName = displayName;
        this.comment = comment;
        this.useTenant = useTenant;
        this.pkColumnNames = Collections.unmodifiableList(new ArrayList<>(pkColumnNames));
        this.foreignKeys = sorted(foreignKeys, FOREIGN_KEY_ORDER);
        // 绑定列的 ownerEntityModel 回引用（输入模型在构造时尚未持有表引用）
        List<DdlColumnDef> boundCols = new ArrayList<>(columns.size());
        for (DdlColumnDef col : columns) {
            boundCols.add(col.getOwnerEntityModel() == null ? col.withOwner(this) : col);
        }
        this.columns = Collections.unmodifiableList(boundCols);
        this.uniqueKeys = sorted(uniqueKeys, UNIQUE_KEY_ORDER);
        this.indexes = sorted(indexes, INDEX_ORDER);
    }

    private static <T> List<T> sorted(List<T> items, Comparator<T> order) {
        List<T> ret = new ArrayList<>(items);
        ret.sort(order);
        return Collections.unmodifiableList(ret);
    }

    /**
     * 从 ORM 实体模型适配（plan D1）。提取：表名、注释、列（声明顺序）、PK 列序、
     * 唯一键（租户列展开后按列 code 记录）、索引。视图实体与 {@code not-gen} 实体
     * 仍会被适配（建表层不特判），批量入口的过滤语义由调用方保持。
     */
    public static DdlTableDef of(IEntityModel entity) {
        if (entity == null)
            return null;
        if (!(entity instanceof OrmEntityModel))
            throw new IllegalArgumentException(
                    "nop.orm.ddl.entityModelTypeNotSupported: " + entity.getClass().getName());
        OrmEntityModel ormEntity = (OrmEntityModel) entity;

        boolean useTenant = entity.isUseTenant();
        List<DdlColumnDef> cols = new ArrayList<>();
        for (IColumnModel col : entity.getColumns())
            cols.add(DdlColumnDef.of(col, null));

        IEntityPropModel idProp = entity.getIdProp();
        List<String> pkNames = new ArrayList<>();
        for (IColumnModel col : idProp.getColumns())
            pkNames.add(col.getCode());

        List<DdlUniqueKeyDef> keys = new ArrayList<>();
        if (ormEntity.getUniqueKeys() != null) {
            for (OrmUniqueKeyModel uk : ormEntity.getUniqueKeys()) {
                List<String> colCodes = new ArrayList<>();
                for (IColumnModel col : uk.getColumnModelsWithTenant(entity))
                    colCodes.add(col.getCode());
                keys.add(new DdlUniqueKeyDef(uk.getName(), uk.getConstraint(), uk.getComment(), colCodes));
            }
        }

        List<DdlIndexDef> idxs = new ArrayList<>();
        if (ormEntity.getIndexes() != null) {
            for (OrmIndexModel ix : ormEntity.getIndexes()) {
                List<String> colCodes = new ArrayList<>();
                for (OrmIndexColumnModel col : ix.getColumns())
                    colCodes.add(col.getColumnCode());
                idxs.add(DdlIndexDef.ofColumns(ix.getName(), Boolean.TRUE.equals(ix.getUnique()), colCodes));
            }
        }

        return new DdlTableDef(entity.getTableName(), entity.getDisplayName(), entity.getComment(),
                useTenant, cols, pkNames, keys, Collections.emptyList(), idxs);
    }

    // ---- 数据字段 ----

    public String getTableName() {
        return tableName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getComment() {
        return comment;
    }

    public List<DdlColumnDef> getColumns() {
        return columns;
    }

    public List<String> getPkColumnNames() {
        return pkColumnNames;
    }

    public List<DdlUniqueKeyDef> getUniqueKeys() {
        return uniqueKeys;
    }

    public List<DdlForeignKeyDef> getForeignKeys() {
        return foreignKeys;
    }

    public List<DdlIndexDef> getIndexes() {
        return indexes;
    }

    // ---- xlib 标签消费面（只读） ----

    /**
     * xlib {@code CreateTable} 标签消费：{@code table.idProp.code}（单列主键）。
     */
    public DdlPkPropDef getIdProp() {
        return new DdlPkPropDef(pkColumnNames, columns);
    }

    /**
     * xlib {@code CreateTable} 标签消费（{@code table.compositePk}）。
     */
    public boolean isCompositePk() {
        return pkColumnNames.size() > 1;
    }

    public boolean isUseTenant() {
        return useTenant;
    }

    public boolean isGlobalUniqueId() {
        return false;
    }

    /**
     * 视图实体不进入建表模型（设计 03 §4.2），恒为 {@code false}。
     */
    public boolean isTableView() {
        return false;
    }

    /**
     * 输入模型不携带 ORM 标签语义，恒为 {@code false}。
     */
    public boolean containsTag(String tag) {
        return false;
    }

    /**
     * xlib 租户标签族消费；输入模型建表路径不使用租户标签，恒为 {@code null}。
     */
    public DdlColumnDef getTenantProp() {
        return null;
    }

    public DdlColumnDef getColumnByCode(String code, boolean ignoreUnknown) {
        for (DdlColumnDef col : columns) {
            if (Objects.equals(col.getCode(), code))
                return col;
        }
        if (ignoreUnknown)
            return null;
        throw new IllegalArgumentException("nop.orm.ddl.columnNotInTable: " + tableName + "." + code);
    }

    /**
     * 租户列解析（供唯一键的租户列展开语义使用），与
     * {@code OrmEntityModel.getTenantColumn} 的建表面语义一致。
     */
    public DdlColumnDef getTenantColumn() {
        return getColumnByCode(DdlUniqueKeyDef.TENANT_COLUMN_CODE, true);
    }

    /**
     * 纯数据的比较不含 ownerEntityModel 回引用（构造时绑定，恒等价）。
     */
    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof DdlTableDef))
            return false;
        DdlTableDef that = (DdlTableDef) o;
        return useTenant == that.useTenant && Objects.equals(tableName, that.tableName)
                && Objects.equals(displayName, that.displayName) && Objects.equals(comment, that.comment)
                && Objects.equals(columns, that.columns) && Objects.equals(pkColumnNames, that.pkColumnNames)
                && Objects.equals(uniqueKeys, that.uniqueKeys) && Objects.equals(foreignKeys, that.foreignKeys)
                && Objects.equals(indexes, that.indexes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tableName, displayName, comment, useTenant, columns, pkColumnNames, uniqueKeys,
                foreignKeys, indexes);
    }

    @Override
    public String toString() {
        return "DdlTableDef{" + "tableName='" + tableName + '\'' + ", columns=" + columns.size() + '}';
    }

    /**
     * xlib {@code CreateTable} 标签消费的主键属性面：{@code idProp.code}（单列主键）
     * 或 {@code idProp.columns.map(col => col.code)}（复合主键）。
     */
    public static class DdlPkPropDef {
        private final List<String> pkColumnNames;
        private final List<DdlColumnDef> columns;

        DdlPkPropDef(List<String> pkColumnNames, List<DdlColumnDef> columns) {
            this.pkColumnNames = pkColumnNames;
            this.columns = columns;
        }

        public String getCode() {
            return pkColumnNames.get(0);
        }

        public List<DdlColumnDef> getColumns() {
            List<DdlColumnDef> ret = new ArrayList<>(pkColumnNames.size());
            for (String code : pkColumnNames) {
                for (DdlColumnDef col : columns) {
                    if (Objects.equals(col.getCode(), code)) {
                        ret.add(col);
                        break;
                    }
                }
            }
            return ret;
        }
    }
}
