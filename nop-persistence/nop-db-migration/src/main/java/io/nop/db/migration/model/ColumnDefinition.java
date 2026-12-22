package io.nop.db.migration.model;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.model._gen._ColumnDefinition;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DEFAULT_KIND;
import static io.nop.db.migration.DbMigrationErrors.ARG_DEFAULT_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES;

public class ColumnDefinition extends _ColumnDefinition {
    public ColumnDefinition() {

    }

    @Override
    public void setDefaultValue(String value) {
        checkSingleDefaultKind("defaultValue");
        super.setDefaultValue(value);
    }

    @Override
    public void setDefaultString(String value) {
        checkSingleDefaultKind("defaultString");
        super.setDefaultString(value);
    }

    @Override
    public void setDefaultNumeric(Number value) {
        checkSingleDefaultKind("defaultNumeric");
        super.setDefaultNumeric(value);
    }

    @Override
    public void setDefaultBoolean(Boolean value) {
        checkSingleDefaultKind("defaultBoolean");
        super.setDefaultBoolean(value);
    }

    @Override
    public void setDefaultDate(java.time.LocalDate value) {
        checkSingleDefaultKind("defaultDate");
        super.setDefaultDate(value);
    }

    @Override
    public void setDefaultDateTime(java.time.LocalDateTime value) {
        checkSingleDefaultKind("defaultDateTime");
        super.setDefaultDateTime(value);
    }

    /**
     * At most one default value kind may be declared. defaultValue is the v1 raw-SQL
     * form; the other kinds are typed v2 literals.
     */
    private void checkSingleDefaultKind(String kind) {
        String existing = existingDefaultKindExcept(kind);
        if (existing != null) {
            throw new NopException(ERR_DB_MIGRATION_MULTIPLE_DEFAULT_VALUES)
                .param(ARG_CHANGE_ID, getName())
                .param(ARG_DEFAULT_VALUE, existing)
                .param(ARG_DEFAULT_KIND, kind);
        }
    }

    private String existingDefaultKindExcept(String kind) {
        if (!"defaultValue".equals(kind) && getDefaultValue() != null) {
            return "defaultValue";
        }
        if (!"defaultString".equals(kind) && getDefaultString() != null) {
            return "defaultString";
        }
        if (!"defaultNumeric".equals(kind) && getDefaultNumeric() != null) {
            return "defaultNumeric";
        }
        if (!"defaultBoolean".equals(kind) && getDefaultBoolean() != null) {
            return "defaultBoolean";
        }
        if (!"defaultDate".equals(kind) && getDefaultDate() != null) {
            return "defaultDate";
        }
        if (!"defaultDateTime".equals(kind) && getDefaultDateTime() != null) {
            return "defaultDateTime";
        }
        return null;
    }
}
