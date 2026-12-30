import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.nop.api.core.exceptions.NopException;

/**
 * G1 destroy-contract probe. Each phase runs in its own method so no JIT/stack
 * local survives into the GC assertion frame (baseline root cause).
 */
public class DestroyProbe {
    static final String PROBE_CP = "probe.cp";
    static final String H2_JAR = "h2.jar";
    static final String HELPER_DIR = "helper.dir";
    static final int MAX_GC_ROUNDS = 3;
    static final long GC_TIMEOUT_MS = 3000;

    static final class ProbeTask implements Runnable {
        final Handles[] hs;
        final int index;
        final String name;
        final String dbUuid;
        final long baseMillis;
        final Map<ClassLoader, List<java.sql.Connection>> connections;

        ProbeTask(Handles[] hs, int index, String name, String dbUuid, long baseMillis,
                  Map<ClassLoader, List<java.sql.Connection>> connections) {
            this.hs = hs;
            this.index = index;
            this.name = name;
            this.dbUuid = dbUuid;
            this.baseMillis = baseMillis;
            this.connections = connections;
        }

        @Override
        public void run() {
            try {
                hs[index] = runOne(name, dbUuid, baseMillis, connections);
            } catch (Throwable e) {
                throw NopException.adapt(e);
            }
        }
    }

    static URL[] urls() throws Exception {
        List<URL> us = new ArrayList<>();
        for (String p : System.getProperty(PROBE_CP).split(":")) {
            Path f = Path.of(p);
            if (!java.nio.file.Files.exists(f))
                continue;
            us.add(f.toUri().toURL());
        }
        return us.toArray(new URL[0]);
    }

    static URLClassLoader newLoader(String name) throws Exception {
        return new URLClassLoader(name, urls(), ClassLoader.getPlatformClassLoader());
    }

    static final class Handles {
        WeakReference<ClassLoader> loader;
        WeakReference<Class<?>> metricsClass;
        WeakReference<Class<?>> helperClass;
        WeakReference<Object> clock;
        String dbUuid;
        long isolatedMillis;
        int ownDriversBeforeDestroy;
        int deregistered;
        boolean clockIsolated;
        boolean h2DriverIsolated;
    }

    static Handles runOne(String name, String dbUuid, long baseMillis,
                          Map<ClassLoader, List<java.sql.Connection>> connections) throws Exception {
        Handles h = new Handles();
        URLClassLoader loader = newLoader(name);
        ClassLoader oldTccl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(loader);
        try {
            try {
                expose(loader, h, dbUuid, baseMillis, connections);
            } finally {
                loader.close();
            }
        } finally {
            Thread.currentThread().setContextClassLoader(oldTccl);
            loader = null;
        }
        return h;
    }

    /** Separate frame: every loader/class/field/proxy/connection local dies on return. */
    static void expose(URLClassLoader loader, Handles h, String dbUuid, long baseMillis,
                       Map<ClassLoader, List<java.sql.Connection>> connections) throws Exception {
        Class<?> metrics = Class.forName("io.nop.api.core.time.CoreMetrics", true, loader);
        Class<?> helper = Class.forName("DestroyProbeHelper", true, loader);
        Field fClock = metrics.getDeclaredField("s_clock");
        fClock.setAccessible(true);
        Object savedClock = fClock.get(null);

        // Clock isolation: our loader's clock must not affect another loader / parent.
        helper.getMethod("setClock", long.class).invoke(null, baseMillis);
        h.isolatedMillis = (Long) helper.getMethod("currentTimeMillis").invoke(null);
        h.clock = (WeakReference<Object>) helper.getMethod("setClock", long.class)
                .invoke(null, baseMillis);
        fClock.set(null, savedClock);
        h.clockIsolated = h.isolatedMillis == baseMillis
                && System.currentTimeMillis() != baseMillis;

        // H2 Driver SPI registration inside this loader + mem DB with UUID.
        helper.getMethod("initH2Simple", String.class).invoke(null, dbUuid);
        h.h2DriverIsolated = (Integer) helper.getMethod("countH2Drivers").invoke(null) == 1;

        // Touch a connection opened by in-loader code; destroy closes all tracked connections.
        helper.getMethod("openAndTrack", String.class, Map.class).invoke(null, dbUuid, connections);

        h.ownDriversBeforeDestroy = (Integer) helper.getMethod("ownDriverCount").invoke(null);
        h.deregistered = (Integer) helper.getMethod("deregisterOwnDriversAndCloseConnections")
                .invoke(null);
        for (java.sql.Connection c : connections.remove(loader)) {
            c.close();
            if (!c.isClosed())
                throw new AssertionError("connection not closed");
        }
        // Also clear the classloader-keyed list inserted by in-loader code.
        connections.keySet().removeIf(k -> k == loader);

        h.loader = new WeakReference<>(loader);
        h.metricsClass = new WeakReference<>(metrics);
        h.helperClass = new WeakReference<>(helper);
        h.dbUuid = dbUuid;
    }

    public static int ownDriverCount() {
        int n = 0;
        Enumeration<Driver> es = DriverManager.getDrivers();
        while (es.hasMoreElements()) {
            Driver d = es.nextElement();
            if (d.getClass().getClassLoader() != null
                    && d.getClass().getClassLoader().getParent() == ClassLoader.getPlatformClassLoader())
                n++;
        }
        return n;
    }

    static int countResidual(Handles[] hs) {
        int n = 0;
        for (Handles h : hs) {
            Class<?> helper = h.helperClass.get();
            if (helper != null) {
                try {
                    n += (Integer) helper.getMethod("ownDriverCount").invoke(null);
                } catch (Exception e) {
                    throw NopException.adapt(e);
                }
            }
        }
        return n;
    }

    static int ownDriverCount(ClassLoader cl) {
        if (cl == null)
            return 0;
        int n = 0;
        Enumeration<Driver> es = DriverManager.getDrivers();
        while (es.hasMoreElements()) {
            if (es.nextElement().getClass().getClassLoader() == cl)
                n++;
        }
        return n;
    }

    /** Explicitly null all references in a separate method frame. */
    static void clear() {
        System.gc();
    }

    static int awaitGc(WeakReference<?>[] refs) throws InterruptedException {
        long deadline = System.nanoTime() + GC_TIMEOUT_MS * 1_000_000L;
        int rounds = 0;
        boolean alive;
        do {
            System.gc();
            rounds++;
            alive = false;
            for (WeakReference<?> r : refs) {
                if (r != null && r.get() != null)
                    alive = true;
            }
            if (!alive)
                return rounds;
            if (rounds >= MAX_GC_ROUNDS)
                return rounds;
            Thread.sleep(50);
        } while (System.nanoTime() < deadline);
        return rounds;
    }

    public static void main(String[] args) throws Exception {
        Map<ClassLoader, List<java.sql.Connection>> connections = new ConcurrentHashMap<>();
        String u1 = "g1-" + java.util.UUID.randomUUID();
        String u2 = "g1-" + java.util.UUID.randomUUID();
        final Handles[] hs = new Handles[2];
        // Two independent isolated loaders run concurrently on separate threads
        // to also prove no cross-loader DriverManager/clock contamination.
        Thread t1 = new Thread(new ProbeTask(hs, 0, "g1-isolated-A", u1, 1_700_000_000_000L, connections));
        Thread t2 = new Thread(new ProbeTask(hs, 1, "g1-isolated-B", u2, 1_800_000_000_000L, connections));
        t1.start(); t2.start(); t1.join(); t2.join();
        t1 = null;
        t2 = null;
        if (hs[0] == null || hs[1] == null)
            throw new AssertionError("probe thread failed");

        int residualBeforeGc = countResidual(hs);
        boolean allIsolated = true;
        for (int i = 0; i < 2; i++) {
            Handles h = hs[i];
            boolean ok = h.clockIsolated && h.h2DriverIsolated
                    && h.ownDriversBeforeDestroy >= 1
                    && h.deregistered == h.ownDriversBeforeDestroy
                    && h.clock.get() == null;
            allIsolated &= ok;
            System.out.println("loader-" + i + ": clockIsolated=" + h.clockIsolated
                    + " clockMillis=" + h.isolatedMillis
                    + " h2DriverIsolated=" + h.h2DriverIsolated
                    + " ownDriversBeforeDestroy=" + h.ownDriversBeforeDestroy
                    + " deregistered=" + h.deregistered
                    + " clockWeakRefCleared=" + (h.clock.get() == null)
                    + " ok=" + ok);
        }
        System.out.println("DriverManager residual own-loader drivers=" + residualBeforeGc);

        WeakReference<ClassLoader>[] loaderRefs = new WeakReference[2];
        WeakReference<?>[] refs = new WeakReference<?>[6];
        for (int i = 0; i < 2; i++) {
            refs[i * 3] = loaderRefs[i] = hs[i].loader;
            refs[i * 3 + 1] = hs[i].metricsClass;
            refs[i * 3 + 2] = hs[i].helperClass;
        }
        hs[0] = null;
        hs[1] = null;
        // No references to Handles/Helper/Driver/Connection survive in this frame.
        // Verify DriverManager residual BEFORE GC while refs still hold the loaders alive.
        System.out.println("DriverManager residual while loaders reachable=" + ownDriverCount());
        int rounds = awaitGc(refs);
        int unloaded = 0;
        for (WeakReference<?> r : refs)
            if (r.get() == null)
                unloaded++;
        int residualAfterGc = ownDriverCount(loaderRefs[0].get()) + ownDriverCount(loaderRefs[1].get());
        if (residualAfterGc > 0)
            System.out.println("PINNED DRIVERS after GC=" + residualAfterGc);
        if (unloaded < refs.length) {
            for (int i = 0; i < refs.length; i++) {
                Object o = refs[i].get();
                if (o != null)
                    System.out.println("PINNED ref[" + i + "]=" + o.getClass().getName()
                            + " loader=" + (o instanceof ClassLoader ? o : ((Class<?>) o).getClassLoader()));
            }
        }
        System.out.println("gc rounds=" + rounds + " (max=" + MAX_GC_ROUNDS
                + ", timeoutMs=" + GC_TIMEOUT_MS + ") unloaded=" + unloaded + "/" + refs.length);
        System.out.println("DriverManager residual after GC=" + residualAfterGc
                + " connectionsTracked=" + connections.size());
        boolean pass = allIsolated && unloaded == refs.length && rounds <= MAX_GC_ROUNDS
                && residualBeforeGc == 0
                && residualAfterGc == 0
                && connections.isEmpty();
        System.out.println("G1_RESULT=" + (pass ? "PASS" : "FAIL"));
        if (!pass)
            System.exit(1);
    }
}
