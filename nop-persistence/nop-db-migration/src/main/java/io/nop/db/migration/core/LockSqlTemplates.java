/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.StringHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.IDialect;
import io.nop.xlang.api.XLang;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The module-owned lock SQL templates (D3): every statement of the guard-table carrier is
 * rendered from {@code /nop/db-migration/xlib/lock.xlib} by the target {@link IDialect}, so
 * the Java code has no dialect-name branch and no hand-written dialect SQL.
 *
 * <p>Dialect differences are expressed by an optional
 * {@code /nop/db-migration/xlib/lock_<dialect>.xlib} that extends the base library
 * ({@code x:extends}); the override is selected by file existence, the same mechanism as
 * {@code DdlSqlCreator.getDmlLibPath}. Identifier normalization and column type mapping
 * happen inside the templates through {@link IDialect}.</p>
 */
final class LockSqlTemplates {

    static final String BASE_LIB_PATH = "/nop/db-migration/xlib/lock.xlib";
    static final String DIALECT_LIB_PREFIX = "/nop/db-migration/xlib/lock_";

    private final String libPath;
    private final IDialect dialect;
    private final String tableName;

    LockSqlTemplates(IDialect dialect, String tableName) {
        this(dialect, tableName, resolveLibPath(dialect.getName(),
                path -> VirtualFileSystem.instance().getResource(path).exists()));
    }

    LockSqlTemplates(IDialect dialect, String tableName, String libPath) {
        this.dialect = dialect;
        this.tableName = tableName;
        this.libPath = libPath;
    }

    /**
     * The dialect-specific override when it exists, else the base template. A dialect name
     * with a dot (for example {@code mysql5.7}) falls back to its base dialect file
     * ({@code lock_mysql.xlib}), mirroring {@code DdlSqlCreator.getDmlLibPath}.
     */
    static String resolveLibPath(String dialectName, Predicate<String> resourceExists) {
        String exact = DIALECT_LIB_PREFIX + dialectName + ".xlib";
        if (resourceExists.test(exact)) {
            return exact;
        }
        if (dialectName != null && dialectName.indexOf('.') > 0) {
            String base = DIALECT_LIB_PREFIX + StringHelper.firstPart(dialectName, '.') + ".xlib";
            if (resourceExists.test(base)) {
                return base;
            }
        }
        return BASE_LIB_PATH;
    }

    String getLibPath() {
        return libPath;
    }

    /** Create-table segment; the caller probes {@code existsTable} first (D4). */
    String createTable() {
        return render("CreateLockTable");
    }

    /** Conditional-insert segment of the acquire path. */
    String insertRow() {
        return render("InsertLockRow");
    }

    /** Row read segment used after an insert failure. */
    String readRow() {
        return render("ReadLockRow");
    }

    /** Expired-row takeover segment (expiry decided by the database clock, D14). */
    String preemptRow() {
        return render("PreemptLockRow");
    }

    /** Owner + version lease extension segment. */
    String renewRow() {
        return render("RenewLockRow");
    }

    /** Owner + version release segment. */
    String releaseRow() {
        return render("ReleaseLockRow");
    }

    private String render(String tagName) {
        Map<String, Object> args = new HashMap<>();
        args.put("dialect", dialect);
        args.put("tableName", tableName);
        return XLang.getTagAction(libPath, tagName).generateText(XLang.newEvalScope(args));
    }
}
