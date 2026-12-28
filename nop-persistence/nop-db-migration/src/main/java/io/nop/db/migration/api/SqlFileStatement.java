/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.SqlFileChange;

import java.util.Objects;

/**
 * One executable SQL_FILE unit. The statement carries the already parsed effective SQL
 * and source provenance; validation, preview, fingerprinting and execution never parse
 * the file again.
 */
public final class SqlFileStatement extends MigrationStatement {
    private final SqlFileChange input;
    private final String version;
    private final String resourcePath;
    private final String sql;
    private final int line;
    private final int statementIndex;
    private final int statementCount;
    private final boolean opaque;
    private final String sourceLocation;
    private final MigrationFileFingerprint fingerprint;

    public SqlFileStatement(SqlFileChange input, String version, String resourcePath, String sql,
                            int line, int statementIndex, int statementCount, boolean opaque,
                            String sourceLocation, MigrationFileFingerprint fingerprint) {
        this.input = input;
        this.version = version;
        this.resourcePath = resourcePath;
        this.sql = sql;
        this.line = line;
        this.statementIndex = statementIndex;
        this.statementCount = statementCount;
        this.opaque = opaque;
        this.sourceLocation = sourceLocation;
        this.fingerprint = fingerprint;
    }

    @Override
    public MigrationStatementKind getKind() {
        return MigrationStatementKind.SQL_FILE;
    }

    public SqlFileChange getInput() {
        return input;
    }

    public String getChangeId() {
        return input == null ? null : input.getId();
    }

    public String getVersion() {
        return version;
    }

    public String getResourcePath() {
        return resourcePath;
    }

    public String getSql() {
        return sql;
    }

    public int getLine() {
        return line;
    }

    public int getStatementIndex() {
        return statementIndex;
    }

    public int getStatementCount() {
        return statementCount;
    }

    public boolean isOpaque() {
        return opaque;
    }

    public String getSourceLocation() {
        return sourceLocation;
    }

    public MigrationFileFingerprint getFingerprint() {
        return fingerprint;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SqlFileStatement)) {
            return false;
        }
        SqlFileStatement that = (SqlFileStatement) o;
        return line == that.line && statementIndex == that.statementIndex
                && statementCount == that.statementCount && opaque == that.opaque
                && Objects.equals(input, that.input) && Objects.equals(version, that.version)
                && Objects.equals(resourcePath, that.resourcePath) && Objects.equals(sql, that.sql)
                && Objects.equals(sourceLocation, that.sourceLocation)
                && Objects.equals(fingerprint, that.fingerprint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(input, version, resourcePath, fingerprint);
    }

    @Override
    public String toString() {
        return "SqlFileStatement{changeId=" + getChangeId() + ", version=" + version
                + ", resourcePath=" + resourcePath + ", line=" + line
                + ", statementIndex=" + statementIndex + ", statementCount=" + statementCount
                + ", opaque=" + opaque + ", sql=" + sql + ", sourceLocation=" + sourceLocation
                + ", fingerprint=" + fingerprint + "}";
    }

}
