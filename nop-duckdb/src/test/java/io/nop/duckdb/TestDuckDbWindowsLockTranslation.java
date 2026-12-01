package io.nop.duckdb;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestDuckDbWindowsLockTranslation {
    private NopDuckDbException translate(String message) {
        DuckDbEngine engine = new DuckDbEngine() {
            @Override
            protected Connection newJdbcConnection(String url) throws SQLException {
                throw new SQLException(message);
            }
        };
        return assertThrows(NopDuckDbException.class, () -> engine.openConnection("jdbc:duckdb:test", "test"));
    }

    @Test
    void translatesWindowsSharingViolations() {
        for (String message : new String[]{
                "IO Error: Cannot open file \"test\": The process cannot access the file because it is being used by another process.",
                "IO Error: Cannot open file \"test\": 另一个程序正在使用此文件，进程无法访问。"}) {
            NopDuckDbException error = translate(message);
            assertEquals(NopDuckDbErrors.ERR_DUCKDB_FILE_LOCKED.getErrorCode(), error.getErrorCode());
            assertTrue(error.isBizFatal());
        }
    }

    @Test
    void doesNotMisclassifyOtherOpenFailures() {
        NopDuckDbException error = translate("IO Error: Cannot open file \"test\": Access is denied.");
        assertEquals(NopDuckDbErrors.ERR_DUCKDB_CONNECT_FAILED.getErrorCode(), error.getErrorCode());
        assertFalse(error.isBizFatal());
    }
}
