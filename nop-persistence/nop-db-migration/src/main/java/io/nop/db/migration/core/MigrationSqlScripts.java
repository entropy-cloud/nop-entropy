/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.sql.SqlHelper;
import io.nop.db.migration.api.SqlScript;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_LINE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED;

/**
 * The single entry for structural SQL script validation, comment stripping and statement
 * splitting. It is shared by inline SQL render, validation, preview, fingerprinting and
 * execution so none of those paths can acquire a different lexical interpretation.
 */
public final class MigrationSqlScripts {
    public static final String INLINE = "inline";

    private MigrationSqlScripts() {
    }

    public static SqlScript parse(String sqlText, boolean splitStatements, boolean stripComments,
                                  String changeId, String filePath) {
        String text = sqlText == null ? "" : sqlText;
        validateStructure(text, changeId, filePath);
        String effective = stripComments ? maskComments(text) : text;
        List<SqlScript.Unit> units = new ArrayList<>();
        if (!splitStatements) {
            int token = firstExecutable(effective, 0, effective.length());
            if (token >= 0) {
                units.add(new SqlScript.Unit(effective, firstLine(effective, token), 0, true));
            }
            return new SqlScript(effective, units);
        }

        String splitView = sanitizeEmptySeparators(maskNonSqlQuotes(effective));
        List<SQL> parts = SqlHelper.splitSqlText(splitView);
        int cursor = 0;
        for (SQL part : parts) {
            String partText = part.getText();
            if (partText == null || partText.isEmpty()) {
                throw internalOffsetMismatch();
            }
            int found = splitView.indexOf(partText, cursor);
            if (found < 0 || found + partText.length() > splitView.length()
                    || !splitView.substring(found, found + partText.length()).equals(partText)) {
                throw internalOffsetMismatch();
            }
            cursor = found + partText.length();
            int token = firstExecutable(effective, found, cursor);
            if (token < 0) {
                continue;
            }
            units.add(new SqlScript.Unit(effective.substring(found, cursor),
                    firstLine(effective, token), found, false));
        }
        return new SqlScript(effective, units);
    }

    private static IllegalStateException internalOffsetMismatch() {
        return new IllegalStateException("SqlHelper split output does not match the validated SQL script");
    }

    private static void validateStructure(String text, String changeId, String filePath) {
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quotedEnd(text, i, c, changeId, filePath);
            } else if (c == '[') {
                i = bracketEnd(text, i, changeId, filePath);
            } else if (c == '-' && i + 1 < n && text.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0) {
                    throw malformed(changeId, filePath, lineAt(text, i), "unclosed block comment");
                }
                i = end + 2;
            } else {
                i++;
            }
        }
    }

    private static int quotedEnd(String text, int start, char quote,
                                 String changeId, String filePath) {
        int i = start + 1;
        int n = text.length();
        while (i < n) {
            if (text.charAt(i) == quote) {
                if (i + 1 < n && text.charAt(i + 1) == quote) {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        String type = quote == '\'' ? "single quote" : quote == '"' ? "double quote" : "backtick identifier";
        throw malformed(changeId, filePath, lineAt(text, start), "unclosed " + type);
    }

    private static int bracketEnd(String text, int start, String changeId, String filePath) {
        int i = start + 1;
        int n = text.length();
        while (i < n) {
            if (text.charAt(i) == ']') {
                if (i + 1 < n && text.charAt(i + 1) == ']') {
                    i += 2;
                } else {
                    return i + 1;
                }
            } else {
                i++;
            }
        }
        throw malformed(changeId, filePath, lineAt(text, start), "unclosed bracket identifier");
    }

    private static NopException malformed(String changeId, String filePath, int line, String detail) {
        return new NopException(ERR_DB_MIGRATION_SQL_SCRIPT_MALFORMED)
                .param(ARG_CHANGE_ID, changeId)
                .param(ARG_FILE_PATH, filePath)
                .param(ARG_LINE, line)
                .param(ARG_DETAIL, detail);
    }

    /** Comments outside SQL quotes become spaces; lengths, CR and LF are preserved. */
    private static String maskComments(String text) {
        StringBuilder out = new StringBuilder(text);
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = quotedEnd(text, i, c, null, null);
            } else if (c == '[') {
                i = bracketEnd(text, i, null, null);
            } else if (c == '-' && i + 1 < n && text.charAt(i + 1) == '-') {
                int end = i + 2;
                while (end < n && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
                    end++;
                }
                blank(out, i, end);
                i = end;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2) + 2;
                blank(out, i, end);
                i = end;
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static void blank(StringBuilder out, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = out.charAt(i);
            if (c != '\n' && c != '\r') {
                out.setCharAt(i, ' ');
            }
        }
    }

    /**
     * SqlHelper treats backticks and brackets as string syntax. The validated script
     * already knows those regions are quoted identifiers, so replace their non-newline
     * characters with an inert non-whitespace placeholder in the same-length split view.
     * The placeholder keeps their semicolons out of the splitter without making an
     * identifier-only unit look blank to it (which would revisit its semicolon forever).
     */
    private static String maskNonSqlQuotes(String text) {
        StringBuilder out = new StringBuilder(text);
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\'' || c == '"') {
                i = quotedEnd(text, i, c, null, null);
            } else if (c == '-' && i + 1 < n && text.charAt(i + 1) == '-') {
                int end = i + 2;
                while (end < n && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
                    end++;
                }
                i = end;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                i = text.indexOf("*/", i + 2) + 2;
            } else if (c == '`') {
                int end = quotedEnd(text, i, c, null, null);
                placeholderForSplit(out, i, end);
                i = end;
            } else if (c == '[') {
                int end = bracketEnd(text, i, null, null);
                placeholderForSplit(out, i, end);
                i = end;
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static void placeholderForSplit(StringBuilder out, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = out.charAt(i);
            if (c != '\n' && c != '\r') {
                out.setCharAt(i, 'x');
            }
        }
    }

    /**
     * SqlHelper revisits the same semicolon forever when the segment before it is blank.
     * Remove only those redundant separators from the same-length split view; a separator
     * following real SQL text (including quoted content) is untouched and controls splitting.
     */
    private static String sanitizeEmptySeparators(String splitView) {
        StringBuilder out = new StringBuilder(splitView);
        int n = splitView.length();
        int segmentStart = 0;
        int i = 0;
        while (i < n) {
            char c = splitView.charAt(i);
            if (c == '\'' || c == '"') {
                i = quotedEnd(splitView, i, c, null, null);
            } else if (c == '-' && i + 1 < n && splitView.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && splitView.charAt(i) != '\n' && splitView.charAt(i) != '\r') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && splitView.charAt(i + 1) == '*') {
                i = splitView.indexOf("*/", i + 2) + 2;
            } else if (c == ';') {
                // Decide against the same masked view SqlHelper sees. Identifier-only
                // units have nonblank inert characters there, so their separators are
                // retained; blank separators never reach the splitter's revisit loop.
                if (firstExecutable(splitView, segmentStart, i) < 0) {
                    out.setCharAt(i, ' ');
                }
                segmentStart = i + 1;
                i++;
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static int firstExecutable(String text, int from, int to) {
        int i = from;
        while (i < to) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == ';') {
                i++;
            } else if (c == '-' && i + 1 < to && text.charAt(i + 1) == '-') {
                i += 2;
                while (i < to && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                    i++;
                }
            } else if (c == '/' && i + 1 < to && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                i = end < 0 || end + 2 > to ? to : end + 2;
            } else {
                return i;
            }
        }
        return -1;
    }

    private static int firstLine(String text, int offset) {
        return lineAt(text, offset);
    }

    private static int lineAt(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                line++;
            } else if (c == '\r' && (i + 1 >= text.length() || text.charAt(i + 1) != '\n')) {
                line++;
            }
        }
        return line;
    }
}
