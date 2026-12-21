package io.nop.ib.runtime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2609 W2 pins: the IbTimeouts single source keeps every sysprop name and
 * default byte-identical to the pre-refactor inline reads, supports same-JVM
 * sysprop overrides (dynamic reads, no static-final caching), falls back to the
 * default on invalid values, and is published via {@code ServiceCore.health()}.
 */
class TestIbTimeouts {

    private static final String[] ALL_PROPS = {
            "nop.ib.jobStallTimeoutMillis", "nop.ib.maven.timeout",
            "nop.ib.mavenGateTimeoutMillis", "nop.ib.forkTimeoutSeconds",
            "nop.ib.taskTimeoutMillis", "nop.ib.refreshMavenTimeoutMinutes",
            "nop.ib.maven.batchTimeout"
    };

    @AfterEach
    void clearProps() {
        for (String p : ALL_PROPS)
            System.clearProperty(p);
        System.clearProperty("nop.ib.maxForkTimeoutSeconds");
    }

    @Test
    void defaultsMatchPreRefactorInlineValues() {
        assertEquals(Duration.ofMinutes(10), IbTimeouts.mavenDelegationTimeout());
        assertEquals(Duration.ofSeconds(300), IbTimeouts.forkTimeout());
        assertEquals(Duration.ofMillis(300_000), IbTimeouts.taskTimeout());
        assertEquals(Duration.ofMinutes(30), IbTimeouts.refreshMavenTimeout());
        assertEquals(Duration.ofMinutes(30), IbTimeouts.mavenBatchTimeout());
        assertEquals(30 * 60 * 1000L, IbTimeouts.jobStallTimeoutMillis());
        // gate default is RELATIVE: delegation + 60s slack
        assertEquals(Duration.ofMinutes(10).toMillis() + 60_000L,
                IbTimeouts.mavenGateTimeoutMillis(Duration.ofMinutes(10)));
    }

    @Test
    void syspropOverridesApplyDynamically() {
        System.setProperty("nop.ib.maven.timeout", "3");
        assertEquals(Duration.ofMinutes(3), IbTimeouts.mavenDelegationTimeout());
        System.setProperty("nop.ib.forkTimeoutSeconds", "7");
        assertEquals(Duration.ofSeconds(7), IbTimeouts.forkTimeout());
        System.setProperty("nop.ib.jobStallTimeoutMillis", "12345");
        assertEquals(12345L, IbTimeouts.jobStallTimeoutMillis());
        System.setProperty("nop.ib.mavenGateTimeoutMillis", "999");
        assertEquals(999L, IbTimeouts.mavenGateTimeoutMillis(Duration.ofMinutes(10)));
    }

    @Test
    void invalidValuesFallBackToDefaults() {
        System.setProperty("nop.ib.jobStallTimeoutMillis", "0");
        assertEquals(IbTimeouts.DEFAULT_JOB_STALL_TIMEOUT_MILLIS,
                IbTimeouts.jobStallTimeoutMillis());
        System.setProperty("nop.ib.jobStallTimeoutMillis", "-5");
        assertEquals(IbTimeouts.DEFAULT_JOB_STALL_TIMEOUT_MILLIS,
                IbTimeouts.jobStallTimeoutMillis());
        // non-numeric sysprop: Long.getLong returns null → default
        System.setProperty("nop.ib.maven.timeout", "not-a-number");
        assertEquals(Duration.ofMinutes(10), IbTimeouts.mavenDelegationTimeout());
    }

    @Test
    void nonPositiveValuesFallBackToDefaultsForEveryTimeout() {
        // 0/negative would make waitFor fire instantly and surface as a
        // misleading "timed out" — every timeout clamps to its default instead.
        String[] props = {"nop.ib.maven.timeout", "nop.ib.forkTimeoutSeconds",
                "nop.ib.taskTimeoutMillis", "nop.ib.refreshMavenTimeoutMinutes",
                "nop.ib.maven.batchTimeout"};
        Duration[] defaults = {
                Duration.ofMinutes(10), Duration.ofSeconds(300),
                Duration.ofMillis(300_000), Duration.ofMinutes(30), Duration.ofMinutes(30)};
        for (int i = 0; i < props.length; i++) {
            for (String bad : new String[]{"0", "-1"}) {
                System.setProperty(props[i], bad);
                if (props[i].equals("nop.ib.taskTimeoutMillis"))
                    assertEquals(defaults[i], IbTimeouts.taskTimeout(), props[i] + "=" + bad);
                else if (props[i].equals("nop.ib.forkTimeoutSeconds"))
                    assertEquals(defaults[i], IbTimeouts.forkTimeout(), props[i] + "=" + bad);
                else if (props[i].equals("nop.ib.maven.timeout"))
                    assertEquals(defaults[i], IbTimeouts.mavenDelegationTimeout(), props[i] + "=" + bad);
                else if (props[i].equals("nop.ib.refreshMavenTimeoutMinutes"))
                    assertEquals(defaults[i], IbTimeouts.refreshMavenTimeout(), props[i] + "=" + bad);
                else
                    assertEquals(defaults[i], IbTimeouts.mavenBatchTimeout(), props[i] + "=" + bad);
            }
            System.clearProperty(props[i]);
        }
        // gate timeout also clamps when its explicit override is non-positive
        System.setProperty("nop.ib.mavenGateTimeoutMillis", "0");
        assertEquals(Duration.ofMinutes(10).toMillis() + 60_000L,
                IbTimeouts.mavenGateTimeoutMillis(Duration.ofMinutes(10)));
        System.clearProperty("nop.ib.mavenGateTimeoutMillis");
    }

    @Test
    void toMapExposesAllTimeouts() {
        Map<String, Object> m = IbTimeouts.toMap();
        assertEquals(8, m.size());
        assertEquals(IbTimeouts.jobStallTimeoutMillis(), m.get("jobStallTimeoutMillis"));
        assertEquals(IbTimeouts.mavenDelegationTimeout().toMillis(),
                m.get("mavenDelegationTimeoutMillis"));
        assertEquals(IbTimeouts.mavenGateTimeoutMillis(IbTimeouts.mavenDelegationTimeout()),
                m.get("mavenGateTimeoutMillis"));
        assertEquals(IbTimeouts.forkTimeout().toMillis(), m.get("forkTimeoutMillis"));
        assertEquals(IbTimeouts.taskTimeout().toMillis(), m.get("taskTimeoutMillis"));
        assertEquals(IbTimeouts.refreshMavenTimeout().toMillis(),
                m.get("refreshMavenTimeoutMillis"));
        assertEquals(IbTimeouts.mavenBatchTimeout().toMillis(),
                m.get("mavenBatchTimeoutMillis"));
    }

    @Test
    void healthPublishesTimeoutsObject() throws Exception {
        java.nio.file.Path repo = java.nio.file.Files.createTempDirectory("ib-tmo");
        java.nio.file.Files.createDirectories(repo.resolve(".nop-ib"));
        io.nop.ib.service.ServiceCore core =
                new io.nop.ib.service.ServiceCore(2, (args, engine, root, out, err, budget) -> 0);
        Object timeouts = core.health().get("timeouts");
        assertNotNull(timeouts, "health must publish the timeouts object (plan 2609 W2)");
        assertEquals(8, ((Map<?, ?>) timeouts).size());
        assertTrue(((Map<?, ?>) timeouts).containsKey("forkTimeoutMillis"));
    }

    @Test
    void forkTimeoutIsClampedByMaxForkTimeoutCeiling() {
        // 单测试执行硬上限（缺省 30min）：项目把 forkTimeoutSeconds 提到上限之上
        // 也被钳回——永不无界
        System.setProperty("nop.ib.forkTimeoutSeconds", "100000");
        assertEquals(Duration.ofSeconds(IbTimeouts.maxForkTimeoutSeconds()),
                IbTimeouts.forkTimeout(), "oversized fork timeout must clamp to the ceiling");
        assertEquals(1800L, IbTimeouts.maxForkTimeoutSeconds(), "default ceiling is 30min");

        System.setProperty("nop.ib.maxForkTimeoutSeconds", "600");
        assertEquals(Duration.ofSeconds(600), IbTimeouts.forkTimeout(),
                "ceiling itself is configurable");
        System.clearProperty("nop.ib.forkTimeoutSeconds");
        assertEquals(Duration.ofSeconds(300), IbTimeouts.forkTimeout(),
                "a modest fork timeout passes unchanged");
    }

    @Test
    void healthExposesMaxForkTimeout() {
        Map<String, Object> m = IbTimeouts.toMap();
        assertNotNull(m.get("maxForkTimeoutMillis"));
        assertEquals(IbTimeouts.maxForkTimeoutSeconds() * 1000L, m.get("maxForkTimeoutMillis"));
    }
}
