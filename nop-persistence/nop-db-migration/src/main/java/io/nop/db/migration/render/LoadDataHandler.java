package io.nop.db.migration.render;

import io.nop.commons.util.StringHelper;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ISourceFingerprintProvider;
import io.nop.db.migration.api.LoadDataStatement;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.core.LoadDataCsvSupport;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationResourceResolver;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Native {@code <loadData>} handler (v3 WI1): bulk load of a CSV file into a table.
 * Validation covers the structural configuration and the full CSV content (header
 * mapping and typed conversion); execution streams the file again and inserts in
 * chunks of {@code batchSize} through the batch execution primitive.
 */
public class LoadDataHandler implements IMigrationChangeHandler, ISourceFingerprintProvider {

    @Override
    public String getChangeType() {
        return ChangeTypes.LOAD_DATA;
    }

    @Override
    public Class<LoadDataChange> getChangeModelClass() {
        return LoadDataChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::loadData;
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        LoadDataChange load = (LoadDataChange) change;
        if (StringHelper.isBlank(load.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (StringHelper.isBlank(load.getFile())) {
            throw RenderSupport.fieldRequired(context, change, "file");
        }
        LoadDataCsvSupport.charset(load);
        LoadDataCsvSupport.separator(load);
        LoadDataCsvSupport.quoteChar(load);
        LoadDataCsvSupport.validateConfig(load);
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        LoadDataChange load = (LoadDataChange) change;
        validate(change, context);
        MigrationContext migrationContext = context.getMigrationContext();
        boolean dryRun = migrationContext != null && migrationContext.isDryRun();
        if (dryRun && ScriptDryRun.effective(load.getDryRun()) == ScriptDryRun.SKIP) {
            LoadDataStatement statement = new LoadDataStatement(change.getId(), context.getVersion(), load,
                    null, null, true, load.isCompensation(), List.of());
            return RenderOutcome.of(List.of(statement));
        }
        String path = MigrationResourceResolver.resolvePath(load, migrationContext, load.getFile(),
                load.isRelativeToMigrationFile());
        LoadDataCsvSupport.requireResource(path, load.getId());
        // One streaming pass: header binding, typed conversion, limits, and SHA-256/byteCount/
        // dataRows from the exact bytes read. No separate size/hash passes and no rows materialized.
        LoadDataCsvSupport.ScanResult scan = LoadDataCsvSupport.scanDetailed(load, migrationContext, path,
                (rowIndex, names, literals) -> {
                    // validation-only pass: header mapping, limits and every typed conversion happen here
                });
        MigrationFileFingerprint fingerprint = scan.getFingerprint();
        LoadDataStatement statement = new LoadDataStatement(change.getId(), context.getVersion(), load,
                path, fingerprint, false, load.isCompensation(), scan.getUnmappedHeaders());
        return RenderOutcome.of(List.of(statement));
    }

    @Override
    public String currentResourcePath(DbChangeModel change, MigrationContext context) {
        LoadDataChange load = (LoadDataChange) change;
        return MigrationResourceResolver.resolvePath(load, context, load.getFile(),
                load.isRelativeToMigrationFile());
    }

    @Override
    public MigrationFileFingerprint currentFingerprint(DbChangeModel change, MigrationContext context) {
        LoadDataChange load = (LoadDataChange) change;
        String path = currentResourcePath(change, context);
        return LoadDataCsvSupport.scanDetailed(load, context, path, (rowIndex, names, literals) -> {
        }).getFingerprint();
    }
}
