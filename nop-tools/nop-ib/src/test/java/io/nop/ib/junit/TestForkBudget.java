package io.nop.ib.junit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Plan 2698 (WI-IB1) pins for {@link ForkBudgetStore}: no-history default,
 * clamp to floor/ceiling, 7-day observation window, fast-green decay of a
 * poisoned max, and the protocol-deadline budget application.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestForkBudget {

    private static final String MOD = "some-artifact";
    private static final String CLS = "com.example.SlowTest";
    private static final long FLOOR = 300_000L;
    private static final long CEILING = 1_800_000L;

    @Test
    void noHistoryYieldsUnchangedDefaultFloor(@TempDir Path repo) {
        ForkBudgetStore s = ForkBudgetStore.load(repo);
        assertEquals(FLOOR, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now()),
                "no history must be byte-identical to today's behavior (300s)");
    }

    @Test
    void observedMaxIsScaledBySafetyFactorAndClamped(@TempDir Path repo) {
        ForkBudgetStore s = ForkBudgetStore.load(repo);
        s.observe(MOD, CLS, 400_000L, now()); // 400s observed, factor 3.0 -> 1200s
        assertEquals(1_200_000L, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now()));
        s.observe(MOD, CLS, 700_000L, now()); // 700s * 3 = 2100s -> ceiling 1800s
        assertEquals(CEILING, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now()));
        s.observe(MOD, CLS, 50_000L, now());  // 50s observed -> max stays 700s
        assertEquals(CEILING, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now()),
                "maxObserved never shrinks from a single fast observation (decay is streak-gated)");
    }

    @Test
    void safetyFactorSyspropOverrides(@TempDir Path repo) {
        System.setProperty("nop.ib.forkTimeoutSafetyFactor", "2.0");
        try {
            ForkBudgetStore s = ForkBudgetStore.load(repo);
            s.observe(MOD, CLS, 400_000L, now());
            assertEquals(800_000L, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now()));
        } finally {
            System.clearProperty("nop.ib.forkTimeoutSafetyFactor");
        }
    }

    @Test
    void budgetNeverBelowPerModuleFloor(@TempDir Path repo) {
        ForkBudgetStore s = ForkBudgetStore.load(repo);
        s.observe(MOD, CLS, 10_000L, now());
        assertEquals(FLOOR, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now()),
                "a fast class still gets at least the forkTimeout floor");
    }

    @Test
    void observationsOlderThanSevenDaysAreIgnored(@TempDir Path repo) {
        ForkBudgetStore s = ForkBudgetStore.load(repo);
        long now = now();
        s.observe(MOD, CLS, 600_000L, now - ForkBudgetStore.OBSERVATION_WINDOW_MS - 1);
        assertEquals(FLOOR, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now),
                "stale (>7d) observations must be ignored, not ratcheted forever");
    }

    @Test
    void poisonedMaxDecaysAfterThreeConsecutiveFastGreens(@TempDir Path repo) {
        ForkBudgetStore s = ForkBudgetStore.load(repo);
        long now = now();
        // one pathological run poisons the max
        s.observe(MOD, CLS, 600_000L, now);
        assertEquals(CEILING, s.budgetForAt(MOD, CLS, FLOOR, CEILING, now));
        // three consecutive greens under 50% of the budget (1800s) -> halve the max
        long t = now + 1000;
        s.observe(MOD, CLS, 100_000L, t);
        assertEquals(CEILING, s.budgetForAt(MOD, CLS, FLOOR, CEILING, t + 1));
        s.observe(MOD, CLS, 100_000L, t + 2);
        s.observe(MOD, CLS, 100_000L, t + 3);
        // maxObserved 600s -> 300s; 300s * 3.0 = 900s
        assertEquals(900_000L, s.budgetForAt(MOD, CLS, FLOOR, CEILING, t + 4),
                "poisoned max must self-heal via fast-green decay");
    }

    @Test
    void budgetAppliesToProtocolDeadlineSite(@TempDir Path repo) {
        long budget = 500_000L;
        assertEquals(budget + 30_000L, JUnitWorkerPool.protocolDeadlineMs(budget),
                "the +30s protocol slack must ride on the per-class budget");
        assertEquals(JUnitWorkerPool.protocolDeadlineMs(300_000L),
                JUnitWorkerPool.protocolDeadlineMs(FLOOR),
                "no-history budget keeps today's flat deadline");
        assertEquals(300_000L + 30_000L, JUnitWorkerPool.protocolDeadlineMs(FLOOR));
    }

    @Test
    void statePersistsAcrossRestart(@TempDir Path repo) {
        ForkBudgetStore s = ForkBudgetStore.load(repo);
        s.observe(MOD, CLS, 400_000L, now());
        ForkBudgetStore reloaded = ForkBudgetStore.load(repo);
        assertEquals(1_200_000L, reloaded.budgetForAt(MOD, CLS, FLOOR, CEILING, now()),
                "budget history must survive a service restart");
    }

    private static long now() {
        return System.currentTimeMillis();
    }
}
