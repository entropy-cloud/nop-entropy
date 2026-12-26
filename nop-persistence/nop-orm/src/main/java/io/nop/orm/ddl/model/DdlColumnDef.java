/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.ddl.model;

import io.nop.commons.type.StdSqlType;
import io.nop.orm.model.IColumnModel;
import io.nop.orm.model.OrmColumnModel;

/**
 * WI15 plan 2677 / 设计 03 §4.2：最小 DDL 输入模型之列定义。
 *
 * <p>纯数据对象，不携带执行器与 ORM 会话语义。除数据字段外，仅暴露 xlib DDL 标签
 * （{@code ddl.xlib}）消费的只读属性面（{@code code/stdSqlType/precision/scale/
 * mandatory/defaultValue/normalizedDefaultValue/comment/displayName/ownerEntityModel}）。
 * 从 {@link IColumnModel} 适配（WI15 Phase 1）；迁移变更模型的列定义在 nop-db-migration
 * 侧适配为本类型（Phase 3）。</p>
 *
 * <p>缺省值为类型化值（设计 03 §五）：字符串缺省值按列类型转换为运行期值后经
 * {@code dialect.getValueLiteral} 渲染，与 {@code OrmColumnModel.getNormalizedDefaultValue()}
 * 语义一致。</p>
 */
public class DdlColumnDef {
    private final String code;
    private final StdSqlType stdSqlType;
    private final Integer precision;
    private final Integer scale;
    private final boolean mandatory;
    private final Object defaultValue;
    private final boolean autoIncrement;
    private final boolean primary;
    private final String comment;
    private final String displayName;
    private final DdlTableDef ownerEntityModel;

    public DdlColumnDef(String code, StdSqlType stdSqlType, Integer precision, Integer scale,
                        boolean nullable, Object defaultValue, boolean autoIncrement,
                        String comment, String displayName, DdlTableDef ownerEntityModel) {
        this(code, stdSqlType, precision, scale, nullable, defaultValue, autoIncrement, false,
                comment, displayName, ownerEntityModel);
    }

    public DdlColumnDef(String code, StdSqlType stdSqlType, Integer precision, Integer scale,
                        boolean nullable, Object defaultValue, boolean autoIncrement, boolean primary,
                        String comment, String displayName, DdlTableDef ownerEntityModel) {
        this.code = code;
        this.stdSqlType = stdSqlType;
        this.precision = precision;
        this.scale = scale;
        this.mandatory = !nullable;
        this.defaultValue = defaultValue;
        this.autoIncrement = autoIncrement;
        this.primary = primary;
        this.comment = comment;
        this.displayName = displayName;
        this.ownerEntityModel = ownerEntityModel;
    }

    /**
     * 从 ORM 列模型适配。ownerEntityModel 为其所属表的输入模型（缺失时为 null，
     * 经 {@link #withOwner} 绑定）。
     */
    public static DdlColumnDef of(IColumnModel col, DdlTableDef owner) {
        if (col == null)
            return null;
        String comment = col instanceof OrmColumnModel ? ((OrmColumnModel) col).getComment() : null;
        return new DdlColumnDef(col.getCode(), col.getStdSqlType(), col.getPrecision(), col.getScale(),
                !col.isMandatory(), col.getDefaultValue(), false, col.isPrimary(), comment,
                col.getDisplayName(), owner);
    }

    public String getCode() {
        return code;
    }

    public StdSqlType getStdSqlType() {
        return stdSqlType;
    }

    public Integer getPrecision() {
        return precision;
    }

    public Integer getScale() {
        return scale;
    }

    public boolean isNullable() {
        return !mandatory;
    }

    /**
     * xlib 标签消费的只读属性（{@code ColNullDef} 等标签读取 {@code col.mandatory}）。
     */
    public boolean isMandatory() {
        return mandatory;
    }

    public Object getDefaultValue() {
        return defaultValue;
    }

    /**
     * xlib {@code DefaultValue} 标签消费：字符串缺省值按列类型转换为运行期值，
     * 类型化缺省值原样返回。
     */
    public Object getNormalizedDefaultValue() {
        if (defaultValue == null)
            return null;
        if (defaultValue instanceof String && stdSqlType != null)
            return stdSqlType.getStdDataType().convert(defaultValue);
        return defaultValue;
    }

    /**
     * 自增标记。ORM 声明面（{@code IColumnModel}）无此属性，从 ORM 适配时恒为
     * {@code false}；迁移侧声明（02 §4.1）可携带。
     */
    public boolean isAutoIncrement() {
        return autoIncrement;
    }

    /**
     * xlib 方言模板消费（如 {@code ddl_mysql.xlib} 的 {@code col.primary}）。
     */
    public boolean isPrimary() {
        return primary;
    }

    public String getComment() {
        return comment;
    }

    public String getDisplayName() {
        return displayName;
    }

    /**
     * xlib {@code AddColumn}/{@code DropColumn}/{@code ModifyColumn} 标签消费：
     * {@code col.ownerEntityModel.tableName}（{@code shardTableName} 缺省时的回退）。
     */
    public DdlTableDef getOwnerEntityModel() {
        return ownerEntityModel;
    }

    /**
     * 返回绑定了所属表的副本（纯数据不可变风格，原对象不变）。
     */
    public DdlColumnDef withOwner(DdlTableDef owner) {
        return new DdlColumnDef(code, stdSqlType, precision, scale, isNullable(), defaultValue,
                autoIncrement, primary, comment, displayName, owner);
    }
}
