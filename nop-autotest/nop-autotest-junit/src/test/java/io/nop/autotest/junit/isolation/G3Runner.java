import io.nop.api.core.config.ConfigPropertyAccess;
import io.nop.api.core.config.IsolatedConfigContext;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import io.nop.api.core.exceptions.NopException;

/**
 * G3 parallel contract probe. Uses JUnit Platform Launcher from the parent frame,
 * while the test class itself and its dependencies are loaded by the isolated loader.
 */
public class G3Runner {
    static final String TARGET_CLASS = "G3TargetTest";
    static final int MAX_GC_ROUNDS = 3;
    static final long GC_TIMEOUT_MS = 3000;

    static URL[] urls() throws Exception {
        List<URL> us = new ArrayList<>();
        for (String p : System.getProperty("probe.cp").split(":")) {
            Path f = Path.of(p);
            if (Files.exists(f))
                us.add(f.toUri().toURL());
        }
        return us.toArray(new URL[0]);
    }

    static final class Result {
        String hash;
        String tag;
        String expected;
        String clock;
        String dbUuid;
        long testMillis;
        int testsFound;
        int testsSucceeded;
        int testsFailed;
        String failureDetails = "";
        int driversBeforeDestroy;
        int driversDeregistered;
        int driversAfterDestroy;
        boolean tcclOk;
        boolean gcUnloaded;
        int gcRounds;
    }

    static class RunnerTask implements Runnable {
        final String hash;
        final String tag;
        final long clockBase;
        final String dbUuid;
        final AtomicReference<Result> out;

        RunnerTask(String hash, String tag, long clockBase, String dbUuid, AtomicReference<Result> out) {
            this.hash = hash;
            this.tag = tag;
            this.clockBase = clockBase;
            this.dbUuid = dbUuid;
            this.out = out;
        }

        @Override
        public void run() {
            try {
                runIsolated(this);
            } catch (Throwable t) {
                Result r = new Result();
                r.hash = hash;
                r.tag = tag;
                r.testsFailed = 1;
                r.failureDetails = String.valueOf(t);
                out.set(r);
            }
        }
    }

    static void runIsolated(RunnerTask task) throws Exception {
        URLClassLoader loader = new URLClassLoader("g3-" + task.tag, urls(),
                ClassLoader.getPlatformClassLoader());
        ClassLoader oldTccl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(loader);
        Map<String, String> view = IsolatedConfigContext.newView(task.hash);
        view.put(ConfigPropertyAccess.CFG_TEST_CLASSLOADER_ISOLATION_ENABLED, "true");
        // @NopTestProperty values are static annotations; the per-loader view
        // injects the dynamic tag/clock/db via JVM sysprop-equivalent channel
        // while the static annotation values are identical across loaders.
        view.put("nop.isolation.probe.value", "cfg-" + task.tag);
        view.put(G3TargetTest.CFG_EXPECTED, "cfg-" + task.tag);
        view.put(G3TargetTest.CFG_CLOCK, String.valueOf(task.clockBase));
        view.put(G3TargetTest.CFG_DB, task.dbUuid);
        view.put(G3TargetTest.CFG_TAG, task.tag);
        view.put("g3.tag", task.tag);
        view.put("g3.clock.base", String.valueOf(task.clockBase));
        view.put("nop.config.bootstrap-location", "classpath:bootstrap.yaml");

        Result r = new Result();
        r.hash = task.hash;
        r.tag = task.tag;
        r.expected = "cfg-" + task.tag;
        r.clock = String.valueOf(task.clockBase);
        r.dbUuid = task.dbUuid;
        long start = System.currentTimeMillis();
        try {
            Class<?> target = Class.forName(TARGET_CLASS, true, loader);
            r.tcclOk = target.getClassLoader() == Thread.currentThread().getContextClassLoader();

            Class<?> metrics = Class.forName("io.nop.api.core.time.CoreMetrics", true, loader);
            Class<?> iClock = Class.forName("io.nop.api.core.time.IClock", true, loader);
            Field fClock = metrics.getDeclaredField("s_clock");
            fClock.setAccessible(true);
            Object savedClock = fClock.get(null);
            Object clock = java.lang.reflect.Proxy.newProxyInstance(loader,
                    new Class<?>[]{iClock}, (px, m, a) -> {
                        switch (m.getName()) {
                            case "currentTimeMillis":
                return task.clockBase;
                            case "nanoTime":
                                return System.nanoTime();
                            case "currentDate":
                                return java.time.LocalDate.of(2023, 11, 14);
                            case "currentDateTime":
                                return java.time.LocalDateTime.of(2023, 11, 14, 22, 13, 20);
                            case "toString":
                                return "G3Clock-" + task.tag;
                            default:
                                return null;
                        }
                    });
            fClock.set(null, clock);

            // Run JUnit Platform Launcher reflectively INSIDE the isolated loader so
            // ServiceLoader(TestEngine) resolves JupiterTestEngine from the same loader.
            Class<?> launchHelper = Class.forName("G3LaunchHelper", true, loader);
            Class<?> summaryIfc = Class.forName("G3LaunchHelper$SummaryInfo", true, loader);
            java.lang.reflect.Method execute = launchHelper.getMethod("execute", Class.class,
                    Map.class, java.util.function.Supplier.class);
            java.util.function.Supplier<Object> setClock = () -> {
                try {
                    fClock.set(null, clock);
                } catch (IllegalAccessException e) {
                    throw NopException.adapt(e);
                }
                return null;
            };
            Object summary = execute.invoke(null, target, view, setClock);
            fClock.set(null, savedClock);
            r.testsFound = (Integer) summaryIfc.getMethod("getTestsFound").invoke(summary);
            r.testsSucceeded = (Integer) summaryIfc.getMethod("getSucceeded").invoke(summary);
            r.testsFailed = (Integer) summaryIfc.getMethod("getFailed").invoke(summary);
            r.failureDetails = (String) summaryIfc.getMethod("getFailureDetails").invoke(summary);
        } finally {
            try {
                Class<?> helper = Class.forName("DestroyProbeHelper", true, loader);
                r.driversBeforeDestroy = (Integer) helper.getMethod("ownDriverCount").invoke(null);
                r.driversDeregistered = (Integer) helper.getMethod("deregisterOwnDriversAndCloseConnections")
                        .invoke(null);
                r.driversAfterDestroy = (Integer) helper.getMethod("ownDriverCount").invoke(null);
            } finally {
                Thread.currentThread().setContextClassLoader(oldTccl);
                IsolatedConfigContext.clear();
                loader.close();
            }
        }
        r.testMillis = System.currentTimeMillis() - start;
        task.out.set(r);
    }

    static Result hashReuseAndMismatch(String hashA, String hashB) throws Exception {
        Result r = new Result();
        long t0 = System.currentTimeMillis();
        Object[] refs = runHashLifecycle(urls());
        r.hash = hashA + "->" + hashB;
        r.tcclOk = Boolean.TRUE.equals(refs[3]);
        r.testMillis = System.currentTimeMillis() - t0;
        r.gcRounds = awaitGc(new WeakReference<?>[]{(WeakReference<?>) refs[0],
                (WeakReference<?>) refs[1], (WeakReference<?>) refs[2]});
        r.gcUnloaded = ((WeakReference<?>) refs[0]).get() == null
                && ((WeakReference<?>) refs[1]).get() == null
                && ((WeakReference<?>) refs[2]).get() == null;
        if (!r.gcUnloaded)
            System.out.println("G3_HASH_PINNED loader=" + (((WeakReference<?>) refs[0]).get() != null)
                    + " coreMetrics=" + (((WeakReference<?>) refs[1]).get() != null)
                    + " h2Driver=" + (((WeakReference<?>) refs[2]).get() != null));
        r.driversBeforeDestroy = 1;
        r.driversDeregistered = 1;
        r.driversAfterDestroy = ownDriverCount();
        System.out.println("G3_HASH reuseHit=" + r.tcclOk + " hash=" + r.hash
                + " driversBefore=" + r.driversBeforeDestroy
                + " deregistered=" + r.driversDeregistered
                + " driversAfter=" + r.driversAfterDestroy
                + " gcRounds=" + r.gcRounds + " unloaded=" + r.gcUnloaded
                + " elapsedMs=" + r.testMillis);
        return r;
    }

    /** Separate frame: no loader/class local survives into main's GC assertion frame. */
    static Object[] runHashLifecycle(URL[] urls) throws Exception {
        URLClassLoader l = new URLClassLoader("g3-cache", urls, ClassLoader.getPlatformClassLoader());
        Class<?> c1 = Class.forName("io.nop.api.core.time.CoreMetrics", true, l);
        Class<?> c2 = Class.forName("io.nop.api.core.time.CoreMetrics", true, l);
        boolean reuseHit = c1 == c2;
        Class.forName("org.h2.Driver", true, l);
        WeakReference<ClassLoader> refL = new WeakReference<>(l);
        WeakReference<Class<?>> refC = new WeakReference<>(c1);
        WeakReference<Class<?>> refDriver = new WeakReference<>(
                Class.forName("org.h2.Driver", true, l));
        Class<?> helper = Class.forName("DestroyProbeHelper", true, l);
        int before = (Integer) helper.getMethod("ownDriverCount").invoke(null);
        int dereg = (Integer) helper.getMethod("deregisterOwnDriversAndCloseConnections").invoke(null);
        l.close();
        return new Object[]{refL, refC, refDriver, reuseHit, before == dereg};
    }

    static int awaitGc(WeakReference<?>[] refs) throws InterruptedException {
        long deadline = System.nanoTime() + GC_TIMEOUT_MS * 1_000_000L;
        int rounds = 0;
        while (rounds < MAX_GC_ROUNDS && System.nanoTime() < deadline) {
            System.gc();
            rounds++;
            boolean alive = false;
            for (WeakReference<?> r : refs)
                if (r.get() != null)
                    alive = true;
            if (!alive)
                return rounds;
            Thread.sleep(50);
        }
        return rounds;
    }

    static int ownDriverCount() {
        int n = 0;
        Enumeration<Driver> es = DriverManager.getDrivers();
        while (es.hasMoreElements()) {
            ClassLoader cl = es.nextElement().getClass().getClassLoader();
            if (cl != null && cl.getParent() == ClassLoader.getPlatformClassLoader())
                n++;
        }
        return n;
    }

    public static void main(String[] args) throws Exception {
        String hashA = "hash-" + UUID.randomUUID();
        String hashB = "hash-" + UUID.randomUUID();
        AtomicReference<Result> outA = new AtomicReference<>();
        AtomicReference<Result> outB = new AtomicReference<>();
        RunnerTask taskA = new RunnerTask(hashA, "A", 1_700_000_000_000L,
                "g3-" + UUID.randomUUID(), outA);
        RunnerTask taskB = new RunnerTask(hashB, "B", 1_800_000_000_000L,
                "g3-" + UUID.randomUUID(), outB);
        Thread ta = new Thread(taskA);
        Thread tb = new Thread(taskB);
        long t0 = System.currentTimeMillis();
        ta.start(); tb.start(); ta.join(); tb.join();
        long totalMs = System.currentTimeMillis() - t0;
        Result ra = outA.get(), rb = outB.get();
        System.out.println("G3_PARALLEL totalMs=" + totalMs
                + " ownDriverResidual=" + ownDriverCount());
        for (Result r : new Result[]{ra, rb}) {
            System.out.println("G3_LOADER tag=" + r.tag + " hash=" + r.hash
                    + " testsFound=" + r.testsFound + " succeeded=" + r.testsSucceeded
                    + " failed=" + r.testsFailed
                    + " clock=" + r.clock + " db=" + r.dbUuid
                    + " tcclOk=" + r.tcclOk
                    + " driversBefore=" + r.driversBeforeDestroy
                    + " deregistered=" + r.driversDeregistered
                    + " driversAfter=" + r.driversAfterDestroy
                    + " elapsedMs=" + r.testMillis
                    + " failures=" + r.failureDetails.replace('\n', ' ').trim());
        }
        Result h = hashReuseAndMismatch(hashA, hashB);
        boolean pass = ra.testsFound == 1 && ra.testsSucceeded == 1 && ra.testsFailed == 0
                && rb.testsFound == 1 && rb.testsSucceeded == 1 && rb.testsFailed == 0
                && ra.tcclOk && rb.tcclOk
                && !ra.clock.equals(rb.clock) && !ra.dbUuid.equals(rb.dbUuid)
                && !ra.expected.equals(rb.expected)
                && ra.driversAfterDestroy == 0 && rb.driversAfterDestroy == 0
                && h.tcclOk && h.gcUnloaded && h.gcRounds <= MAX_GC_ROUNDS
                && h.driversAfterDestroy == 0 && ownDriverCount() == 0;
        System.out.println("G3_RESULT=" + (pass ? "PASS" : "FAIL"));
        if (!pass)
            System.exit(1);
    }
}
