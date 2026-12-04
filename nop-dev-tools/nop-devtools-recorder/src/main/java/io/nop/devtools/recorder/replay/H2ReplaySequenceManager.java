package io.nop.devtools.recorder.replay;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * H2 实现的回放序列推进（plan 2598 Phase 4）：
 * <ul>
 *   <li>IDENTITY 列：{@code ALTER TABLE t ALTER COLUMN c RESTART WITH max+1}；</li>
 *   <li>平台序列表：UPDATE nop_sys_sequence 游标后执行注入的缓存失效回调
 *       （{@code SysSequenceGenerator::clearCache} 由宿主装配，本模块不依赖 nop-sys-dao）。</li>
 * </ul>
 */
public class H2ReplaySequenceManager implements IReplaySequenceManager {
    private final DataSource dataSource;
    /** SysSequenceGenerator 内存号段缓存失效回调；null 时跳过（仅 DB 游标推进）。 */
    private final Runnable sysSequenceCacheInvalidator;

    public H2ReplaySequenceManager(DataSource dataSource, Runnable sysSequenceCacheInvalidator) {
        this.dataSource = dataSource;
        this.sysSequenceCacheInvalidator = sysSequenceCacheInvalidator;
    }

    @Override
    public void advanceIdentityTo(String table, String column, long maxPk) {
        long next = maxPk + 1;
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement()) {
            st.execute("ALTER TABLE " + table + " ALTER COLUMN " + column + " RESTART WITH " + next);
        } catch (SQLException e) {
            throw new IllegalStateException("advance identity failed: " + table + "." + column, e);
        }
    }

    @Override
    public void advanceSequenceTo(String seqName, long nextValue) {
        try (Connection conn = dataSource.getConnection()) {
            Long current = null;
            try (PreparedStatement select = conn.prepareStatement(
                    "SELECT NEXT_VALUE FROM nop_sys_sequence WHERE SEQ_NAME = ?")) {
                select.setString(1, seqName);
                try (ResultSet rs = select.executeQuery()) {
                    if (rs.next())
                        current = rs.getLong(1);
                }
            }
            if (current == null || current < nextValue) {
                try (PreparedStatement update = conn.prepareStatement(
                        "UPDATE nop_sys_sequence SET NEXT_VALUE = ? WHERE SEQ_NAME = ?")) {
                    update.setLong(1, nextValue);
                    update.setString(2, seqName);
                    update.executeUpdate();
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("advance sequence failed: " + seqName, e);
        }
        Runnable invalidator = sysSequenceCacheInvalidator;
        if (invalidator != null)
            invalidator.run();
    }
}
