/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.type.StdSqlType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The before-image value codec must round-trip every supported scalar through the
 * matching {@code decode} shape (plan D4). In particular a {@code java.util.Date} is
 * stored as zone-less local date/time text, never as an instant with a trailing {@code Z}.
 */
class TestBeforeImageValues {

    @Test
    void testNullStaysNull() {
        assertNull(BeforeImageValues.encode(StdSqlType.VARCHAR, null));
        assertNull(BeforeImageValues.decode(StdSqlType.VARCHAR, null));
    }

    @Test
    void testTemporalTextRoundTrips() {
        LocalDateTime dateTime = LocalDateTime.of(2026, 12, 23, 13, 51, 19, 123_000_000);
        assertEquals(dateTime, BeforeImageValues.decode(StdSqlType.DATETIME,
                BeforeImageValues.encode(StdSqlType.DATETIME, dateTime)));
        assertEquals(dateTime, BeforeImageValues.decode(StdSqlType.TIMESTAMP,
                BeforeImageValues.encode(StdSqlType.TIMESTAMP, dateTime)));

        LocalDate date = LocalDate.of(2026, 12, 23);
        assertEquals(date, BeforeImageValues.decode(StdSqlType.DATE,
                BeforeImageValues.encode(StdSqlType.DATE, date)));

        LocalTime time = LocalTime.of(13, 51, 19);
        assertEquals(time, BeforeImageValues.decode(StdSqlType.TIME,
                BeforeImageValues.encode(StdSqlType.TIME, time)));
    }

    @Test
    void testDecimalKeepsItsDigitsAndStringsPassThrough() {
        assertEquals(new BigDecimal("123.4500"),
                BeforeImageValues.decode(StdSqlType.DECIMAL,
                        BeforeImageValues.encode(StdSqlType.DECIMAL, new BigDecimal("123.4500"))));
        assertEquals("abc", BeforeImageValues.decode(StdSqlType.VARCHAR,
                BeforeImageValues.encode(StdSqlType.VARCHAR, "abc")));
    }

    @Test
    void testJavaUtilDateEncodesTheLocalDateTimeDecodeParses() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDateTime local = LocalDateTime.of(2026, 6, 15, 12, 30, 45, 123_000_000);
        Date date = Date.from(local.atZone(zone).toInstant());

        String text = BeforeImageValues.encode(StdSqlType.TIMESTAMP, date);

        assertFalse(text.endsWith("Z"), "the text must not be an instant: " + text);
        assertEquals(LocalDateTime.ofInstant(date.toInstant(), zone),
                BeforeImageValues.decode(StdSqlType.TIMESTAMP, text));
    }

    @Test
    void testJdbcTimestampRoundTripKeepsNanoseconds() {
        LocalDateTime local = LocalDateTime.of(2026, 6, 15, 12, 30, 45, 123_456_789);
        Timestamp timestamp = Timestamp.valueOf(local);

        String text = BeforeImageValues.encode(StdSqlType.TIMESTAMP, timestamp);

        assertEquals(local, BeforeImageValues.decode(StdSqlType.TIMESTAMP, text));
    }

    @Test
    void testJdbcDateAndTimeMatchTheirDecodeShapes() {
        LocalDate date = LocalDate.of(2026, 6, 15);
        assertEquals(date, BeforeImageValues.decode(StdSqlType.DATE,
                BeforeImageValues.encode(StdSqlType.DATE, java.sql.Date.valueOf(date))));

        LocalTime time = LocalTime.of(12, 30, 45);
        assertEquals(time, BeforeImageValues.decode(StdSqlType.TIME,
                BeforeImageValues.encode(StdSqlType.TIME, java.sql.Time.valueOf(time))));
    }
}
