/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.json.IJsonHandler;
import io.nop.db.migration.model.DbChangeModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Internal change model of a before-image driven data inverse (plan D3/B2).
 *
 * <p>It is never produced by {@code DslModelParser} and never appears in
 * {@code migration.xdf}: only the inverse generator creates it, from a forward data
 * change plus its captured before-image. Its handler renders it as an ordinary
 * {@code DmlStatement} (placeholders only, typed parameters), so it runs through the same
 * renderer, executor and ledger as any other change.</p>
 *
 * <p>{@link #toString()} and the JSON projection deliberately never print the values:
 * they may contain sensitive row data.</p>
 */
public final class InverseDataChange extends DbChangeModel {

    public static final String TYPE_UPDATE = "__inverseUpdateData";
    public static final String TYPE_DELETE = "__inverseDeleteData";
    public static final String TYPE_INSERT = "__inverseInsertData";

    public enum Kind {
        UPDATE,
        DELETE,
        INSERT
    }

    /** One typed parameter: a column, its SQL type and its value ({@code null} = SQL NULL). */
    public static final class ColumnValue {
        private final String name;
        private final StdSqlType stdSqlType;
        private final Object value;

        public ColumnValue(String name, StdSqlType stdSqlType, Object value) {
            this.name = Objects.requireNonNull(name, "name");
            this.stdSqlType = Objects.requireNonNull(stdSqlType, "stdSqlType");
            this.value = value;
        }

        public String getName() {
            return name;
        }

        public StdSqlType getStdSqlType() {
            return stdSqlType;
        }

        public Object getValue() {
            return value;
        }

        @Override
        public String toString() {
            return "ColumnValue{" + name + ":" + stdSqlType + (value == null ? ", null" : ", present") + '}';
        }
    }

    private final Kind kind;
    private String id;
    private String type;
    private String tableName;
    private final List<ColumnValue> values = new ArrayList<>();
    private final List<ColumnValue> keyValues = new ArrayList<>();

    public InverseDataChange(Kind kind) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.type = kind == Kind.UPDATE ? TYPE_UPDATE : kind == Kind.DELETE ? TYPE_DELETE : TYPE_INSERT;
    }

    public Kind getKind() {
        return kind;
    }

    /**
     * The public inverse type this internal model represents ({@code updateData} /
     * {@code deleteData} / {@code insertData}). It is the ledger identity of the inverse row;
     * the executable model keeps its internal type so it can never be parsed from a migration
     * file or shadow a public handler.
     */
    public String getDeclaredInverseType() {
        switch (kind) {
            case UPDATE:
                return "updateData";
            case DELETE:
                return "deleteData";
            case INSERT:
            default:
                return "insertData";
        }
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public void setId(String id) {
        checkAllowChange();
        this.id = id;
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public void setType(String type) {
        checkAllowChange();
        this.type = type;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        checkAllowChange();
        this.tableName = tableName;
    }

    /** SET values (update) or inserted values (insert); empty for delete. */
    public List<ColumnValue> getValues() {
        return Collections.unmodifiableList(values);
    }

    public void addValue(ColumnValue value) {
        checkAllowChange();
        values.add(value);
    }

    /** The primary-key predicate values, in declaration order. */
    public List<ColumnValue> getKeyValues() {
        return Collections.unmodifiableList(keyValues);
    }

    public void addKeyValue(ColumnValue value) {
        checkAllowChange();
        keyValues.add(value);
    }

    @Override
    protected void outputJson(IJsonHandler out) {
        out.put("id", id);
        out.put("type", type);
        out.put("tableName", tableName);
        out.put("kind", kind.name());
        List<Object> valueList = new ArrayList<>(values.size());
        for (ColumnValue value : values) {
            valueList.add(encoded(value));
        }
        out.put("values", valueList);
        List<Object> keyList = new ArrayList<>(keyValues.size());
        for (ColumnValue value : keyValues) {
            keyList.add(encoded(value));
        }
        out.put("keyValues", keyList);
    }

    private static Object encoded(ColumnValue value) {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("name", value.getName());
        map.put("stdSqlType", value.getStdSqlType().name());
        if (value.getValue() == null) {
            map.put("null", Boolean.TRUE);
        } else {
            map.put("value", BeforeImageValues.encode(value.getStdSqlType(), value.getValue()));
        }
        return map;
    }

    @Override
    public String toString() {
        // never the values: they are row data
        return "InverseDataChange{" + kind + ", table=" + tableName + ", values=" + values.size()
                + ", keys=" + keyValues.size() + '}';
    }
}
