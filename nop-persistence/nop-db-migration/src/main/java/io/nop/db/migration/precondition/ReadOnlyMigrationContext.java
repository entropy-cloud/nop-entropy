package io.nop.db.migration.precondition;

import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.core.BeforeImageCapturePolicy;
import io.nop.db.migration.core.BeforeImageLimits;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationLockProvider;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.orm.IOrmTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Read-only getter view of the command context for {@code customCondition} XPL.
 *
 * <p>Every getter keeps working, every setter fails: a precondition expression may
 * inspect the command but never mutate it (the evaluator can run outside the unit
 * transaction, so a writable context would be a way around the unit's protection). This
 * is a deliberate break for old scripts that assigned to {@code context}; the old
 * binding name is kept so read-only scripts keep running.</p>
 */
public final class ReadOnlyMigrationContext extends MigrationContext {

    private boolean frozen;

    public ReadOnlyMigrationContext(MigrationContext source) {
        if (source != null) {
            setMigrationPaths(source.getMigrationPaths());
            setMigrations(source.getMigrations());
            setInstalledBy(source.getInstalledBy());
            setContext(source.getContext());
            setLabels(source.getLabels());
            setJdbcTemplate(source.getJdbcTemplate());
            setDialect(source.getDialect());
            setQuerySpace(source.getQuerySpace());
            setValidateChecksum(source.isValidateChecksum());
            setFailFast(source.isFailFast());
            setParseMode(source.getParseMode());
            setLocationModes(source.getLocationModes());
            setSqlEscapeHatchPolicy(source.getSqlEscapeHatchPolicy());
            setLockManager(source.getLockManager());
            setLockProvider(source.getLockProvider());
            setLockWaitTimeoutMillis(source.getLockWaitTimeoutMillis());
            setLockLeaseTimeMillis(source.getLockLeaseTimeMillis());
            setAllowDestructiveRollback(source.isAllowDestructiveRollback());
            setOrmTemplate(source.getOrmTemplate());
            setCaptureBeforeImage(source.getCaptureBeforeImage());
            setBeforeImageLimits(source.getBeforeImageLimits());
        }
        frozen = true;
    }

    private void requireWritable() {
        if (frozen) {
            throw new UnsupportedOperationException(
                    "the migration context is read-only inside a precondition expression");
        }
    }

    @Override
    public List<String> getMigrationPaths() {
        List<String> paths = super.getMigrationPaths();
        return paths == null ? null : Collections.unmodifiableList(paths);
    }

    @Override
    public List<DbMigrationModel> getMigrations() {
        List<DbMigrationModel> migrations = super.getMigrations();
        return migrations == null ? null : Collections.unmodifiableList(migrations);
    }

    @Override
    public List<String> getLabels() {
        List<String> labels = super.getLabels();
        return labels == null ? null : Collections.unmodifiableList(labels);
    }

    @Override
    public void setMigrationPaths(List<String> migrationPaths) {
        requireWritable();
        super.setMigrationPaths(migrationPaths);
    }

    @Override
    public void setMigrations(List<DbMigrationModel> migrations) {
        requireWritable();
        super.setMigrations(migrations);
    }

    @Override
    public void setInstalledBy(String installedBy) {
        requireWritable();
        super.setInstalledBy(installedBy);
    }

    @Override
    public void setContext(String context) {
        requireWritable();
        super.setContext(context);
    }

    @Override
    public void setLabels(List<String> labels) {
        requireWritable();
        super.setLabels(labels);
    }

    @Override
    public void setJdbcTemplate(IJdbcTemplate jdbcTemplate) {
        requireWritable();
        super.setJdbcTemplate(jdbcTemplate);
    }

    @Override
    public void setDialect(IDialect dialect) {
        requireWritable();
        super.setDialect(dialect);
    }

    @Override
    public void setQuerySpace(String querySpace) {
        requireWritable();
        super.setQuerySpace(querySpace);
    }

    @Override
    public void setValidateChecksum(boolean validateChecksum) {
        requireWritable();
        super.setValidateChecksum(validateChecksum);
    }

    @Override
    public void setFailFast(boolean failFast) {
        requireWritable();
        super.setFailFast(failFast);
    }

    @Override
    public void setParseMode(MigrationParseMode parseMode) {
        requireWritable();
        super.setParseMode(parseMode);
    }

    @Override
    public void setLocationModes(Map<String, MigrationParseMode> locationModes) {
        requireWritable();
        super.setLocationModes(locationModes);
    }

    @Override
    public void setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy sqlEscapeHatchPolicy) {
        requireWritable();
        super.setSqlEscapeHatchPolicy(sqlEscapeHatchPolicy);
    }

    @Override
    public void setLockManager(IResourceLockManager lockManager) {
        requireWritable();
        super.setLockManager(lockManager);
    }

    @Override
    public void setLockProvider(MigrationLockProvider lockProvider) {
        requireWritable();
        super.setLockProvider(lockProvider);
    }

    @Override
    public void setLockWaitTimeoutMillis(Long lockWaitTimeoutMillis) {
        requireWritable();
        super.setLockWaitTimeoutMillis(lockWaitTimeoutMillis);
    }

    @Override
    public void setLockLeaseTimeMillis(Long lockLeaseTimeMillis) {
        requireWritable();
        super.setLockLeaseTimeMillis(lockLeaseTimeMillis);
    }

    @Override
    public void setAllowDestructiveRollback(boolean allowDestructiveRollback) {
        requireWritable();
        super.setAllowDestructiveRollback(allowDestructiveRollback);
    }

    @Override
    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        requireWritable();
        super.setOrmTemplate(ormTemplate);
    }

    @Override
    public void setCaptureBeforeImage(BeforeImageCapturePolicy captureBeforeImage) {
        requireWritable();
        super.setCaptureBeforeImage(captureBeforeImage);
    }

    @Override
    public void setBeforeImageLimits(BeforeImageLimits beforeImageLimits) {
        requireWritable();
        super.setBeforeImageLimits(beforeImageLimits);
    }

    @Override
    public MigrationContext withJdbcTemplate(IJdbcTemplate jdbcTemplate) {
        requireWritable();
        return super.withJdbcTemplate(jdbcTemplate);
    }
}
