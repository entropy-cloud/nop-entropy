/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * WI15 plan 2677 / 设计 03 §4.2：最小 DDL 输入模型之唯一键定义。
 *
 * <p>纯数据。列顺序为键的声明顺序；键本身在表模型内按逻辑名排序（规范顺序）。
 * 暴露 xlib 标签（{@code TableUniqueConstraints}/{@code AddUniqueKey}/
 * {@code UniqueKeyColumns}）消费的只读属性面。</p>
 */
public class DdlUniqueKeyDef {
    public static final String TAG_NO_TENANT = "no-tenant";
    public static final String TENANT_COLUMN_CODE = "NOP_TENANT_ID";

    private final String name;
    private final String constraint;
    private final String comment;
    private final List<String> columnNames;

    public DdlUniqueKeyDef(String name, String constraint, String comment, List<String> columnNames) {
        this.name = name;
        this.constraint = constraint;
        this.comment = comment;
        this.columnNames = Collections.unmodifiableList(new ArrayList<>(columnNames));
    }

    public String getName() {
        return name;
    }

    public String getConstraint() {
        return constraint;
    }

    public String getComment() {
        return comment;
    }

    public List<String> getColumnNames() {
        return columnNames;
    }

    /**
     * xlib {@code UniqueKeyColumns} 标签消费：解析为列定义列表（按表模型中的列定义）。
     */
    public List<DdlColumnDef> getColumnModels(DdlTableDef table) {
        List<DdlColumnDef> ret = new ArrayList<>(columnNames.size());
        for (String colName : columnNames) {
            DdlColumnDef col = table.getColumnByCode(colName, true);
            if (col == null)
                throw new IllegalArgumentException(
                        "nop.orm.ddl.uniqueKeyColumnNotInTable: " + name + " -> " + colName);
            ret.add(col);
        }
        return ret;
    }

    /**
     * xlib {@code UniqueKeyColumns} 标签消费。与
     * {@code OrmUniqueKeyModel.getColumnModelsWithTenant} 语义一致：租户表且键未包含
     * 租户列时，租户列置于键列之前。
     */
    public List<DdlColumnDef> getColumnModelsWithTenant(DdlTableDef table) {
        List<DdlColumnDef> cols = getColumnModels(table);
        if (!table.isUseTenant() || table.containsTag(TAG_NO_TENANT))
            return cols;

        DdlColumnDef tenantCol = table.getTenantColumn();
        if (tenantCol == null || cols.contains(tenantCol))
            return cols;

        List<DdlColumnDef> ret = new ArrayList<>(cols.size() + 1);
        ret.add(tenantCol);
        ret.addAll(cols);
        return ret;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof DdlUniqueKeyDef))
            return false;
        DdlUniqueKeyDef that = (DdlUniqueKeyDef) o;
        return Objects.equals(name, that.name) && Objects.equals(constraint, that.constraint)
                && Objects.equals(comment, that.comment) && Objects.equals(columnNames, that.columnNames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, constraint, comment, columnNames);
    }

    @Override
    public String toString() {
        return "DdlUniqueKeyDef{" + "name='" + name + '\'' + ", columns=" + columnNames + '}';
    }
}
