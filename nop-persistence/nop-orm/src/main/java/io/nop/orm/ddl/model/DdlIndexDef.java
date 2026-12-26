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
 * WI15 plan 2677 / 设计 03 §4.2：最小 DDL 输入模型之索引定义（含索引列的声明顺序）。
 *
 * <p>纯数据。索引本身在表模型内按逻辑名排序（规范顺序），索引列保持声明顺序。</p>
 */
public class DdlIndexDef {
    private final String name;
    private final boolean unique;
    private final List<DdlIndexColumnDef> columns;

    public DdlIndexDef(String name, boolean unique, List<DdlIndexColumnDef> columns) {
        this.name = name;
        this.unique = unique;
        this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
    }

    public static DdlIndexDef ofColumns(String name, boolean unique, List<String> columnCodes) {
        List<DdlIndexColumnDef> cols = new ArrayList<>(columnCodes.size());
        for (String code : columnCodes)
            cols.add(new DdlIndexColumnDef(code));
        return new DdlIndexDef(name, unique, cols);
    }

    public String getName() {
        return name;
    }

    /**
     * xlib {@code AddIndex} 标签消费（{@code index.unique}）。
     */
    public boolean isUnique() {
        return unique;
    }

    public List<DdlIndexColumnDef> getColumns() {
        return columns;
    }

    /**
     * xlib {@code AddIndex}/{@code DropIndex} 标签消费（{@code col.columnCode}）。
     */
    public static class DdlIndexColumnDef {
        private final String columnCode;

        public DdlIndexColumnDef(String columnCode) {
            this.columnCode = columnCode;
        }

        public String getColumnCode() {
            return columnCode;
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof DdlIndexDef))
            return false;
        DdlIndexDef that = (DdlIndexDef) o;
        return unique == that.unique && Objects.equals(name, that.name) && Objects.equals(columns, that.columns);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, unique, columns);
    }

    @Override
    public String toString() {
        return "DdlIndexDef{" + "name='" + name + '\'' + ", unique=" + unique + ", columns=" + columns + '}';
    }
}
