package io.nop.db.migration.model;

import io.nop.db.migration.model._gen._EqlChange;

public class EqlChange extends _EqlChange{
    /**
     * Change type used by MigrationFileScanner. No executor is registered for it yet:
     * until WI18 lands, the engine fails loudly with ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE.
     */
    public static final String CHANGE_TYPE = "eql";

    public EqlChange(){

    }
}
