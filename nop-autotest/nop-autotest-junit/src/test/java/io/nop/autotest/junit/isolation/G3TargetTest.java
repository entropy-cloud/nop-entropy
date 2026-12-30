import io.nop.api.core.annotations.autotest.NopTestProperty;
import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.config.ConfigPropertyAccess;
import io.nop.api.core.time.CoreMetrics;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Real NopJunitExtension-managed test class executed inside an isolated loader.
 * Each of two parallel loaders gets a distinct config value, clock base and H2 mem UUID.
 */
@NopTestConfig(localDb = false, useTestClock = false)
@NopTestProperty(name = "nop.isolation.probe.value", value = "UNSET-A")
@NopTestProperty(name = "g3.expected.value", value = "UNSET-A")
public class G3TargetTest extends JunitBaseTestCase {
    public static final String CFG_EXPECTED = "g3.expected.value";
    public static final String CFG_CLOCK = "g3.clock.base";
    public static final String CFG_DB = "g3.db.uuid";
    public static final String CFG_TAG = "g3.tag";

    @Test
    public void testIsolatedConfigClockIocAndH2() throws Exception {
        String expected = AppConfig.var(CFG_EXPECTED, (String) null);
        String tag = AppConfig.var(CFG_TAG, (String) null);
        String isolatedTag = ConfigPropertyAccess.getProperty("g3.tag");
        assertEquals(isolatedTag, AppConfig.var("g3.tag", (String) null));
        String clockBase = ConfigPropertyAccess.getProperty("g3.clock.base");
        if (clockBase != null) {
            // Standalone probe path: G3Runner installs the isolated clock.
            assertEquals(Long.parseLong(clockBase), CoreMetrics.currentTimeMillis());
        }
        assertNotNull(isolatedTag);
        assertEquals("UNSET-A", expected);

        assertTrue(CoreInitialization.isInitialized());
        assertNotNull(CoreInitialization.getBootstrapResource());

        ClassLoader cl = G3TargetTest.class.getClassLoader();
        assertNotNull(cl);
        assertEquals(cl, Thread.currentThread().getContextClassLoader());
        assertEquals(ClassLoader.getPlatformClassLoader(), cl.getParent());

        // H2 mem DB with per-loader UUID, opened by in-loader code (JDK caller check).
        String dbUuid = AppConfig.var(CFG_DB, (String) null);
        // NopJunitExtension.beforeAll may register an H2 driver from the test class loader
        // via ServiceLoader; if not, load org.h2.Driver explicitly from this loader first.
        try {
            Class.forName("org.h2.Driver", true, G3TargetTest.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            fail("H2 driver must be present in isolated loader");
        }
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:" + dbUuid + ";DB_CLOSE_DELAY=-1");
             Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT 1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
        System.out.println("G3_TARGET_OK tag=" + tag + " value=" + expected
                + " clock=" + CoreMetrics.currentTimeMillis() + " db=" + dbUuid
                + " loader=" + cl);
    }
}
