package io.nop.benchmark.stream;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Plan 2601 Phase 3 (PF-04) A/B：{@code WindowOperator.removeTriggerAccumulators}
 * 的旧实现（对全 accumulator map 做 O(W) {@code startsWith} 前缀扫描）与新实现
 * （pane 前缀 → stateKey 反向索引，O(条目数) 定向删除）在清理路径上的直接对比。
 *
 * <p>背景（R6 审计 PF-04）：清理发生在每窗口生命周期终点（purge / cleanup timer /
 * merge 各一次），单次成本 O(W)，W 个活窗口时代际成本 O(W²)；高基数 key 场景下
 * 拉长 watermark 推进。触发器每记录路径不经过索引（只在 accumulator 创建点维护），
 * 因此本基准不测每记录成本——它测的是旧实现的全部成本所在：单次清理。
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class TriggerAccumulatorCleanupBench {

    /** live accumulator entries across all active panes */
    @Param({"100", "1000", "10000"})
    public int w;

    /** how many entries belong to the pane being cleaned */
    public int paneEntries = 3;

    static final String SEP = "\u0000";

    Map<String, Object> accums;
    /** old implementation: no index, prefix scan */
    Map<String, List<String>> index;
    String prefix;

    @Setup
    public void setup() {
        accums = new HashMap<>();
        index = new HashMap<>();
        prefix = "trigger_key7" + SEP + "TW:0,100" + SEP;
        for (int i = 0; i < w; i++) {
            String key = "trigger_key" + i + SEP + "TW:" + (i * 100) + "," + (i * 100 + 100) + SEP + "count";
            accums.put(key, new Object());
            List<String> list = index.computeIfAbsent(
                    key.substring(0, key.lastIndexOf(SEP) + 1), p -> new ArrayList<>());
            list.add(key);
        }
        for (int i = 0; i < paneEntries; i++) {
            String key = prefix + "count" + i;
            accums.put(key, new Object());
            index.computeIfAbsent(prefix, p -> new ArrayList<>()).add(key);
        }
    }

    /** old implementation: full-map removeIf(startsWith) */
    @Benchmark
    public int cleanupPrefixScan() {
        accums.keySet().removeIf(k -> k.startsWith(prefix));
        readdPaneEntries();
        return accums.size();
    }

    /** new implementation: indexed removal (steady-state indexed path; the
     *  fail-safe fallback is exercised by unit tests, not here) */
    @Benchmark
    public int cleanupIndexed() {
        List<String> keys = index.remove(prefix);
        if (keys != null) {
            for (String k : keys) {
                accums.remove(k);
            }
        }
        readdPaneEntries();
        return accums.size();
    }

    private void readdPaneEntries() {
        List<String> list = index.computeIfAbsent(prefix, p -> new ArrayList<>());
        for (int i = 0; i < paneEntries; i++) {
            String key = prefix + "count" + i;
            accums.put(key, new Object());
            if (!list.contains(key)) {
                list.add(key);
            }
        }
    }
}
