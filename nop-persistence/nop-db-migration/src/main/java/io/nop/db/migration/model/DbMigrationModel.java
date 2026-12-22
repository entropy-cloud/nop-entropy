package io.nop.db.migration.model;

import io.nop.db.migration.model._gen._DbMigrationModel;

import java.util.ArrayList;
import java.util.List;

public class DbMigrationModel extends _DbMigrationModel{
    private List<String> legacyWarnings = new ArrayList<>();

    public DbMigrationModel(){

    }

    /**
     * Legacy compatibility warnings produced when the file was read in
     * {@code MigrationParseMode.LEGACY}. Not part of the xdef model and never serialized.
     */
    public List<String> getLegacyWarnings() {
        return legacyWarnings;
    }

    public void setLegacyWarnings(List<String> legacyWarnings) {
        this.legacyWarnings = legacyWarnings == null ? new ArrayList<>() : legacyWarnings;
    }
}
