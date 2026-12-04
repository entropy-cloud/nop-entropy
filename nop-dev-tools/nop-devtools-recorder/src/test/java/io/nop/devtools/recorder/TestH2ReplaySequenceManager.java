package io.nop.devtools.recorder;

import io.nop.devtools.recorder.replay.H2ReplaySequenceManager;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

import org.h2.jdbcx.JdbcDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class TestH2ReplaySequenceManager {

    private DataSource dataSource() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        try (Connection conn = ds.getConnection(); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE demo_order (order_id IDENTITY PRIMARY KEY, remark VARCHAR(100))");
            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO demo_order(order_id, remark) VALUES (?, ?)")) {
                insert.setLong(1, 1L);
                insert.setString(2, "a");
                insert.executeUpdate();
                insert.setLong(1, 2L);
                insert.setString(2, "b");
                insert.executeUpdate();
                insert.setLong(1, 3L);
                insert.setString(2, "c");
                insert.executeUpdate();
            }
            st.execute("CREATE TABLE nop_sys_sequence (seq_name VARCHAR(64) PRIMARY KEY, next_value BIGINT)");
            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO nop_sys_sequence(seq_name, next_value) VALUES (?, ?)")) {
                insert.setString(1, "Order");
                insert.setLong(2, 10L);
                insert.executeUpdate();
            }
        }
        return ds;
    }

    private long queryIdentity(DataSource ds, String sql) throws Exception {
        try (Connection conn = ds.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    public void testIdentityRestartPreventsPkCollision() throws Exception {
        DataSource ds = dataSource();
        H2ReplaySequenceManager manager = new H2ReplaySequenceManager(ds, null);
        manager.advanceIdentityTo("demo_order", "order_id", 3L);

        long next;
        try (Connection conn = ds.getConnection();
             PreparedStatement st = conn.prepareStatement(
                     "INSERT INTO demo_order(remark) VALUES (?)", Statement.RETURN_GENERATED_KEYS)) {
            st.setString(1, "d");
            st.executeUpdate();
            try (ResultSet keys = st.getGeneratedKeys()) {
                keys.next();
                next = keys.getLong(1);
            }
        }
        assertEquals(4L, next);
    }

    @Test
    public void testSequenceCursorAdvanceAndCacheInvalidator() throws Exception {
        DataSource ds = dataSource();
        AtomicInteger invalidated = new AtomicInteger();
        H2ReplaySequenceManager manager = new H2ReplaySequenceManager(ds, invalidated::incrementAndGet);

        manager.advanceSequenceTo("Order", 100L);
        assertEquals(1, invalidated.get());
        assertEquals(100L, queryIdentity(ds, "SELECT NEXT_VALUE FROM nop_sys_sequence WHERE SEQ_NAME='Order'"));

        // 已推进到的更大游标不被更小值回退
        manager.advanceSequenceTo("Order", 50L);
        assertEquals(2, invalidated.get());
        assertEquals(100L, queryIdentity(ds, "SELECT NEXT_VALUE FROM nop_sys_sequence WHERE SEQ_NAME='Order'"));
    }

    @Test
    public void testIdentityRestartOnMissingTableFailsExplicitly() throws Exception {
        DataSource ds = dataSource();
        H2ReplaySequenceManager manager = new H2ReplaySequenceManager(ds, null);
        assertThrows(RuntimeException.class, () -> manager.advanceIdentityTo("missing_table", "id", 1L));
    }
}
