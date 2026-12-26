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
 * WI15 plan 2677 / 设计 03 §4.2：最小 DDL 输入模型之外键定义。
 *
 * <p>纯数据。引用关系用逻辑表名/列名（02 §4.1）；外键在表模型内按逻辑名排序
 * （规范顺序）。WI15 Phase 2 由基础 {@code ddl.xlib} 的 {@code AddForeignKey}/
 * {@code DropForeignKey} 标签消费。</p>
 */
public class DdlForeignKeyDef {
    private final String name;
    private final List<String> columnNames;
    private final String refTableName;
    private final List<String> refColumnNames;
    private final String onDelete;
    private final String onUpdate;

    public DdlForeignKeyDef(String name, List<String> columnNames, String refTableName,
                            List<String> refColumnNames) {
        this(name, columnNames, refTableName, refColumnNames, null, null);
    }

    /**
     * WI15 Phase 3 偏差：迁移 createTable 的内联外键声明（02 §4.1）可携带
     * {@code ON DELETE}/{@code ON UPDATE} 动作（{@code ForeignKeyAction} 的 SQL
     * 文本，如 {@code CASCADE}/{@code SET NULL}）；ORM diff 路径不携带（null，
     * 模板不渲染动作子句）。
     */
    public DdlForeignKeyDef(String name, List<String> columnNames, String refTableName,
                            List<String> refColumnNames, String onDelete, String onUpdate) {
        this.name = name;
        this.columnNames = Collections.unmodifiableList(new ArrayList<>(columnNames));
        this.refTableName = refTableName;
        this.refColumnNames = Collections.unmodifiableList(new ArrayList<>(refColumnNames));
        this.onDelete = onDelete;
        this.onUpdate = onUpdate;
    }

    public String getName() {
        return name;
    }

    public List<String> getColumnNames() {
        return columnNames;
    }

    public String getRefTableName() {
        return refTableName;
    }

    public List<String> getRefColumnNames() {
        return refColumnNames;
    }

    public String getOnDelete() {
        return onDelete;
    }

    public String getOnUpdate() {
        return onUpdate;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof DdlForeignKeyDef))
            return false;
        DdlForeignKeyDef that = (DdlForeignKeyDef) o;
        return Objects.equals(name, that.name) && Objects.equals(columnNames, that.columnNames)
                && Objects.equals(refTableName, that.refTableName)
                && Objects.equals(refColumnNames, that.refColumnNames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, columnNames, refTableName, refColumnNames);
    }

    @Override
    public String toString() {
        return "DdlForeignKeyDef{" + "name='" + name + '\'' + ", refTable='" + refTableName + '\'' + '}';
    }
}
