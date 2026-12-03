package io.nop.ib.cli;

import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonIn;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Immutable project-level test execution configuration loaded ONCE from
 * {@code <repoRoot>/nop-ib.config.json} (DF-10 / ARCH-04 / AR-04). Replaces
 * six duplicated per-module file reads and emits explicit warnings when an
 * existing config file is malformed or has wrong field types instead of
 * silently falling back.
 */
final class TestConfig {
    static final String CONFIG_FILE = "nop-ib.config.json";
    static final int DEFAULT_WORKER_MAX_CLASSES = 20;

    final List<String> resetters;
    final int batchSize;
    final boolean useSingleFork;
    final int workerBudgetCap;
    final long forkTimeoutMs;
    final int workerMaxClasses;
    final List<String> warnings;

    TestConfig(List<String> resetters, int batchSize, boolean useSingleFork,
               int workerBudgetCap, long forkTimeoutMs, int workerMaxClasses,
               List<String> warnings) {
        this.resetters = List.copyOf(resetters);
        this.batchSize = batchSize;
        this.useSingleFork = useSingleFork;
        this.workerBudgetCap = workerBudgetCap;
        this.forkTimeoutMs = forkTimeoutMs;
        this.workerMaxClasses = workerMaxClasses;
        this.warnings = List.copyOf(warnings);
    }

    static TestConfig load(IbEngine engine, PrintWriter err) {
        return load(engine.getRepoRoot(), err);
    }

    static TestConfig load(Path repoRoot, PrintWriter err) {
        List<String> resetters = List.of();
        int batchSize = Integer.getInteger("nop.ib.rerunBatchSize", 0);
        boolean useSingleFork = false;
        int workerBudgetCap = Integer.MAX_VALUE;
        long forkTimeoutMs = Long.getLong("nop.ib.forkTimeoutSeconds", 300) * 1000L;
        int workerMaxClasses = DEFAULT_WORKER_MAX_CLASSES;
        List<String> warnings = new ArrayList<>();

        Path cfg = repoRoot.resolve(CONFIG_FILE);
        if (Files.isRegularFile(cfg)) {
            try {
                Object parsed = JsonIn.parse(Files.readString(cfg, StandardCharsets.UTF_8));
                if (!(parsed instanceof Map<?, ?> rawRoot)) {
                    warn(warnings, err, CONFIG_FILE + ": root must be a JSON object; using defaults");
                } else {
                    Object testObj = rawRoot.get("test");
                    if (testObj != null && !(testObj instanceof Map<?, ?>)) {
                        warn(warnings, err, CONFIG_FILE + ": 'test' field must be an object; using defaults");
                    } else if (testObj instanceof Map<?, ?> tm) {
                        Object rs = tm.get("resetters");
                        if (rs != null) {
                            if (rs instanceof Iterable<?> iter) {
                                List<String> list = new ArrayList<>();
                                for (Object o : iter)
                                    list.add(String.valueOf(o));
                                resetters = list;
                            } else {
                                warn(warnings, err, CONFIG_FILE + ": test.resetters must be an array");
                            }
                        }
                        Object bs = tm.get("batchSize");
                        if (bs != null) {
                            if (bs instanceof Number n)
                                batchSize = Math.max(1, n.intValue());
                            else
                                warn(warnings, err, CONFIG_FILE + ": test.batchSize must be a number");
                        }
                        Object sf = tm.get("useSingleFork");
                        if (sf != null) {
                            if (sf instanceof Boolean b)
                                useSingleFork = b;
                            else
                                warn(warnings, err, CONFIG_FILE + ": test.useSingleFork must be a boolean");
                        }
                        Object wb = tm.get("workerBudget");
                        if (wb != null) {
                            if (wb instanceof Number n)
                                workerBudgetCap = Math.max(1, n.intValue());
                            else
                                warn(warnings, err, CONFIG_FILE + ": test.workerBudget must be a number");
                        }
                        Object ft = tm.get("forkTimeoutSeconds");
                        if (ft != null) {
                            if (ft instanceof Number n)
                                forkTimeoutMs = Math.max(1L, n.longValue()) * 1000L;
                            else
                                warn(warnings, err, CONFIG_FILE + ": test.forkTimeoutSeconds must be a number");
                        }
                        Object wm = tm.get("workerMaxClasses");
                        if (wm != null) {
                            if (wm instanceof Number n)
                                workerMaxClasses = Math.max(1, n.intValue());
                            else
                                warn(warnings, err, CONFIG_FILE + ": test.workerMaxClasses must be a number");
                        }
                    }
                }
            } catch (Exception e) {
                warn(warnings, err, CONFIG_FILE + ": failed to parse (" + e + "); using defaults");
            }
        }
        return new TestConfig(resetters, batchSize, useSingleFork,
                workerBudgetCap, forkTimeoutMs, workerMaxClasses, warnings);
    }

    private static void warn(List<String> warnings, PrintWriter err, String msg) {
        warnings.add(msg);
        if (err != null)
            err.println("[nop-ib] warn: " + msg);
    }
}
