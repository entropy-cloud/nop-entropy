package io.nop.stream.core.execution;

import io.nop.stream.core.streamrecord.StreamElement;
import io.nop.stream.core.streamrecord.StreamRecord;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression guard for the multi-channel read sweep (deep-analysis E8 / graph-ir
 * roadmap WI1): the sweep must not serialize behind empty or finished channels.
 *
 * <p>Scenario: 7 saturated channels fed round-robin by one producer thread plus
 * 1 already-finished channel. Before the non-blocking sweep fix, every poll on
 * the finished (empty-queue) channel blocked the full {@code CHANNEL_POLL_TIMEOUT_MS}
 * (50ms) inside the rotation, collapsing consumption throughput by 3-4 orders of
 * magnitude (probe-measured ~136 rec/s against a saturated baseline of ~1.87M rec/s).
 *
 * <p>Gate: the consumer must keep pace with at least 50% of the produced records
 * over the measurement window (fixed sweep keeps pace at ~100%; the pre-fix sweep
 * consumes well under 15% at this rate).
 */
public class TestInputGateSkewThroughput {

    private static final int HOT_CHANNELS = 7;
    private static final int TOTAL_RECORDS = 3000;
    private static final long PRODUCER_GAP_MS = 1; // ~1000 rec/s aggregate
    private static final long WINDOW_MS = 4000;

    private List<ResultPartition> partitions;
    private InputGate gate;
    private Thread producerThread;
    private AtomicBoolean stopProducer;
    // The producer thread writes this while the test thread reads it; a plain
    // int can be read stale (and is assigned only after all sends), producing
    // the false "producer wrote nothing" failure under reactor load.
    private AtomicInteger produced;

    @BeforeEach
    public void setUp() throws Exception {
        partitions = new ArrayList<>();
        List<InputChannel> channels = new ArrayList<>();
        for (int i = 0; i < HOT_CHANNELS; i++) {
            ResultPartition p = new ResultPartition();
            partitions.add(p);
            channels.add(new InputChannel(p));
        }
        // finished channel: producer already done, sentinel consumed below
        ResultPartition finished = new ResultPartition();
        finished.close();
        channels.add(new InputChannel(finished));

        gate = new InputGate(channels);
        // drain the finished channel's EOS sentinel so its queue is empty —
        // the exact state in which the pre-fix sweep blocked 50ms per poll
        gate.read();

        stopProducer = new AtomicBoolean(false);
        produced = new AtomicInteger();
        producerThread = new Thread(this::produce, "skew-throughput-producer");
        producerThread.setDaemon(true);
        producerThread.start();
    }

    @AfterEach
    public void tearDown() throws Exception {
        stopProducer.set(true);
        if (producerThread != null) {
            producerThread.join(2000);
        }
        gate.close();
        for (ResultPartition p : partitions) {
            p.close();
        }
    }

    private void produce() {
        try {
            int sent = 0;
            while (sent < TOTAL_RECORDS && !stopProducer.get()) {
                ResultPartition p = partitions.get(sent % HOT_CHANNELS);
                p.write(new StreamRecord<>(sent, sent));
                sent++;
                produced.incrementAndGet();
                if (PRODUCER_GAP_MS > 0) {
                    Thread.sleep(PRODUCER_GAP_MS);
                }
            }
            for (ResultPartition p : partitions) {
                p.close();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    public void testSevenSaturatedOneFinishedKeepsPace() throws Exception {
        long deadline = System.currentTimeMillis() + WINDOW_MS;
        int consumed = 0;
        while (System.currentTimeMillis() < deadline) {
            Optional<StreamElement> element = gate.read();
            if (element.isPresent() && element.get().isRecord()) {
                consumed++;
                if (consumed >= TOTAL_RECORDS) {
                    break;
                }
            }
            // empty: idle-return signal or transient — keep reading until window closes
            if (gate.isAllFinished() && !element.isPresent()) {
                break;
            }
        }

        int producedCount = produced.get();
        assertTrue(producedCount > 0, "producer wrote nothing");
        // lower bound: fixed sweep consumes ~100%; pre-fix sweep ~10% at this rate
        assertTrue(consumed >= producedCount / 2,
                "multi-channel skew throughput collapsed: consumed " + consumed
                        + " of " + producedCount + " produced records within " + WINDOW_MS + "ms");
    }
}
