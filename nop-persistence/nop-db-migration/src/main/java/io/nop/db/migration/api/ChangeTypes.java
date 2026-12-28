/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The change type strings of the migration model and the explicit
 * XML tag → change type mapping (D1).
 *
 * <p>The mapping is explicit: {@code insert/update/delete/custom} tags map to
 * {@code insertData/updateData/deleteData/customChange}. No test or code may
 * infer the type from a class name.</p>
 */
public final class ChangeTypes {
    public static final String CREATE_TABLE = "createTable";
    public static final String DROP_TABLE = "dropTable";
    public static final String RENAME_TABLE = "renameTable";
    public static final String RENAME_COLUMN = "renameColumn";
    public static final String ADD_COLUMN = "addColumn";
    public static final String DROP_COLUMN = "dropColumn";
    public static final String ALTER_COLUMN = "alterColumn";
    public static final String CREATE_INDEX = "createIndex";
    public static final String DROP_INDEX = "dropIndex";
    public static final String CREATE_VIEW = "createView";
    public static final String DROP_VIEW = "dropView";
    public static final String SQL = "sql";
    public static final String INSERT_DATA = "insertData";
    public static final String UPDATE_DATA = "updateData";
    public static final String DELETE_DATA = "deleteData";
    public static final String CUSTOM_CHANGE = "customChange";
    public static final String SCRIPT = "script";
    public static final String EQL = "eql";
    public static final String DB_TYPE_FILTER = "dbTypeFilter";
    public static final String LOAD_DATA = "loadData";
    public static final String SQL_FILE = "sqlFile";

    /** All 21 change types registered in this release. */
    public static final Set<String> ALL;

    static {
        Set<String> all = new LinkedHashSet<>();
        Collections.addAll(all, CREATE_TABLE, DROP_TABLE, RENAME_TABLE, RENAME_COLUMN, ADD_COLUMN,
                DROP_COLUMN, ALTER_COLUMN, CREATE_INDEX, DROP_INDEX, CREATE_VIEW, DROP_VIEW, SQL,
                INSERT_DATA, UPDATE_DATA, DELETE_DATA, CUSTOM_CHANGE, SCRIPT, EQL, DB_TYPE_FILTER, LOAD_DATA);
        all.add(SQL_FILE);
        ALL = Collections.unmodifiableSet(all);
    }

    private ChangeTypes() {
    }

    /**
     * Explicit XML tag → change type mapping; same-named tags map to themselves.
     */
    public static String forTag(String tag) {
        if (tag == null) {
            return null;
        }
        switch (tag) {
            case "insert":
                return INSERT_DATA;
            case "update":
                return UPDATE_DATA;
            case "delete":
                return DELETE_DATA;
            case "custom":
                return CUSTOM_CHANGE;
            default:
                return tag;
        }
    }
}
