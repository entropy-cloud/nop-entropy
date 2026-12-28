/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.DbTypeNames;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ISourceFingerprintProvider;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.api.SqlScript;
import io.nop.db.migration.core.MigrationChangeMetrics;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationResourceResolver;
import io.nop.db.migration.core.MigrationSqlScripts;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.SqlFileChange;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_FILE_EMPTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_FILE_INVALID_CONFIG;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED;

/**
 * Native {@code <sqlFile>} handler. One source read supplies the raw-byte checksum,
 * strict UTF-8 text, structural validation and parsed execution units. Preview and
 * execution consume the same immutable units.
 */
public class SqlFileHandler implements IMigrationChangeHandler, ISourceFingerprintProvider {

    @Override
    public String getChangeType() {
        return ChangeTypes.SQL_FILE;
    }

    @Override
    public Class<SqlFileChange> getChangeModelClass() {
        return SqlFileChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        RenderSupport.requireEscapeHatchAllowed(context, change);
        validateFilter((SqlFileChange) change);
        MigrationResourceResolver.resolvePath(change, context.getMigrationContext(),
                ((SqlFileChange) change).getPath(), ((SqlFileChange) change).isRelativeToMigrationFile());
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        SqlFileChange fileChange = (SqlFileChange) change;
        validate(change, context);
        MigrationContext migrationContext = context.getMigrationContext();
        String path = MigrationResourceResolver.resolvePath(fileChange, migrationContext,
                fileChange.getPath(), fileChange.isRelativeToMigrationFile());
        byte[] bytes = readBytes(fileChange, path);
        MigrationChangeMetrics metrics = metrics(migrationContext);
        if (metrics != null) {
            metrics.setSourceBytes((long) bytes.length);
        }
        Content content = parseContent(fileChange, path, bytes);
        boolean included = matchesFilter(fileChange.getDbTypeFilter(), context);
        MigrationFileFingerprint selectedFingerprint = included ? content.fingerprint
                : new MigrationFileFingerprint(content.fingerprint.getAlgorithm(),
                content.fingerprint.getChecksum(), 0L, content.fingerprint.getByteCount());
        if (migrationContext != null) {
            migrationContext.setVerifiedSourceFingerprint(selectedFingerprint);
            migrationContext.setVerifiedSourceResourcePath(path);
        }
        if (!included) {
            String dialectName = DbTypeNames.currentDbType(context.getDialect());
            if (dialectName == null) {
                dialectName = "unknown";
            }
            return RenderOutcome.dialectFiltered("dialect " + dialectName
                    + " is not allowed by dbTypeFilter of change " + change.getId());
        }
        String changeLocation = change.getLocation() == null
                ? "change:" + change.getId() : change.getLocation().toString();
        List<MigrationStatement> statements = new ArrayList<>();
        int count = content.script.getUnits().size();
        for (int i = 0; i < count; i++) {
            SqlScript.Unit unit = content.script.getUnits().get(i);
            String sourceLocation = changeLocation + " -> " + path + ":" + unit.getLine();
            statements.add(new SqlFileStatement(fileChange, context.getVersion(), path, unit.getSql(),
                    unit.getLine(), i, count, unit.isOpaque(), sourceLocation, content.fingerprint));
        }
        return RenderOutcome.of(statements);
    }

    private static MigrationChangeMetrics metrics(MigrationContext context) {
        if (context == null) {
            return null;
        }
        MigrationChangeMetrics metrics = context.getChangeMetrics();
        if (metrics == null) {
            metrics = new MigrationChangeMetrics();
            context.setChangeMetrics(metrics);
        }
        return metrics;
    }

    private static byte[] readBytes(SqlFileChange change, String path) {
        IResource resource = MigrationResourceResolver.requireResource(path, change.getId());
        try (java.io.InputStream in = resource.getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new NopException(ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED, e)
                    .param(ARG_FILE_PATH, path).param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_DETAIL, e.getClass().getSimpleName());
        }
    }

    private static Content parseContent(SqlFileChange change, String path, byte[] bytes) {
        String text = decodeUtf8(bytes, path, change.getId());
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        SqlScript script = MigrationSqlScripts.parse(text, change.isSplitStatements(),
                change.isStripComments(), change.getId(), path);
        if (script.getUnits().isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_SQL_FILE_EMPTY)
                    .param(ARG_FILE_PATH, path).param(ARG_CHANGE_ID, change.getId());
        }
        MigrationFileFingerprint fingerprint = new MigrationFileFingerprint(
                MigrationFileFingerprint.ALGORITHM_SHA256, sha256(bytes), script.getUnits().size(),
                bytes.length);
        return new Content(fingerprint, script);
    }

    private static String decodeUtf8(byte[] bytes, String path, String changeId) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new NopException(ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED, e)
                    .param(ARG_FILE_PATH, path).param(ARG_CHANGE_ID, changeId)
                    .param(ARG_DETAIL, "invalid UTF-8");
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static void validateFilter(SqlFileChange change) {
        Set<String> filter = change.getDbTypeFilter();
        if (filter == null || filter.isEmpty()) {
            return;
        }
        for (String value : filter) {
            if (value == null || value.trim().isEmpty()) {
                throw new NopException(ERR_DB_MIGRATION_SQL_FILE_INVALID_CONFIG)
                        .param(ARG_CHANGE_ID, change.getId())
                        .param(ARG_DETAIL, "dbTypeFilter contains a blank dialect element");
            }
        }
    }

    private static boolean matchesFilter(Set<String> filter, MigrationRenderContext context) {
        return matchesFilter(filter, context.getDialect());
    }

    private static boolean matchesFilter(Set<String> filter, IDialect dialect) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        if (dialect == null) {
            return false;
        }
        String current = DbTypeNames.currentDbType(dialect);
        for (String value : filter) {
            if (current.equals(DbTypeNames.normalizeDbType(value))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String currentResourcePath(DbChangeModel change, MigrationContext context) {
        SqlFileChange fileChange = (SqlFileChange) change;
        return MigrationResourceResolver.resolvePath(fileChange, context, fileChange.getPath(),
                fileChange.isRelativeToMigrationFile());
    }

    @Override
    public MigrationFileFingerprint currentFingerprint(DbChangeModel change, MigrationContext context) {
        SqlFileChange fileChange = (SqlFileChange) change;
        String path = currentResourcePath(change, context);
        MigrationFileFingerprint fingerprint = parseContent(fileChange, path,
                readBytes(fileChange, path)).fingerprint;
        if (matchesFilter(fileChange.getDbTypeFilter(), context.getDialect())) {
            return fingerprint;
        }
        return new MigrationFileFingerprint(fingerprint.getAlgorithm(), fingerprint.getChecksum(), 0L,
                fingerprint.getByteCount());
    }

    private static final class Content {
        final MigrationFileFingerprint fingerprint;
        final SqlScript script;

        Content(MigrationFileFingerprint fingerprint, SqlScript script) {
            this.fingerprint = fingerprint;
            this.script = script;
        }
    }
}
