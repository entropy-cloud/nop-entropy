package io.nop.db.migration.model;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.model._gen._CreateViewChange;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VIEW_BODY_CONFLICT;

public class CreateViewChange extends _CreateViewChange {
    public CreateViewChange() {

    }

    @Override
    public void setBody(String value) {
        if (getSelectSql() != null) {
            throw conflict();
        }
        super.setBody(value);
    }

    @Override
    public void setSelectSql(String value) {
        if (getBody() != null) {
            throw conflict();
        }
        super.setSelectSql(value);
    }

    private NopException conflict() {
        return new NopException(ERR_DB_MIGRATION_VIEW_BODY_CONFLICT).param(ARG_CHANGE_ID, getId());
    }
}
