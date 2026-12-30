import io.nop.api.core.time.CoreMetrics;
import io.nop.api.core.time.IClock;

import java.lang.ref.WeakReference;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Handler;
import java.util.logging.LogManager;

/**
 * Code executed INSIDE the isolated ClassLoader.
 * JDK 26 DriverManager.deregisterDriver rejects a Driver whose class loader is not
 * the caller's loader, so deregistration, connection close, clock restore and
 * global-surface restore must all be performed by code loaded by that loader.
 */
public class DestroyProbeHelper {
    public static final class ProbeClock implements IClock {
        private final long base;

        public ProbeClock(long base) {
            this.base = base;
        }

        @Override
        public long currentTimeMillis() {
            return base;
        }

        @Override
        public long nanoTime() {
            return base * 1_000_000L;
        }

        @Override
        public java.time.LocalDate currentDate() {
            return java.time.Instant.ofEpochMilli(base).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        }

        @Override
        public java.time.LocalDateTime currentDateTime() {
            return java.time.Instant.ofEpochMilli(base).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime();
        }
    }

    public static final class ProbeDriver implements Driver {
        private final String dbName;

        public ProbeDriver(String dbName) {
            this.dbName = dbName;
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url))
                return null;
            return new NoopConnection();
        }

        @Override
        public boolean acceptsURL(String url) {
            return ("jdbc:probe:" + dbName).equals(url);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getLogger("probe.driver." + dbName);
        }
    }

    public static final class NoopConnection implements Connection {
        private boolean closed;

        private void check() throws SQLException {
            if (closed)
                throw new SQLException("connection closed");
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public java.sql.Statement createStatement() throws SQLException {
            check();
            throw new SQLException("not supported");
        }

        @Override
        public java.sql.PreparedStatement prepareStatement(String sql) throws SQLException {
            check();
            throw new SQLException("not supported");
        }

        @Override
        public java.sql.CallableStatement prepareCall(String sql) throws SQLException {
            check();
            throw new SQLException("not supported");
        }

        @Override
        public String nativeSQL(String sql) {
            return sql;
        }

        @Override
        public void setAutoCommit(boolean autoCommit) {
        }

        @Override
        public boolean getAutoCommit() {
            return true;
        }

        @Override
        public void commit() {
        }

        @Override
        public void rollback() {
        }

        @Override
        public java.sql.DatabaseMetaData getMetaData() {
            return null;
        }

        @Override
        public void setReadOnly(boolean readOnly) {
        }

        @Override
        public boolean isReadOnly() {
            return false;
        }

        @Override
        public void setCatalog(String catalog) {
        }

        @Override
        public String getCatalog() {
            return null;
        }

        @Override
        public void setTransactionIsolation(int level) {
        }

        @Override
        public int getTransactionIsolation() {
            return Connection.TRANSACTION_READ_COMMITTED;
        }

        @Override
        public java.sql.SQLWarning getWarnings() {
            return null;
        }

        @Override
        public void clearWarnings() {
        }

        @Override
        public java.sql.Statement createStatement(int type, int concurrency) {
            return null;
        }

        @Override
        public java.sql.PreparedStatement prepareStatement(String sql, int type, int concurrency) {
            return null;
        }

        @Override
        public java.sql.CallableStatement prepareCall(String sql, int type, int concurrency) {
            return null;
        }

        @Override
        public java.util.Map<String, Class<?>> getTypeMap() {
            return new java.util.HashMap<>();
        }

        @Override
        public void setTypeMap(java.util.Map<String, Class<?>> map) {
        }

        @Override
        public void setHoldability(int holdability) {
        }

        @Override
        public int getHoldability() {
            return 0;
        }

        @Override
        public java.sql.Savepoint setSavepoint() {
            return null;
        }

        @Override
        public java.sql.Savepoint setSavepoint(String name) {
            return null;
        }

        @Override
        public void rollback(java.sql.Savepoint savepoint) {
        }

        @Override
        public void releaseSavepoint(java.sql.Savepoint savepoint) {
        }

        @Override
        public java.sql.Statement createStatement(int type, int concurrency, int holdability) {
            return null;
        }

        @Override
        public java.sql.PreparedStatement prepareStatement(String sql, int type, int concurrency, int holdability) {
            return null;
        }

        @Override
        public java.sql.CallableStatement prepareCall(String sql, int type, int concurrency, int holdability) {
            return null;
        }

        @Override
        public java.sql.PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) {
            return null;
        }

        @Override
        public java.sql.PreparedStatement prepareStatement(String sql, int[] columnIndexes) {
            return null;
        }

        @Override
        public java.sql.PreparedStatement prepareStatement(String sql, String[] columnNames) {
            return null;
        }

        @Override
        public void setClientInfo(String name, String value) {
        }

        @Override
        public void setClientInfo(Properties properties) {
        }

        @Override
        public String getClientInfo(String name) {
            return null;
        }

        @Override
        public Properties getClientInfo() {
            return new Properties();
        }

        @Override
        public java.sql.Array createArrayOf(String typeName, Object[] elements) {
            return null;
        }

        @Override
        public java.sql.Blob createBlob() {
            return null;
        }

        @Override
        public java.sql.Clob createClob() {
            return null;
        }

        @Override
        public java.sql.NClob createNClob() {
            return null;
        }

        @Override
        public java.sql.Struct createStruct(String typeName, Object[] attributes) {
            return null;
        }

        @Override
        public java.sql.SQLXML createSQLXML() {
            return null;
        }

        @Override
        public boolean isValid(int timeout) {
            return !closed;
        }

        @Override
        public void setSchema(String schema) {
        }

        @Override
        public String getSchema() {
            return null;
        }

        @Override
        public void abort(java.util.concurrent.Executor executor) {
            closed = true;
        }

        @Override
        public void setNetworkTimeout(java.util.concurrent.Executor executor, int milliseconds) {
        }

        @Override
        public int getNetworkTimeout() {
            return 0;
        }

        @Override
        public <T> T unwrap(Class<T> iface) {
            return iface.cast(this);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return iface.isInstance(this);
        }
    }

    /** Loads H2 Driver via SPI and opens/closes a mem DB whose UUID is passed in. */
    public static void initH2(String dbUuid) throws Exception {
        Class.forName("org.h2.Driver", true, DestroyProbeHelper.class.getClassLoader());
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:" + dbUuid + ";DB_CLOSE_DELAY=-1")) {
            try (java.sql.Statement st = c.createStatement()) {
                st.execute("CREATE TABLE probe(id INT)");
                st.execute("INSERT INTO probe(id) VALUES (1)");
            }
        }
    }

    /** Opens a live connection from inside the isolated loader (JDK caller-class check). */
    public static Connection openConnection(String dbUuid) throws Exception {
        return DriverManager.getConnection("jdbc:h2:mem:" + dbUuid + ";DB_CLOSE_DELAY=-1");
    }

    /** Opens a connection and stores it in the outer map by loader identity. */
    public static void openAndTrack(String dbUuid, Map<ClassLoader, List<Connection>> connections) throws Exception {
        Connection c = openConnection(dbUuid);
        connections.computeIfAbsent(DestroyProbeHelper.class.getClassLoader(), k -> new ArrayList<>()).add(c);
    }

    /** Faster variant of initH2: single SPI load + one mem DB, no SQL DDL. */
    public static void initH2Simple(String dbUuid) throws Exception {
        Class.forName("org.h2.Driver", true, DestroyProbeHelper.class.getClassLoader());
        try (Connection c = openConnection(dbUuid)) {
            // connection opened and closed inside isolated loader
        }
    }

    /** Sets an isolated clock returning baseMillis, and returns a WeakReference to it. */
    public static WeakReference<Object> setClock(long baseMillis) throws Exception {
        IClock clock = new ProbeClock(baseMillis);
        CoreMetrics.registerClock(clock);
        return new WeakReference<>(clock);
    }

    public static long currentTimeMillis() {
        return CoreMetrics.currentTimeMillis();
    }

    /** Returns driver count for this loader plus registered probe drivers. */
    public static int ownDriverCount() {
        ClassLoader cl = DestroyProbeHelper.class.getClassLoader();
        int n = 0;
        Enumeration<Driver> es = DriverManager.getDrivers();
        while (es.hasMoreElements()) {
            if (es.nextElement().getClass().getClassLoader() == cl)
                n++;
        }
        return n;
    }

    public static int countH2Drivers() {
        int n = 0;
        Enumeration<Driver> es = DriverManager.getDrivers();
        while (es.hasMoreElements()) {
            if ("org.h2.Driver".equals(es.nextElement().getClass().getName()))
                n++;
        }
        return n;
    }

    public static int deregisterOwnDriversAndCloseConnections() throws SQLException {
        ClassLoader cl = DestroyProbeHelper.class.getClassLoader();
        List<Driver> own = new ArrayList<>();
        Enumeration<Driver> es = DriverManager.getDrivers();
        while (es.hasMoreElements()) {
            Driver d = es.nextElement();
            if (d.getClass().getClassLoader() == cl)
                own.add(d);
        }
        // DriverManager.closeConnections is package-private in java.sql; closing all
        // connections opened by this loader is done by tracking them in destroyProbe.
        for (Driver d : own)
            DriverManager.deregisterDriver(d);
        return own.size();
    }
}
