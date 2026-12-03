package io.nop.ib.cli;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * design 06 WR-D6: the affected plan scope dispatches module tasks through the
 * module slots in parallel with a shared, fair worker-token budget. Pins the
 * dispatcher contract without spawning real test JVMs (moduleRunFn seam).
 */
@org.junit.jupiter.api.Timeout(value = 30, unit = java.util.concurrent.TimeUnit.SECONDS)
class TestPlanScopeParallelDispatch {

    private AtomicInteger active;
    private AtomicInteger maxActive;
    private int stubCalls;

    @BeforeEach
    void setup() {
        active = new AtomicInteger();
        maxActive = new AtomicInteger();
        stubCalls = 0;
        TestCommand.moduleRunFn = (engine, cache, force, module, classes, runner, json, out,
                                   err, workers) -> {
            stubCalls++;
            int now = active.incrementAndGet();
            maxActive.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(120);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            TestCommand.TestRun run = new TestCommand.TestRun(
                    classes == null ? "full" : classes.get(0), classes);
            run.kind = "junit-fork";
            active.decrementAndGet();
            return run;
        };
    }

    @AfterEach
    void restore() {
        TestCommand.moduleRunFn = TestCommand.DEFAULT_MODULE_RUN_FN;
    }

    private static TestCommand.PlanTask task(int classCount, String tag) {
        return new TestCommand.PlanTask(null, List.of(tag), classCount, false);
    }

    private Map<TestCommand.PlanTask, TestCommand.TestRun> dispatch(List<TestCommand.PlanTask> tasks,
                                                                    int budget) {
        StringWriter sw = new StringWriter();
        PrintWriter out = new PrintWriter(sw, true);
        PrintWriter err = new PrintWriter(new StringWriter(), true);
        return TestCommand.dispatchPlanTasks(null, tasks, budget, null, false, "junit",
                false, out, err, tasks.size(), new AtomicInteger());
    }

    /** affected scope: 4 modules must not run serially on a wide budget. */
    @Test
    void planScopeModulesRunConcurrently() {
        List<TestCommand.PlanTask> tasks = List.of(
                task(8, "a"), task(8, "b"), task(8, "c"), task(8, "d"));
        Map<TestCommand.PlanTask, TestCommand.TestRun> results = dispatch(tasks, 8);
        assertEquals(4, results.size(), "one result per dispatched task");
        assertEquals(4, stubCalls, "every task executed exactly once");
        assertTrue(maxActive.get() >= 2,
                "plan scope must dispatch modules concurrently, maxActive=" + maxActive.get());
        for (TestCommand.PlanTask t : tasks)
            assertNotNull(results.get(t));
    }

    /** worker-token budget caps aggregate module concurrency. */
    @Test
    void workerBudgetCapsAggregateConcurrency() {
        List<TestCommand.PlanTask> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++)
            tasks.add(task(4, "t" + i));
        Map<TestCommand.PlanTask, TestCommand.TestRun> results = dispatch(tasks, 2);
        assertEquals(4, results.size());
        // budget 2 across 4 tasks: fair share = max(1, 2/4) = 1 token each
        assertTrue(maxActive.get() <= 2,
                "token budget must cap concurrent modules, maxActive=" + maxActive.get());
    }

    /** LPT submission: the longest module is ordered first to shorten the tail. */
    @Test
    void longestModuleIsOrderedFirst() {
        List<TestCommand.PlanTask> tasks = List.of(
                task(1, "small"), task(10, "large"), task(5, "medium"), task(5, "medium2"));
        List<TestCommand.PlanTask> order = TestCommand.sortedForDispatch(tasks);
        assertEquals(List.of("large", "medium", "medium2", "small"),
                order.stream().map(t -> t.classes.get(0)).toList(),
                "dispatch order must be longest-processing-time first, ties stable");
    }

    /** already-executed (skipped / batched) entries are never re-dispatched. */
    @Test
    void completedTasksAreNotRedispatched() {
        TestCommand.TestRun skipped = TestCommand.TestRun.skipped("s", "skipTests=true");
        List<TestCommand.PlanTask> tasks = List.of(
                TestCommand.PlanTask.done(skipped), task(4, "a"));
        Map<TestCommand.PlanTask, TestCommand.TestRun> results = dispatch(tasks, 8);
        assertEquals(1, stubCalls, "only the pending task may execute");
        assertEquals(1, results.size());
        assertTrue(results.values().iterator().next().module.equals("a"));
    }
}
