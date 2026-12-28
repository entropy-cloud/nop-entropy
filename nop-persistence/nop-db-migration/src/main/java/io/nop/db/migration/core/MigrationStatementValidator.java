/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.api.SqlScript;

import java.util.Locale;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_KEYWORD;
import static io.nop.db.migration.DbMigrationErrors.ARG_LINE;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATEMENT_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT;

/**
 * The statement boundary check shared by preview and execution (plan D13, design 04 §8.4):
 * a {@code sql} escape hatch payload may not contain a transaction or connection state
 * control statement.
 *
 * <p>The check is token-aware, not a substring match: string literals, quoted identifiers
 * and comments are skipped before the first effective token is read, and only the
 * following token is inspected for the forms that need a second token ({@code START
 * TRANSACTION}, {@code SET AUTOCOMMIT / TRANSACTION / SESSION CHARACTERISTICS},
 * {@code LOCK / UNLOCK TABLE[S]}). A statement is never scanned beyond that position, so
 * {@code CASE ... END}, {@code SELECT end FROM t} or {@code CREATE TABLE commit (...)} are
 * not rejected.</p>
 *
 * <p>A multi-statement payload is split with the same {@link SqlHelper} split the
 * execution side uses, so every statement that would be executed is checked. The error
 * carries only the offending keyword, never the SQL text.</p>
 */
public final class MigrationStatementValidator {

    private MigrationStatementValidator() {
    }

    /**
     * Validates the payload of one escape hatch statement.
     *
     * @param statement           the escape hatch statement (only {@code source=SQL} is checked)
     * @param version             the migration version, for the error
     * @param changeId            the change id, for the error
     * @param firstStatementIndex the index of the first statement of the payload in the
     *                            flattened statement sequence of the change
     * @return the number of statements the payload contributes to that sequence
     */
    public static int validateEscapeHatch(EscapeHatchStatement statement, String version,
                                          String changeId, int firstStatementIndex) {
        if (statement == null || statement.getSource() != EscapeHatchSource.SQL) {
            return 1;
        }
        SqlScript script = statement.getSqlScript();
        if (script == null) {
            script = MigrationSqlScripts.parse(statement.getPayload(), statement.isMultiStatement(),
                    statement.isStripComments(), changeId, MigrationSqlScripts.INLINE);
        }
        if (script.getUnits().isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_FILE_PATH, MigrationSqlScripts.INLINE)
                    .param(ARG_LINE, 1)
                    .param(ARG_DETAIL, "no executable SQL statement");
        }
        int index = firstStatementIndex;
        for (SqlScript.Unit unit : script.getUnits()) {
            String keyword = transactionControlKeyword(unit.getSql());
            if (keyword != null) {
                throw new NopException(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT)
                        .param(ARG_VERSION, version)
                        .param(ARG_CHANGE_ID, changeId)
                        .param(ARG_STATEMENT_INDEX, index)
                        .param(ARG_KEYWORD, keyword);
            }
            index++;
        }
        return script.getUnits().size();
    }

    public static int validateSqlFile(SqlFileStatement statement, String version,
                                      String changeId, int statementIndex) {
        String keyword = transactionControlKeyword(statement.getSql());
        if (keyword != null) {
            throw new NopException(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT)
                    .param(ARG_VERSION, version)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_STATEMENT_INDEX, statementIndex)
                    .param(ARG_KEYWORD, keyword);
        }
        return 1;
    }

    /**
     * The transaction / connection state control keyword of a statement, or {@code null}
     * when the statement is not one. Only the first effective token is inspected (plus the
     * second/third token of the forms that need them).
     */
    public static String transactionControlKeyword(String sqlText) {
        if (sqlText == null) {
            return null;
        }
        int[] position = {0};
        String first = nextWord(sqlText, position);
        if (first == null) {
            return null;
        }
        switch (first) {
            case "COMMIT":
            case "ROLLBACK":
            case "SAVEPOINT":
            case "RELEASE":
            case "BEGIN":
            case "END":
            case "ABORT":
                return first;
            case "START": {
                String second = nextWord(sqlText, position);
                return "TRANSACTION".equals(second) ? first + " " + second : null;
            }
            case "SET": {
                String second = nextWord(sqlText, position);
                if ("AUTOCOMMIT".equals(second) || "TRANSACTION".equals(second)) {
                    return first + " " + second;
                }
                if ("SESSION".equals(second)) {
                    String third = nextWord(sqlText, position);
                    if ("CHARACTERISTICS".equals(third)) {
                        return first + " " + second + " " + third;
                    }
                }
                return null;
            }
            case "LOCK":
            case "UNLOCK": {
                String second = nextWord(sqlText, position);
                return "TABLE".equals(second) || "TABLES".equals(second)
                        ? first + " " + second : null;
            }
            default:
                return null;
        }
    }

    /**
     * Reads the next effective word token, skipping whitespace, comments, string literals
     * and quoted identifiers. Returns {@code null} at the end of the text.
     */
    private static String nextWord(String sqlText, int[] position) {
        int n = sqlText.length();
        int i = position[0];
        while (i < n) {
            char c = sqlText.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '-' && i + 1 < n && sqlText.charAt(i + 1) == '-') {
                i = skipLineComment(sqlText, i + 2);
            } else if (c == '/' && i + 1 < n && sqlText.charAt(i + 1) == '*') {
                i = skipBlockComment(sqlText, i + 2);
            } else if (c == '\'' || c == '"' || c == '`') {
                i = skipQuoted(sqlText, i + 1, c);
            } else if (c == '[') {
                i = skipQuoted(sqlText, i + 1, ']');
            } else if (Character.isLetter(c) || c == '_' || c == '$') {
                int start = i;
                i++;
                while (i < n && (Character.isLetterOrDigit(sqlText.charAt(i))
                        || sqlText.charAt(i) == '_' || sqlText.charAt(i) == '$')) {
                    i++;
                }
                position[0] = i;
                return sqlText.substring(start, i).toUpperCase(Locale.ROOT);
            } else {
                // punctuation such as '(' or ';' is not a word token
                i++;
            }
        }
        position[0] = i;
        return null;
    }

    private static int skipLineComment(String sqlText, int from) {
        int end = sqlText.indexOf('\n', from);
        return end < 0 ? sqlText.length() : end + 1;
    }

    private static int skipBlockComment(String sqlText, int from) {
        int end = sqlText.indexOf("*/", from);
        return end < 0 ? sqlText.length() : end + 2;
    }

    private static int skipQuoted(String sqlText, int from, char quote) {
        int n = sqlText.length();
        int i = from;
        while (i < n) {
            if (sqlText.charAt(i) == quote) {
                if (i + 1 < n && sqlText.charAt(i + 1) == quote) {
                    // a doubled quote is an escaped quote, not the end
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        return n;
    }
}
