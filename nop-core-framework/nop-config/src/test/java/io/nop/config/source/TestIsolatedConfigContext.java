package io.nop.config.source;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.config.ConfigPropertyAccess;
import io.nop.api.core.config.IsolatedConfigContext;
import io.nop.api.core.config.SimpleConfigProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestIsolatedConfigContext {

    private static final String KEY = "nop.isolation.probe.value";

    @Test
    public void testDefaultOffBehaviorUnchanged() {
        assertFalse(ConfigPropertyAccess.isIsolationEnabled());
        assertNull(IsolatedConfigContext.current());
        String previous = System.getProperty(KEY);
        try {
            System.setProperty(KEY, "jvm-value");
            assertEquals("jvm-value", ConfigPropertyAccess.getProperty(KEY));
            assertEquals("jvm-value", AppConfig.var(KEY));
            assertEquals("jvm-value",
                    new SysPropertyConfigSourceLoader().loadConfigSource(null).getConfigValue(KEY, null));
            SimpleConfigProvider provider = new SimpleConfigProvider();
            assertEquals("jvm-value", provider.getConfigValue(KEY, null));
            assertThrows(IllegalStateException.class,
                    () -> IsolatedConfigContext.assignConfigValue(KEY, "x"));
        } finally {
            if (previous == null)
                System.clearProperty(KEY);
            else
                System.setProperty(KEY, previous);
        }
    }

    @Test
    public void testAllConfigSurfacesReadContextViewWhenEnabled() {
        Map<String, String> view = IsolatedConfigContext.defaultBaseline();
        view.put(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED, "true");
        view.put(KEY, "view-value");
        view.put("nop.config.bootstrap-location", "classpath:probe-bootstrap.yaml");

        System.setProperty(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED, "true");
        String jvmValue = System.getProperty(KEY);
        try {
            System.setProperty(KEY, "jvm-other");
            IsolatedConfigContext.run(view, () -> {
                assertTrue(ConfigPropertyAccess.isIsolationEnabled());
                assertEquals("view-value", ConfigPropertyAccess.getProperty(KEY));
                assertEquals("view-value", AppConfig.var(KEY));
                assertEquals("view-value",
                        new SysPropertyConfigSourceLoader().loadConfigSource(null).getConfigValue(KEY, null));
                SimpleConfigProvider provider = new SimpleConfigProvider();
                assertEquals("view-value", provider.getConfigValue(KEY, null));

                // AbstractConfigProvider.getStaticConfigReference reads the context view.
                assertEquals("view-value", provider.getStaticConfigReference(KEY, String.class, null, null).get());

                // AbstractConfigProvider.reset() must resample the context view rather than JVM sysprop.
                provider.assignConfigValue(KEY, "assigned");
                assertEquals("assigned", provider.getConfigValue(KEY, null));
                provider.reset();
                assertEquals("view-value", provider.getConfigValue(KEY, null));

                // CoreInitialization bootstrap location reads the context view.
                assertEquals("classpath:probe-bootstrap.yaml", CoreInitialization.getBootstrapLocation());
                return null;
            });
            // Outside the context the JVM property remains untouched.
            assertEquals("jvm-other", AppConfig.var(KEY));
        } finally {
            System.clearProperty(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED);
            if (jvmValue == null)
                System.clearProperty(KEY);
            else
                System.setProperty(KEY, jvmValue);
        }
    }

    @Test
    public void testTwoParallelContextsDoNotLeak() throws Exception {
        Map<String, String> baseline = IsolatedConfigContext.defaultBaseline();
        baseline.put(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED, "true");
        Map<String, String> viewA = new HashMap<>(baseline);
        viewA.put(KEY, "context-A");
        viewA.put("nop.profile", "profile-A");
        Map<String, String> viewB = new HashMap<>(baseline);
        viewB.put(KEY, "context-B");
        viewB.put("nop.profile", "profile-B");

        System.setProperty(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED, "true");
        String jvmValue = System.getProperty(KEY);
        String jvmProfile = System.getProperty("nop.profile");
        final CountDownLatch entered = new CountDownLatch(2);
        AtomicReference<String> resultA = new AtomicReference<>();
        AtomicReference<String> resultB = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread ta = new Thread(() -> {
            try {
                try {
                    IsolatedConfigContext.run(viewA, () -> {
                        entered.countDown();
                        try {
                            entered.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw NopException.adapt(e);
                        }
                    SimpleConfigProvider p = new SimpleConfigProvider();
                    resultA.set(AppConfig.var(KEY) + "|" + p.getConfigValue(KEY, null)
                            + "|" + AppConfig.var("nop.profile") + "|"
                            + new SysPropertyConfigSourceLoader()
                            .loadConfigSource(null).getConfigValue(KEY, null));
                    p.assignConfigValue(KEY, "A-assigned");
                    p.reset();
                    return null;
                    });
                } catch (Throwable t) {
                    error.compareAndSet(null, t);
                }
            } catch (Throwable t) {
                error.compareAndSet(null, t);
            }
        });
        Thread tb = new Thread(() -> {
            try {
                try {
                    IsolatedConfigContext.run(viewB, () -> {
                        entered.countDown();
                        try {
                            entered.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw NopException.adapt(e);
                        }
                    SimpleConfigProvider p = new SimpleConfigProvider();
                    resultB.set(AppConfig.var(KEY) + "|" + p.getConfigValue(KEY, null)
                            + "|" + AppConfig.var("nop.profile") + "|"
                            + new SysPropertyConfigSourceLoader()
                            .loadConfigSource(null).getConfigValue(KEY, null));
                    p.assignConfigValue(KEY, "B-assigned");
                    p.reset();
                    return null;
                    });
                } catch (Throwable t) {
                    error.compareAndSet(null, t);
                }
            } catch (Throwable t) {
                error.compareAndSet(null, t);
            }
        });
        try {
            ta.start();
            tb.start();
            ta.join();
            tb.join();
            if (error.get() != null)
                throw new AssertionError(error.get());
            assertEquals("context-A|context-A|profile-A|context-A", resultA.get());
            assertEquals("context-B|context-B|profile-B|context-B", resultB.get());
            assertNull(IsolatedConfigContext.currentView());
        } finally {
            System.clearProperty(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED);
            if (jvmValue == null)
                System.clearProperty(KEY);
            else
                System.setProperty(KEY, jvmValue);
            if (jvmProfile == null)
                System.clearProperty("nop.profile");
            else
                System.setProperty("nop.profile", jvmProfile);
        }
    }
}
