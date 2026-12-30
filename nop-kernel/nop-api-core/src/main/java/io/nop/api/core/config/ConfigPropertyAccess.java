package io.nop.api.core.config;

import io.nop.api.core.util.SourceLocation;
import io.nop.api.core.util.StaticValue;

import java.util.Map;

/**
 * Single access point for JVM-level system property reads used by config loading.
 *
 * <p>When {@link IsolatedConfigContext#isEnabled()} is false, every method delegates
 * verbatim to {@link System#getProperty(String)} / {@link System#getProperties()}.
 * When enabled, reads are served from the current context's per-loader/per-thread
 * {@link Properties} view, so isolated loaders do not share JVM-wide configuration.
 */
public final class ConfigPropertyAccess {
    public static final String CFG_TEST_CLASSLOADER_ISOLATION_ENABLED =
            "nop.test.classloader-isolation.enabled";

    private ConfigPropertyAccess() {
    }

    public static boolean isIsolationEnabled() {
        IsolatedConfigContext ctx = IsolatedConfigContext.currentRaw();
        if (ctx != null) {
            String flag = ctx.getProperty(CFG_TEST_CLASSLOADER_ISOLATION_ENABLED);
            if (flag != null)
                return Boolean.parseBoolean(flag);
            return true;
        }
        return Boolean.parseBoolean(System.getProperty(CFG_TEST_CLASSLOADER_ISOLATION_ENABLED));
    }

    public static String getProperty(String name) {
        IsolatedConfigContext ctx = IsolatedConfigContext.current();
        return ctx != null ? ctx.getProperty(name) : System.getProperty(name);
    }

    public static Map<?, ?> getProperties() {
        IsolatedConfigContext ctx = IsolatedConfigContext.current();
        return ctx != null ? ctx.getProperties() : System.getProperties();
    }

    public static StaticValue<String> staticValueOf(String name) {
        return StaticValue.valueOf(getProperty(name));
    }

    public static <T> IConfigReference<T> makeConfigReference(SourceLocation loc, String varName,
                                                               Class<T> clazz) {
        String prop = getProperty(varName);
        return new DefaultConfigReference<T>(loc, varName, clazz, null,
                StaticValue.build(varName, clazz, prop));
    }
}
