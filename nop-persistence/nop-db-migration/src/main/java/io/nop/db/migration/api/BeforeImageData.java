/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The captured data section of a before-image (plan D4): the logical entity/table, the
 * ordered column list with their SQL types, the captured rows in a stable order and the
 * row count.
 *
 * <p>Rows are stored in the column order of {@link #getColumns()}. The minimal projection
 * rule decides which columns are present: an {@code update} captures the updated columns
 * plus the primary key, a {@code delete} captures the whole row and a {@code dropColumn}
 * captures the dropped column plus the primary key.</p>
 */
public final class BeforeImageData {

    private final String tableName;
    private final String entityName;
    private final List<BeforeImageColumn> columns;
    private final List<String> keyColumns;
    private final List<List<BeforeImageValue>> rows;
    private final int rowCount;

    public BeforeImageData(String tableName, String entityName, List<BeforeImageColumn> columns,
                           List<String> keyColumns, List<List<BeforeImageValue>> rows, int rowCount) {
        this.tableName = tableName;
        this.entityName = entityName;
        this.columns = Collections.unmodifiableList(new ArrayList<>(columns));
        this.keyColumns = Collections.unmodifiableList(new ArrayList<>(keyColumns));
        List<List<BeforeImageValue>> copiedRows = new ArrayList<>(rows.size());
        for (List<BeforeImageValue> row : rows) {
            copiedRows.add(Collections.unmodifiableList(new ArrayList<>(row)));
        }
        this.rows = Collections.unmodifiableList(copiedRows);
        this.rowCount = rowCount;
    }

    public String getTableName() {
        return tableName;
    }

    public String getEntityName() {
        return entityName;
    }

    public List<BeforeImageColumn> getColumns() {
        return columns;
    }

    /** The primary-key column names: the stable row identity inside the captured rows. */
    public List<String> getKeyColumns() {
        return keyColumns;
    }

    public List<List<BeforeImageValue>> getRows() {
        return rows;
    }

    public int getRowCount() {
        return rowCount;
    }

    /** The index of a captured column, or {@code -1} when the projection does not include it. */
    public int columnIndex(String name) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).getName().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public String toString() {
        // never the rows: they may contain sensitive content
        return "BeforeImageData{table=" + tableName + ", entity=" + entityName
                + ", columns=" + columns.size() + ", keys=" + keyColumns
                + ", rowCount=" + rowCount + '}';
    }
}
