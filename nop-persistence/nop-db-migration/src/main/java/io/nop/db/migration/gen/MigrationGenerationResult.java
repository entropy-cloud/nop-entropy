package io.nop.db.migration.gen;

import io.nop.db.migration.model.DbChangeModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Output of {@link MigrationChangeGenerator}: generated change entries plus
 * human-review report flags.
 */
public class MigrationGenerationResult {

    private final List<DbChangeModel> changes = new ArrayList<>();
    private final List<String> report = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();

    public List<DbChangeModel> getChanges() {
        return changes;
    }

    public List<String> getReport() {
        return report;
    }

    public List<String> getDiagnostics() {
        return diagnostics;
    }
}
