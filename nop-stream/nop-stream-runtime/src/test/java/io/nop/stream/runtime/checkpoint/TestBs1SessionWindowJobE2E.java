/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.checkpoint;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.CompletedCheckpoint;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.functions.ProcessWindowFunction;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.common.state.backend.memory.MemoryStateBackend;
import io.nop.stream.core.common.typeinfo.TypeInformation;
import io.nop.stream.core.common.typeutils.TypeSerializer;
import io.nop.stream.core.common.typeinfo.UnknownTypeInformation;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.environment.StreamExecutionResult;
import io.nop.stream.core.operators.windowing.WindowOperator;
import io.nop.stream.core.operators.windowing.WindowOperatorBuilder;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.util.Collector;
import io.nop.stream.core.windowing.assigners.EventTimeSessionWindows;
import io.nop.stream.core.windowing.assigners.WindowAssigner;
import io.nop.stream.core.windowing.triggers.EventTimeTrigger;
import io.nop.stream.core.windowing.triggers.Trigger;
import io.nop.stream.core.windowing.windows.TimeWindow;
import io.nop.stream.core.exceptions.StreamRuntimeException;
import io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BS-1 端到端 Exit Criterion（plan 2026-12-02 Phase 2）：session window 作业级
 * checkpoint → restore → 再处理完整循环。
 *
 * <p>既有 {@code TestBs1SessionWindowCheckpointRepro} 是 operator 级快照/恢复；
 * 本测试走真实作业链路（StreamExecutionEnvironment → JobGraph →
 * GraphModelCheckpointExecutor，source → keyBy → EventTimeSessionWindows
 * session window（合并 assigner + EventTimeTrigger）→ sink）：
 * <ol>
 *   <li><b>Run 1</b>：阻塞 source 发出 key a: 1@0,2@100 与 key b: 13@0,14@100
 *       （在途 session [0,400)，wm 200 不触发），周期 checkpoint（50ms）把
 *       merging-window-set（@DataBean MergingWindowEntry）经 barrier → tracker →
 *       coordinator → LocalFileCheckpointStorage 真实落盘；测试轮询到首个完成
 *       checkpoint 后立即把存储目录快照拷贝到 restore 目录（抢在 source EOS 的
 *       MAX_WATERMARK fire + CANCEL final checkpoint 把 latest 覆盖为空之前），再
 *       放行 source 结束 Run 1。</li>
 *   <li><b>Run 2</b>：同一拓扑的新环境 {@code executeWithSavepoint}（restore 目录），
 *       restoreState 先于 open（deferred 模式）恢复在途 session；新 source 发出
 *       5@300（key a）与 15@300（key b），EOS 的 MAX_WATERMARK 触发 fire。</li>
 * </ol>
 *
 * <p>断言：restore 后在途 session 必须与新事件合并 —— key a 输出
 * {@code [1,2,5]}（合并 [0,600)），key b 输出 {@code [13,14]}；恰好 2 条 fire
 * 全部落 sink。若 BS-1 回归（恢复元素退化为 Map / 类型漂移），key a 将只 fire
 * {@code [5]}，断言失败。
 */
public class TestBs1SessionWindowJobE2E {

    private static final long GAP = 300L;
    private static final String JOB_ID = "bs1-e2e";
    private static final String PIPELINE_ID = "pipeline-0";

    /** sink 线程采集的 fire 输出（"key|window|[v1,v2,...]"）。 */
    static final List<String> SINK = new CopyOnWriteArrayList<>();

    // ==================== 作业构件 ====================

    static class RecordingPwf implements ProcessWindowFunction<Integer, String, String, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(String key, TimeWindow window, Iterable<Integer> input,
                            Context context, Collector<String> out) {
            StringBuilder values = new StringBuilder();
            for (Integer value : input) {
                if (values.length() > 0)
                    values.append(',');
                values.append(value);
            }
            String line = key + "|" + window + "|[" + values + ']';
            SINK.add(line);
            out.collect(line);
        }
    }

    static class SerStr implements TypeSerializer<String> {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean isImmutableType() {
            return true;
        }

        @Override
        public TypeSerializer<String> duplicate() {
            return this;
        }

        @Override
        public String createInstance() {
            return "";
        }

        @Override
        public String copy(String from) {
            return from;
        }

        @Override
        public String copy(String from, String reuse) {
            return from;
        }

        @Override
        public int getLength() {
            return -1;
        }
    }

    static class SerWin implements TypeSerializer<TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean isImmutableType() {
            return true;
        }

        @Override
        public TypeSerializer<TimeWindow> duplicate() {
            return this;
        }

        @Override
        public TimeWindow createInstance() {
            return new TimeWindow(0, 0);
        }

        @Override
        public TimeWindow copy(TimeWindow from) {
            return new TimeWindow(from.getStart(), from.getEnd());
        }

        @Override
        public TimeWindow copy(TimeWindow from, TimeWindow reuse) {
            return new TimeWindow(from.getStart(), from.getEnd());
        }

        @Override
        public int getLength() {
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    static WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> newWindowOperator() {
        WindowOperatorBuilder<Integer, String, TimeWindow> builder = new WindowOperatorBuilder<>();
        return builder
                .windowAssigner((WindowAssigner<? super Integer, TimeWindow>)
                        EventTimeSessionWindows.withGap(GAP))
                .trigger((Trigger<? super Integer, ? super TimeWindow>) EventTimeTrigger.create())
                .allowedLateness(0L)
                .keySelector((KeySelector<Integer, String>) v -> (v < 10 ? "a" : "b"))
                .keyClass(String.class)
                .keySerializer(new SerStr())
                .windowSerializer(new SerWin())
                .process(new RecordingPwf(), Integer.class);
    }

    /**
     * 可控 source：按 (value, ts) 序列 collectWithTimestamp，可选发 watermark；
     * blockAfterEmit=true 时发出后阻塞直到 cancel()（Run 1 保持作业 RUNNING，
     * 让周期 checkpoint 捕获在途 session）。
     */
    static class GatedSource implements SourceFunction<Integer> {
        private static final long serialVersionUID = 1L;
        private final long[][] events;
        private final long finalWatermark;
        private final boolean blockAfterEmit;
        private volatile boolean running = true;

        GatedSource(long[][] events, long finalWatermark, boolean blockAfterEmit) {
            this.events = events;
            this.finalWatermark = finalWatermark;
            this.blockAfterEmit = blockAfterEmit;
        }

        @Override
        public void run(SourceContext<Integer> ctx) throws Exception {
            for (long[] e : events) {
                if (!running)
                    return;
                ctx.collectWithTimestamp((int) e[0], e[1]);
            }
            if (finalWatermark != Long.MIN_VALUE) {
                ctx.emitWatermark(finalWatermark);
            }
            // 阻塞期保持 mailbox 排空（checkpoint trigger mail 在 collect() 点被消费）：
            // 周期发出真 late 记录（ts=-500 → window [-500,-200) maxTs=-201 ≤ wm 200 →
            // 被 WindowOperator 按 late 丢弃），既维持流水线活跃让 barrier 推进，又不
            // 污染在途 session 状态
            while (blockAfterEmit && running && !ctx.isCancelled()) {
                ctx.collectWithTimestamp(999, -500L);
                Thread.sleep(20);
            }
        }

        @Override
        public void cancel() {
            running = false;
        }
    }

    /** 装配 source → keyBy → session window → sink 的环境（每次调用新 env，单次执行）。 */
    private static StreamExecutionEnvironment buildEnv(SourceFunction<Integer> source,
                                                       CheckpointConfig config) {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        env.setParallelism(1);
        env.setStateBackend(new MemoryStateBackend());
        // F-06: declare checkpointing via the API face (sets checkpointingDeclared),
        // otherwise execute() falls through to non-checkpointed LOCAL execution
        env.enableCheckpointing(config.getCheckpointInterval());

        env.addSource(source, "bs1-src")
                .keyBy((KeySelector<Integer, String>) v -> (v < 10 ? "a" : "b"))
                .transform("bs1-session-window",
                        (TypeInformation<String>) UnknownTypeInformation.INSTANCE,
                        newWindowOperator())
                .sink((SinkFunction<String>) value -> {
                    // sink 由 RecordingPwf 直接采集，此处仅落盘证明链路闭合
                });

        CheckpointConfig envConfig = env.getCheckpointConfig();
        envConfig.setJobId(config.getJobId());
        envConfig.setPipelineId(config.getPipelineId());
        envConfig.setCheckpointEnabled(true);
        envConfig.setCheckpointInterval(config.getCheckpointInterval());
        envConfig.setStorageProperty("path", config.getStorageProperty("path"));
        envConfig.setStateBackend(new MemoryStateBackend());
        return env;
    }

    /** 递归把 from 目录树拷贝到 to（保持相对路径，快照语义）。 */
    private static void copyDirFlat(Path from, Path to) throws Exception {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                Path rel = from.relativize(f);
                Path dst = to.resolve(rel);
                if (Files.isDirectory(f)) {
                    Files.createDirectories(dst);
                } else if (Files.isRegularFile(f)) {
                    Files.createDirectories(dst.getParent());
                    Files.copy(f, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @TempDir
    Path tempDir;

    @Test
    public void sessionWindowJobCheckpointRestoreMergesAndFiresCompletely() throws Exception {
        SINK.clear();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // ---------- Run 1：发出在途 session，周期 checkpoint 真实落盘 ----------
            CheckpointConfig config1 = new CheckpointConfig();
            config1.setJobId(JOB_ID);
            config1.setPipelineId(PIPELINE_ID);
            config1.setCheckpointInterval(50L);
            config1.setStorageProperty("path", tempDir.toString());

            // key a: 1@0,2@100 → 在途 [0,400)；key b: 13@0,14@100 → 在途 [0,400)；wm 200 不触发
            GatedSource source1 = new GatedSource(
                    new long[][]{{1, 0}, {2, 100}, {13, 0}, {14, 100}}, 200L, true);

            StreamExecutionEnvironment env1 = buildEnv(source1, config1);
            CompletableFuture<StreamExecutionResult> run1 = CompletableFuture.supplyAsync(() -> {
                try {
                    return env1.execute(JOB_ID);
                } catch (Exception e) {
                    throw new StreamRuntimeException(e.getMessage(), e);
                }
            }, executor);

            try {
                // 轮询真实持久化面：首个完成 checkpoint 必须携带在途 session 的 keyed 状态。
                // pipelineId 兼容两种存储命名（env face "pipeline-0" / config verbatim "1"）
                LocalFileCheckpointStorage storage = new LocalFileCheckpointStorage(tempDir.toString());
                CompletedCheckpoint midRun = null;
                String matchedPipeline = PIPELINE_ID;
                long deadline = System.currentTimeMillis() + 60_000L;
                while (System.currentTimeMillis() < deadline) {
                    for (String pid : new String[]{PIPELINE_ID, "1"}) {
                        CompletedCheckpoint cp = storage.getLatestCheckpoint(JOB_ID, pid);
                        if (cp != null && !cp.getTaskStates().isEmpty()) {
                            midRun = cp;
                            matchedPipeline = pid;
                            break;
                        }
                    }
                    if (midRun != null || run1.isDone()) {
                        break; // 作业提前退出 → 轮询循环外统一报错
                    }
                    Thread.sleep(10);
                }
            assertNotNull(midRun,
                    "Run 1 must complete a real durable checkpoint while the in-flight sessions "
                            + "are still un-fired (job still running); run1 done=" + run1.isDone());
            final CompletedCheckpoint captured = midRun;
            assertTrue(captured.getCheckpointId() <= 1L,
                    () -> "the captured checkpoint must be the FIRST (mid-run, pre-EOS) checkpoint, "
                            + "not the CANCEL final checkpoint; got id=" + captured.getCheckpointId());

            // 抢在 EOS MAX_WATERMARK fire + final checkpoint 覆盖 latest 之前，
            // 把存储目录快照到 restore-src（phase 2 的 savepoint 来源）
            Path restoreSrc = tempDir.resolve("restore-src");
            copyDirFlat(tempDir, restoreSrc);
            assertTrue(Files.walk(restoreSrc).filter(Files::isRegularFile).findAny().isPresent(),
                    "restore-src snapshot must contain the durable checkpoint artifacts");

            // 放行 Run 1：source EOS → MAX_WATERMARK fire → CANCEL final checkpoint（覆盖 latest，
            // 但 restore-src 已固定为 mid-run 状态）
            source1.cancel();
            run1.get(60, TimeUnit.SECONDS);

            // Run 2 的断言只关心 restore 后的 fire；清掉 Run 1 EOS（MAX_WATERMARK）
            // 自身触发的 fire 输出
            SINK.clear();

            // ---------- Run 2：restore 在途 session，新事件合并后完整 fire 落 sink ----------
            CheckpointConfig config2 = new CheckpointConfig();
            config2.setJobId(JOB_ID);
            config2.setPipelineId(matchedPipeline);
            config2.setCheckpointEnabled(true);
            config2.setCheckpointInterval(600000L);
            config2.setStorageProperty("path", tempDir.toString());
            config2.setStateBackend(new MemoryStateBackend());

            GatedSource source2 = new GatedSource(
                    new long[][]{{5, 300}, {15, 300}}, Long.MIN_VALUE, false);
            StreamExecutionEnvironment env2 = buildEnv(source2, config2);

            StreamExecutionResult result2 = env2.executeWithSavepoint(restoreSrc.toString());
            assertNotNull(result2, "Run 2 (savepoint restore) must complete");

            // fire 输出完整落 sink：key a 恢复的 [0,400) 与 5@300 合并 → [0,600) fire [1,2,5]；
            // key b 恢复的 [0,400) 与 15@300 合并 → [0,600) fire [13,14,15]。恰好 2 条。
            assertEquals(2, SINK.size(),
                    () -> "exactly one merged fire per key after restore; sink=" + SINK);
            assertTrue(SINK.stream().anyMatch(l -> l.startsWith("a|") && l.contains("[1,2,5]")),
                    () -> "restored in-flight session for key a must MERGE with the post-restore "
                            + "event 5@300 and fire the full merged contents [1,2,5]; sink=" + SINK);
            assertTrue(SINK.stream().anyMatch(l -> l.startsWith("b|") && l.contains("[13,14,15]")),
                    () -> "restored in-flight session for key b must MERGE with the post-restore "
                            + "event 15@300 and fire the full merged contents [13,14,15]; sink=" + SINK);
            } catch (Exception | AssertionError e) {
                // 失败时先放行阻塞 source，避免作业线程挂死影响同 fork 的后续测试
                source1.cancel();
                throw e;
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
