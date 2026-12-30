package io.nop.api.core.config;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;

/**
 * Per-loader / per-thread isolated system-property view for ClassLoader-isolated
 * test execution.
 *
 * <p>Opt-in via system property {@value ConfigPropertyAccess#CFG_TEST_CLASSLOADER_ISOLATION_ENABLED}.
 * When the switch is absent or false, {@link #current()} returns null and all
 * config reads delegate verbatim to JVM {@link System#getProperty(String)},
 * preserving default behavior byte-for-byte.
 *
 * <p>When enabled, an executor activates a context identified by the loader
 * hash (typically also setting TCCL to the isolated loader) before running a
 * test class and clears it in a finally block. Threads spawned inside that
 * execution can inherit the same view explicitly via {@link #runWith(Map, Supplier)}
 * or {@link #inheritableView()}.
 */
public final class IsolatedConfigContext {
    private static final ThreadLocal<Map<String, String>> s_view = new ThreadLocal<>();

    private IsolatedConfigContext() {
    }

    public static boolean isEnabled() {
        return ConfigPropertyAccess.isIsolationEnabled();
    }

    public static Map<String, String> currentView() {
        return s_view.get();
    }

    public static IsolatedConfigContext current() {
        return currentRaw() != null && isEnabled() ? new IsolatedConfigContext() : null;
    }

    /** Returns the active context whenever a view is installed (before switch evaluation). */
    public static IsolatedConfigContext currentRaw() {
        return s_view.get() != null ? new IsolatedConfigContext() : null;
    }

    /**
     * Returns an unmodifiable snapshot of the view for propagation to child threads.
     */
    public static Map<String, String> inheritableView() {
        Map<String, String> view = s_view.get();
        return view == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(view));
    }

    public String getProperty(String name) {
        Map<String, String> view = s_view.get();
        return view == null ? null : view.get(name);
    }

    public Map<?, ?> getProperties() {
        Map<String, String> view = s_view.get();
        if (view == null)
            return Collections.emptyMap();
        Properties props = new Properties();
        props.putAll(view);
        return props;
    }

    /**
     * Snapshot of JVM system properties as the initial baseline for an isolated
     * context (environment-like defaults are inherited; changes inside a context
     * never write back to JVM system properties).
     */
    public static Map<String, String> defaultBaseline() {
        Map<String, String> baseline = new LinkedHashMap<>();
        Properties sys = System.getProperties();
        for (String name : sys.stringPropertyNames()) {
            if (ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED.equals(name))
                continue;
            baseline.put(name, sys.getProperty(name));
        }
        return baseline;
    }

    /** Runs supplier with an exact per-context property view (never mutating JVM properties). */
    public static <T> T run(Map<String, String> view, Supplier<T> supplier) {
        Map<String, String> saved = s_view.get();
        Map<String, String> copy = Collections.unmodifiableMap(new LinkedHashMap<>(view));
        s_view.set(copy);
        try {
            return supplier.get();
        } finally {
            if (saved == null)
                s_view.remove();
            else
                s_view.set(saved);
        }
    }

    /**
     * Creates a fresh, isolated property view keyed by the loader hash. Each call
     * snapshots JVM system properties as the baseline so parallel loaders never
     * share mutable state.
     */
    public static Map<String, String> newView(String hash) {
        return defaultBaseline();
    }

    /** Runs supplier with a fresh view for the given loader hash. */
    public static <T> T runWithHash(String hash, Supplier<T> supplier) {
        return run(newView(hash), supplier);
    }

    /** Sets an override in the current view (opt-in mode only; fails fast otherwise). */
    public static void assignConfigValue(String name, String value) {
        Map<String, String> view = s_view.get();
        if (view == null)
            throw new IllegalStateException("IsolatedConfigContext is not active");
        // The active view is unmodifiable; replace with a mutable copy.
        Map<String, String> mutable = new LinkedHashMap<>(view);
        if (value == null)
            mutable.remove(name);
        else
            mutable.put(name, value);
        s_view.set(Collections.unmodifiableMap(mutable));
    }

    /** Clears the thread-local view; used by destroy contract. */
    public static void clear() {
        s_view.remove();
    }
}
