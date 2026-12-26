/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.StringHelper;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.ForeignKeyAction;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlColumnDef;
import io.nop.orm.ddl.model.DdlForeignKeyDef;
import io.nop.orm.ddl.model.DdlIndexDef;
import io.nop.orm.ddl.model.DdlTableDef;
import io.nop.orm.ddl.model.DdlUniqueKeyDef;
import io.nop.orm.ddl.model.DdlViewDef;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_DEFAULT_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE;

/**
 * WI15 plan 2677 Phase 3 / D5：迁移变更模型 → nop-orm 最小 DDL 输入模型（{@code DdlTableDef}
 * 等）的<b>单向适配器</b>，位于 render 层（模块已依赖 nop-orm）。nop-orm 不反向依赖
 * db-migration（G-7(a) 模块方向）。
 *
 * <p>结构 handler 的 DDL 文本唯一来源是 {@link DdlSqlCreator} 新入口（输入模型 →
 * xlib 标签）；本类不拼接任何 SQL。必填属性缺失经 {@link RenderSupport#fieldRequired}
 * 形态的类型化错误（在 handler 的 validate/render 中触发）；legacy 裸缺省值沿用
 * 既有注入防护（换行/语句分隔符/SQL 注释标记）。</p>
 */
final class MigrationDdlAdapter {
    private MigrationDdlAdapter() {
    }

    // ==================== 表 / 列 ====================

    /**
     * createTable → 建表输入模型：列按声明顺序；PK = 列级 primaryKey 声明序 +
     * 表级 primaryKey 声明；唯一键/外键约束经输入模型表达。旧实现把唯一键/外键
     * 内联在 CREATE TABLE 文本中且允许匿名约束；xlib 标签按「命名约束」渲染，
     * 匿名约束生成确定性派生名（{@code UK_表_首列} / {@code FK_表_首列}）。
     */
    static DdlTableDef tableDefOf(CreateTableChange change) {
        String tableName = change.getName();
        List<DdlColumnDef> cols = new ArrayList<>();
        List<String> pkColumns = new ArrayList<>();
        if (change.getColumns() != null) {
            for (ColumnDefinition column : change.getColumns()) {
                cols.add(columnDefOf(column, null));
                if (column.isPrimaryKey() && !pkColumns.contains(column.getName())) {
                    pkColumns.add(column.getName());
                }
            }
        }
        if (change.getPrimaryKey() != null && change.getPrimaryKey().getColumnNames() != null) {
            for (String col : change.getPrimaryKey().getColumnNames()) {
                if (!pkColumns.contains(col)) {
                    pkColumns.add(col);
                }
            }
        }

        List<DdlUniqueKeyDef> uniqueKeys = new ArrayList<>();
        if (change.getUniqueConstraint() != null && change.getUniqueConstraint().getColumnNames() != null
                && !change.getUniqueConstraint().getColumnNames().isEmpty()) {
            List<String> colNames = sortedNames(change.getUniqueConstraint().getColumnNames());
            uniqueKeys.add(new DdlUniqueKeyDef(change.getUniqueConstraint().getName(),
                    constraintName(change.getUniqueConstraint().getName(), "UK", tableName, colNames),
                    null, colNames));
        }

        List<DdlForeignKeyDef> foreignKeys = new ArrayList<>();
        if (change.getForeignKey() != null && change.getForeignKey().getColumnNames() != null
                && !change.getForeignKey().getColumnNames().isEmpty()) {
            List<String> colNames = new ArrayList<>(change.getForeignKey().getColumnNames());
            foreignKeys.add(new DdlForeignKeyDef(
                    constraintName(change.getForeignKey().getName(), "FK", tableName, colNames),
                    colNames,
                    change.getForeignKey().getRefTableName(),
                    new ArrayList<>(change.getForeignKey().getRefColumnNames()),
                    actionSql(change.getForeignKey().getOnDelete()),
                    actionSql(change.getForeignKey().getOnUpdate())));
        }

        return new DdlTableDef(tableName, null, change.getRemark(), false, cols, pkColumns,
                uniqueKeys, foreignKeys, Collections.emptyList());
    }

    /**
     * 最小表引用（dropTable / dropColumn / dropIndex / addColumn 等只带表名的变更）。
     */
    static DdlTableDef tableRefOf(String tableName) {
        return new DdlTableDef(tableName, null, null, false, Collections.emptyList(),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList());
    }

    /**
     * 迁移列声明 → 列输入模型。type 缺省沿用既有 VARCHAR 兜底；类型化缺省值
     * （defaultString/Numeric/Boolean/Date/DateTime）与 legacy 裸缺省值都归一到
     * {@link DdlColumnDef#getDefaultValue()} 的类型化值面。
     */
    static DdlColumnDef columnDefOf(ColumnDefinition column, DdlTableDef owner) {
        StdSqlType type = column.getType() == null ? StdSqlType.VARCHAR : column.getType();
        Integer precision = positive(column.getSize());
        Integer scale = positive(column.getDecimalDigits());
        Object defaultValue = defaultValueOf(column.getDefaultValue(), column.getDefaultString(),
                column.getDefaultNumeric(), column.getDefaultBoolean(), column.getDefaultDate(),
                column.getDefaultDateTime(), column.getName());
        return new DdlColumnDef(column.getName(), type, precision, scale, column.isNullable(),
                defaultValue, column.isAutoIncrement(), column.isPrimaryKey(), column.getRemark(),
                null, owner);
    }

    /**
     * addColumn → 表 + 单列输入模型（列 remark 的 COMMENT 语句经 AddComment 标签）。
     */
    static DdlTableDef tableWithColumnOf(String tableName, ColumnDefinition column) {
        DdlTableDef table = tableRefOf(tableName);
        DdlColumnDef col = columnDefOf(column, table);
        return new DdlTableDef(tableName, null, null, false, Collections.singletonList(col),
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList());
    }

    static DdlColumnDef dropColumnOf(DropColumnChange change, DdlTableDef table) {
        return new DdlColumnDef(change.getColumnName(), null, null, null, true, null, false,
                false, null, null, table);
    }

    // ==================== alterColumn（F3：行为校验在 handler 前置检查，此处只适配） ====================

    /**
     * alterColumn →（新列状态, 旧列状态）。旧列状态是「仅用于差异比较」的合成面：
     * 未被变更的方面镜像新列状态（模板比较相等即跳过），被变更的方面取反/置空
     * （模板比较不等即渲染）。legacy 裸缺省值沿用注入防护。
     */
    static DdlColumnDef[] alterColumnPairOf(AlterColumnChange change) {
        StdSqlType newType = change.getNewType();
        Integer precision = positive(change.getNewSize());
        Integer scale = positive(change.getNewDecimalDigits());
        Boolean newNullable = change.getNewNullable();
        boolean nullable = newNullable == null || newNullable;
        Object newDefault = defaultValueOf(change.getNewDefaultValue(), change.getNewDefaultString(),
                change.getNewDefaultNumeric(), change.getNewDefaultBoolean(), change.getNewDefaultDate(),
                change.getNewDefaultDateTime(), change.getColumnName());

        DdlTableDef table = tableRefOf(change.getTableName());
        DdlColumnDef newCol = new DdlColumnDef(change.getColumnName(), newType, precision, scale,
                nullable, newDefault, false, false, null, null, table);

        // 旧列状态（仅用于差异比较）：被变更的方面置空/取反，未变更的方面镜像新列。
        // 类型：声明了 newType 即视为变更（oldCol 类型面置空）；precision/scale 同理。
        DdlColumnDef oldCol = new DdlColumnDef(change.getColumnName(), null,
                newType == null ? precision : null,
                newType == null ? scale : null,
                newNullable == null ? nullable : !nullable,
                null, // 缺省值：声明了新缺省值即视为变更（oldCol 置空 → 比较不等）
                false, false, null, null, table);
        return new DdlColumnDef[]{newCol, oldCol};
    }

    // ==================== 索引 / 视图 ====================

    /**
     * createIndex → 索引输入模型。迁移侧 columnNames 是集合（无声明顺序），
     * 按列名字典序规范化（确定性，设计 03 §4.2）；旧实现的输出顺序本就是集合
     * 迭代顺序（非确定），规范化后语义不变。
     */
    static DdlIndexDef indexDefOf(CreateIndexChange change) {
        List<String> columns = sortedNames(change.getColumnNames());
        return DdlIndexDef.ofColumns(change.getName(), change.isUnique(), columns);
    }

    static DdlIndexDef dropIndexOf(DropIndexChange change) {
        return DdlIndexDef.ofColumns(change.getName(), false, Collections.emptyList());
    }

    static DdlViewDef viewDefOf(CreateViewChange change) {
        return new DdlViewDef(change.getName(), change.getSelectSql());
    }

    /**
     * WI18 Phase 3 / D3：EQL 视图体经平台 EQL 编译器产出的方言 SELECT 文本仍走同一
     * {@link DdlSqlCreator#createView} 壳标签入口——唯一的 CREATE VIEW 渲染路径。
     */
    static DdlViewDef viewDefOf(CreateViewChange change, String selectSql) {
        return new DdlViewDef(change.getName(), selectSql);
    }

    static String dropViewNameOf(DropViewChange change) {
        return change.getName();
    }

    static String[] renameColumnPairOf(RenameColumnChange change) {
        return new String[]{change.getTableName(), change.getColumnName(), change.getNewColumnName()};
    }

    // ==================== 语句拆分（AddComment 多语句文本） ====================

    /**
     * 把模板返回的多语句文本按 {@code ;} 拆分为独立语句（引号字面量内的
     * {@code ;} 不作分隔点）；空白语句丢弃。
     */
    static List<String> splitStatements(String text) {
        List<String> statements = new ArrayList<>();
        if (StringHelper.isEmpty(text)) {
            return statements;
        }
        StringBuilder current = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'') {
                inQuote = !inQuote;
                current.append(c);
            } else if (c == ';' && !inQuote) {
                addIfNotBlank(statements, current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        addIfNotBlank(statements, current.toString());
        return statements;
    }

    private static void addIfNotBlank(List<String> statements, String statement) {
        String trimmed = statement.trim();
        if (!trimmed.isEmpty()) {
            statements.add(trimmed);
        }
    }

    // ==================== 内部 ====================

    private static Object defaultValueOf(String legacyRaw, String stringValue, Number numericValue,
                                         Boolean booleanValue, LocalDate dateValue,
                                         LocalDateTime dateTimeValue, String columnName) {
        if (StringHelper.isNotBlank(legacyRaw)) {
            checkDefaultValue(legacyRaw, columnName);
            return legacyRaw;
        }
        if (stringValue != null) {
            return stringValue;
        }
        if (numericValue != null) {
            return numericValue;
        }
        if (booleanValue != null) {
            return booleanValue;
        }
        if (dateValue != null) {
            return dateValue;
        }
        if (dateTimeValue != null) {
            return dateTimeValue;
        }
        return null;
    }

    /**
     * 拒绝可能逃逸出 DDL 语句的缺省值：换行、语句分隔符与 SQL 注释标记。
     * （迁移侧声明面校验，与本 WI 前的迁移侧注入防护语义一致。）
     */
    private static void checkDefaultValue(String defaultValue, String columnName) {
        if (StringHelper.isEmpty(defaultValue)) {
            return;
        }
        if (defaultValue.indexOf('\n') >= 0 || defaultValue.indexOf('\r') >= 0
                || defaultValue.indexOf(';') >= 0
                || defaultValue.contains("--") || defaultValue.contains("/*")) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE)
                    .param(ARG_DEFAULT_VALUE, defaultValue)
                    .param(ARG_COLUMN_NAME, columnName);
        }
    }

    private static Integer positive(Integer value) {
        return value != null && value > 0 ? value : null;
    }

    /**
     * 匿名约束的确定性派生名（xlib 标签按命名约束渲染）。命名约束保持声明名。
     */
    private static String constraintName(String declaredName, String prefix, String tableName,
                                         List<String> columnNames) {
        if (StringHelper.isNotBlank(declaredName)) {
            return declaredName;
        }
        String firstColumn = columnNames.isEmpty() ? "" : "_" + columnNames.get(0);
        return prefix + "_" + tableName + firstColumn;
    }

    private static List<String> sortedNames(Iterable<String> names) {
        List<String> ret = new ArrayList<>();
        for (String name : names) {
            ret.add(name);
        }
        ret.sort(Comparator.naturalOrder());
        return ret;
    }

    private static String actionSql(ForeignKeyAction action) {
        if (action == null) {
            return null;
        }
        switch (action) {
            case CASCADE:
                return "CASCADE";
            case SET_NULL:
                return "SET NULL";
            case RESTRICT:
                return "RESTRICT";
            case NO_ACTION:
            default:
                return "NO ACTION";
        }
    }

    /**
     * 便捷入口：方言 DDL 渲染器。
     */
    static DdlSqlCreator creatorOf(MigrationRenderContext context) {
        return DdlSqlCreator.forDialect(context.getDialect());
    }
}
