/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.benchmark.stream;

import io.nop.stream.core.execution.InputChannel;
import io.nop.stream.core.execution.InputGate;
import io.nop.stream.core.execution.ResultPartition;
import io.nop.stream.core.streamrecord.StreamRecord;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Group;
import org.openjdk.jmh.annotations.GroupThreads;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * InputGate 多通道偏斜基准（graph-ir roadmap WI1 基准补盲）——补上
 * {@link InputGateReadLoopBench} 缺失的多通道偏斜/已结束参数档。该盲区曾导致
 * 「空/已结束通道阻塞轮转」的吞吐断崖被以「吞吐零收益」关闭（deep-analysis E8/E9）。
 *
 * <p>{@code @Param skew}参数档（{@code hot_idle_finished} 三元组）：
 * <ul>
 *   <li>{@code 1_0_0}：1 热通道，无偏斜（对照基线）</li>
 *   <li>{@code 1_1_0}：1 热通道 + 1 空闲通道（轻度偏斜）</li>
 *   <li>{@code 1_0_1}：1 热通道 + 1 已结束通道（EOS 参与轮转）</li>
 *   <li>{@code 1_7_1}：1 热通道 + 7 空闲 + 1 已结束通道（探针 8 通道偏斜场景）</li>
 * </ul>
 *
 * <p>预期：非阻塞轮转修复后，各档吞吐与 {@code 0_0} 基线同量级；若偏斜档
 * 相对基线掉超过一个数量级即为回归信号（对应回归测试
 * {@code TestInputGateSkewThroughput} 的吞吐下界断言）。
 */
@Fork(1)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@State(Scope.Group)
public class InputGateSkewReadLoopBench {

    /** "hot_idle_finished" triple: e.g. "1_7_1" = 1 hot + 7 idle + 1 finished. */
    @Param({"1_0_0", "1_1_0", "1_0_1", "1_7_1"})
    String skew;

    int hotChannels;
    int idleChannels;
    int finishedChannels;

    List<ResultPartition> hotPartitions;
    List<ResultPartition> allPartitions;
    InputGate gate;

    long cursor;

    @Setup(Level.Trial)
    public void setup() throws Exception {
        String[] parts = skew.split("_");
        hotChannels = Integer.parseInt(parts[0]);
        idleChannels = Integer.parseInt(parts[1]);
        finishedChannels = Integer.parseInt(parts[2]);

        hotPartitions = new ArrayList<>();
        List<InputChannel> channels = new ArrayList<>();
        for (int i = 0; i < hotChannels; i++) {
            ResultPartition p = new ResultPartition();
            hotPartitions.add(p);
            channels.add(new InputChannel(p));
        }
        for (int i = 0; i < idleChannels; i++) {
            ResultPartition p = new ResultPartition();
            channels.add(new InputChannel(p));
        }
        for (int i = 0; i < finishedChannels; i++) {
            ResultPartition p = new ResultPartition();
            p.close();
            channels.add(new InputChannel(p));
        }
        gate = new InputGate(channels);
        // drain EOS sentinels of finished channels so their queues are empty —
        // the state in which the pre-fix sweep blocked 50ms per poll
        for (int i = 0; i < finishedChannels; i++) {
            gate.read();
        }
        allPartitions = new ArrayList<>(hotPartitions);
    }

    @TearDown(Level.Trial)
    public void tearDown() throws Exception {
        gate.close();
        for (ResultPartition p : allPartitions) {
            p.close();
        }
    }

    @Group("skewedReadLoop")
    @GroupThreads(1)
    @Benchmark
    public void producer(Blackhole bh) {
        if (hotPartitions.isEmpty()) {
            // no hot channel in this profile: only consume EOS/idle cost
            LockSupport.parkNanos(1_000_000);
            return;
        }
        ResultPartition p = hotPartitions.get((int) (cursor % hotChannels));
        long v = ++cursor;
        try {
            p.write(new StreamRecord<>(v, v));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("producer interrupted", e);
        }
        bh.consume(v);
    }

    @Group("skewedReadLoop")
    @GroupThreads(1)
    @Benchmark
    public void consumer(Blackhole bh) {
        bh.consume(gate.read());
    }
}
