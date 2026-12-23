/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.type.StdSqlType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Date;

/**
 * Lossless textual encoding of a captured scalar value (plan D4).
 *
 * <p>A SQL NULL stays {@code null}; DECIMAL keeps its decimal digits
 * ({@code BigDecimal.toPlainString}), temporal values use their ISO-8601 text. A
 * {@code java.util.Date} (including JDBC subclasses such as {@code java.sql.Timestamp}) is
 * first rendered as the local date/time of the JVM default zone, because the stored text
 * carries no zone: the instant round-trips only when it is read back in the same zone.
 * The inverse decodes back to a typed parameter so the rendered DML binds real values,
 * never SQL literals. Types that can not round-trip faithfully (CLOB / BLOB / binary /
 * unknown) are rejected before a row is captured.
 * </p>
 */
public final class BeforeImageValues {

    private BeforeImageValues() {
    }

    /**
     * Whether the value of this column type can be stored and re-bound faithfully.
     * Binary, LOB and unknown types are excluded: a truncated image would be worse than an
     * explicit rejection.
     */
    public static boolean isSupported(StdSqlType type) {
        if (type == null) {
            return false;
        }
        switch (type) {
            case BOOLEAN:
            case TINYINT:
            case SMALLINT:
            case INTEGER:
            case BIGINT:
            case DECIMAL:
            case NUMERIC:
            case FLOAT:
            case REAL:
            case DOUBLE:
            case DATE:
            case TIME:
            case DATETIME:
            case TIMESTAMP:
            case CHAR:
            case VARCHAR:
            case JSON:
            case UUID:
                return true;
            default:
                return false;
        }
    }

    /**
     * Encodes one value. Returns {@code null} for a SQL NULL.
     */
    public static String encode(StdSqlType type, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal) {
            return ((BigDecimal) value).toPlainString();
        }
        if (value instanceof LocalDateTime || value instanceof LocalDate || value instanceof LocalTime) {
            return value.toString();
        }
        if (value instanceof Date) {
            // java.util.Date (including JDBC date/time subclasses) as the local date/time
            // text decode() parses. java.sql.Timestamp keeps its nanoseconds through
            // toInstant(); java.sql.Date/Time do not support toInstant(), so the DATE/TIME
            // shapes use their epoch millis instead.
            Instant instant = type == StdSqlType.DATE || type == StdSqlType.TIME
                    ? Instant.ofEpochMilli(((Date) value).getTime())
                    : ((Date) value).toInstant();
            LocalDateTime dateTime = LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
            if (type == StdSqlType.DATE) {
                return dateTime.toLocalDate().toString();
            }
            if (type == StdSqlType.TIME) {
                return dateTime.toLocalTime().toString();
            }
            return dateTime.toString();
        }
        return String.valueOf(value);
    }

    /**
     * Decodes a captured text back to a typed parameter for the inverse DML.
     */
    public static Object decode(StdSqlType type, String text) {
        if (text == null) {
            return null;
        }
        switch (type) {
            case BOOLEAN:
                return Boolean.valueOf(text);
            case TINYINT:
                return Byte.valueOf(text);
            case SMALLINT:
                return Short.valueOf(text);
            case INTEGER:
                return Integer.valueOf(text);
            case BIGINT:
                return Long.valueOf(text);
            case DECIMAL:
            case NUMERIC:
                return new BigDecimal(text);
            case FLOAT:
            case REAL:
            case DOUBLE:
                return Double.valueOf(text);
            case DATE:
                return LocalDate.parse(text);
            case TIME:
                return LocalTime.parse(text);
            case DATETIME:
            case TIMESTAMP:
                return LocalDateTime.parse(text);
            default:
                return text;
        }
    }
}
