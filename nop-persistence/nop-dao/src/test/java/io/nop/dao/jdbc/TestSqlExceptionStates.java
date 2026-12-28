package io.nop.dao.jdbc;

import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSqlExceptionStates {

    private static final Set<String> ALLOWED = Set.of("23", "42");

    @Test
    void testAllowsOnlyCompleteStatesFromTheAllowedClasses() {
        assertTrue(SqlExceptionStates.allSqlExceptionsInClasses(
                new RuntimeException("wrapped", new SQLException("rejected", "23000")), ALLOWED));
        assertTrue(SqlExceptionStates.allSqlExceptionsInClasses(
                new RuntimeException(new SQLException("rejected", "42S02")), ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new SQLException("rejected", "08006"), ALLOWED));
    }

    @Test
    void testNullBlankAndNonFiveCharacterStatesAreNeverAllowed() {
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new SQLException("no state", (String) null), ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new SQLException("blank", "     "), ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new SQLException("short", "23"), ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new SQLException("long", "230001"), ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new SQLException("short allowed prefix", "23 00"), ALLOWED));
    }

    @Test
    void testEveryNextAndCauseSqlExceptionMustAlsoBeAllowed() {
        SQLException allowed = new SQLException("first", "23000");
        allowed.setNextException(new SQLException("next", "08006"));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(allowed, ALLOWED));

        SQLException both = new SQLException("first", "23000");
        both.setNextException(new SQLException("next", "42S02"));
        assertTrue(SqlExceptionStates.allSqlExceptionsInClasses(both, ALLOWED));

        SQLException causeConflict = new SQLException("first", "23000");
        causeConflict.initCause(new SQLException("cause", "40001"));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(causeConflict, ALLOWED));

        SQLException nextCauseConflict = new SQLException("first", "23000");
        SQLException next = new SQLException("next", "42S02");
        next.setNextException(new SQLException("next-cause", "28000"));
        nextCauseConflict.setNextException(next);
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(nextCauseConflict, ALLOWED));
    }

    @Test
    void testNoSqlExceptionOrNullIsFalseAndNonSqlCausesAreIgnored() {
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new IllegalStateException("plain"), ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(null, ALLOWED));
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(
                new RuntimeException("no sql"), ALLOWED));
        assertTrue(SqlExceptionStates.allSqlExceptionsInClasses(
                new RuntimeException(new IllegalStateException("wrapper only",
                        new SQLException("rejected", "23000"))), ALLOWED));
    }

    @Test
    void testSharedAndCyclicObjectGraphsAreVisitedOnceByIdentity() {
        SQLException shared = new SQLException("shared", "23000");
        RuntimeException root = new RuntimeException("root", shared);
        root.addSuppressed(new IllegalStateException("duplicate route", shared));
        assertTrue(SqlExceptionStates.allSqlExceptionsInClasses(root, ALLOWED));

        SQLException first = new SQLException("first", "23000");
        SQLException second = new SQLException("second", "23000");
        first.setNextException(second);
        second.setNextException(first);
        first.initCause(second);
        assertTrue(SqlExceptionStates.allSqlExceptionsInClasses(first, ALLOWED));

        SQLException cyclicConflict = new SQLException("first", "23000");
        SQLException other = new SQLException("other", "08006");
        cyclicConflict.setNextException(other);
        other.setNextException(cyclicConflict);
        assertFalse(SqlExceptionStates.allSqlExceptionsInClasses(cyclicConflict, ALLOWED));
    }
}
