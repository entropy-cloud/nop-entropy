package io.nop.db.migration.model;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.model._gen._AlterColumnChange;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DEFAULT_KIND;
import static io.nop.db.migration.DbMigrationErrors.ARG_DEFAULT_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES;

public class AlterColumnChange extends _AlterColumnChange {
    public AlterColumnChange() {

    }

    @Override
    public void setNewDefaultValue(String value) {
        checkSingleDefaultKind("newDefaultValue");
        super.setNewDefaultValue(value);
    }

    @Override
    public void setNewDefaultString(String value) {
        checkSingleDefaultKind("newDefaultString");
        super.setNewDefaultString(value);
    }

    @Override
    public void setNewDefaultNumeric(Number value) {
        checkSingleDefaultKind("newDefaultNumeric");
        super.setNewDefaultNumeric(value);
    }

    @Override
    public void setNewDefaultBoolean(Boolean value) {
        checkSingleDefaultKind("newDefaultBoolean");
        super.setNewDefaultBoolean(value);
    }

    @Override
    public void setNewDefaultDate(java.time.LocalDate value) {
        checkSingleDefaultKind("newDefaultDate");
        super.setNewDefaultDate(value);
    }

    @Override
    public void setNewDefaultDateTime(java.time.LocalDateTime value) {
        checkSingleDefaultKind("newDefaultDateTime");
        super.setNewDefaultDateTime(value);
    }

    private void checkSingleDefaultKind(String kind) {
        String existing = existingDefaultKindExcept(kind);
        if (existing != null) {
            throw new NopException(ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES)
                .param(ARG_CHANGE_ID, getId())
                .param(ARG_DEFAULT_VALUE, existing)
                .param(ARG_DEFAULT_KIND, kind);
        }
    }

    private String existingDefaultKindExcept(String kind) {
        if (!"newDefaultValue".equals(kind) && getNewDefaultValue() != null) {
            return "newDefaultValue";
        }
        if (!"newDefaultString".equals(kind) && getNewDefaultString() != null) {
            return "newDefaultString";
        }
        if (!"newDefaultNumeric".equals(kind) && getNewDefaultNumeric() != null) {
            return "newDefaultNumeric";
        }
        if (!"newDefaultBoolean".equals(kind) && getNewDefaultBoolean() != null) {
            return "newDefaultBoolean";
        }
        if (!"newDefaultDate".equals(kind) && getNewDefaultDate() != null) {
            return "newDefaultDate";
        }
        if (!"newDefaultDateTime".equals(kind) && getNewDefaultDateTime() != null) {
            return "newDefaultDateTime";
        }
        return null;
    }
}
