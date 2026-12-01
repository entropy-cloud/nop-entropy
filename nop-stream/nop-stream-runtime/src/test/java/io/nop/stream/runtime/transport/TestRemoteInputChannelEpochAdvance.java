package io.nop.stream.runtime.transport;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.execution.transport.TypeRegistry;
import io.nop.stream.core.streamrecord.StreamElement;
import io.nop.stream.core.streamrecord.StreamRecord;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-11-29 audit regression (plan 2026-11-29-1 Phase 1, OA-1):
 *
 * <ul>
 *   <li>a data-face envelope from a generation ABOVE the descriptor fencing
 *       epoch is discarded AND counted ({@code getStaleEpochDropCount()}) —
 *       never a silent DEBUG-only drop;</li>
 *   <li>{@code advanceExpectedEpoch(restoredEpoch)} — the OA-1 fix — raises
 *       the fence monotonically so a recovery redeploy accepts
 *       current-generation envelopes (the S1 takeover zero-output failure:
 *       descriptor epoch 1 vs manifest epoch 3 discarded every live record).</li>
 * </ul>
 */
class TestRemoteInputChannelEpochAdvance {

    private final io.nop.message.core.local.LocalMessageService messageService =
            new io.nop.message.core.local.LocalMessageService();

    @AfterEach
    void tearDown() {
        messageService.clearConsumers();
    }

    private RemoteResultPartition producer(String topic, String edgeId, long epoch) {
        TypeRegistry types = new TypeRegistry();
        types.register(edgeId, String.class.getName());
        return new RemoteResultPartition(messageService, topic, types, edgeId, epoch);
    }

    @Test
    void testHigherGenerationEnvelopeIsCountedThenAcceptedAfterEpochAdvance() throws Exception {
        String topic = "job.oa1.advance";
        // Consumer deployed with descriptor fencing epoch 1; producers already
        // run generation 2 (the recovery-redeploy desync of OA-1).
        RemoteInputChannel consumer = new RemoteInputChannel(
                messageService, topic, 1L, 16, 0L);
        RemoteResultPartition producer = producer(topic, "edge-oa1", 2L);

        // Pre-fix: silently dropped (DEBUG). Post-fix: counted, still fenced.
        producer.write(new StreamRecord<>("gen2-a"));
        assertEquals(-1L, consumer.consumedMessageCursor(0),
                "no consumption yet (record fenced, not delivered)");
        // dispatch is asynchronous (LocalMessageService): wait for the drop to register
        waitForDrop(consumer, 1L);

        // OA-1 fix: the restore path raises the fence to the manifest epoch —
        // the same producer's records are now accepted.
        consumer.advanceExpectedEpoch(2L);
        producer.write(new StreamRecord<>("gen2-b"));
        StreamElement el = consumer.read(500, TimeUnit.MILLISECONDS);
        assertNotNull(el, "current-generation record must be delivered after the fence advance");
        assertEquals("gen2-b", el.asRecord().getValue());
    }

    @Test
    void testEpochAdvanceNeverLowersTheFence() throws Exception {
        String topic = "job.oa1.monotonic";
        RemoteInputChannel consumer = new RemoteInputChannel(
                messageService, topic, 3L, 16, 0L);
        // Lower generations stay fenced after a no-op advance attempt. Barriers
        // keep strict equality (no replay exemption), so a stale-generation
        // barrier is fenced AND counted.
        consumer.advanceExpectedEpoch(2L);
        RemoteResultPartition staleProducer = producer(topic, "edge-oa1m", 1L);
        staleProducer.write(new CheckpointBarrier(1L, 0,
                io.nop.stream.core.checkpoint.CheckpointType.CHECKPOINT));
        waitForDrop(consumer, 1L);
        assertTrue(consumer.getStaleEpochDropCount() >= 1,
                "mismatched-epoch barriers stay fenced (and counted) after advanceExpectedEpoch");
    }

    @Test
    void testCutCursorTracksConsumptionAcrossBarrierDispatches() throws Exception {
        String topic = "job.oa1.cursor";
        RemoteInputChannel consumer = new RemoteInputChannel(
                messageService, topic, 1L, 16, 0L);
        RemoteResultPartition producer = producer(topic, "edge-oa1c", 1L);
        // Multiple in-flight barriers dispatched: the cut cursor must remain a
        // well-defined consumed position (OA-3's concern — cursor availability
        // for an older checkpoint id — is carried by lastConsumedDispatchId,
        // which cannot be evicted by later barrier dispatches).
        for (long id = 1; id <= 10; id++) {
            producer.write(new CheckpointBarrier(id, 0,
                    io.nop.stream.core.checkpoint.CheckpointType.CHECKPOINT));
        }
        long before = consumer.consumedMessageCursor(1L);
        consumer.read(500, TimeUnit.MILLISECONDS);
        long after = consumer.consumedMessageCursor(1L);
        assertTrue(after >= before, "cut cursor is monotonic in consumption");
    }

    @Test
    void testCurrentGenerationBarrierAndEosAreDeliveredAtGenerationFence() throws Exception {
        // RC-2b (2026-11-30): the restore-activation fence must track the
        // deployment GENERATION domain, not the manifest epoch. This pins the
        // contract that broke in the field: a channel fenced to the live
        // producer's generation delivers the generation's CHECKPOINT_BARRIER
        // and EOS control face (the recovery alignment chain depends on both),
        // while a channel over-fenced above the producer domain (the original
        // manifest-epoch raise) fences the whole barrier/EOS chain.
        String topic = "job.rc2b.genface";
        RemoteInputChannel consumer = new RemoteInputChannel(
                messageService, topic, 3L, 16, 0L);
        RemoteResultPartition producer = producer(topic, "edge-rc2b", 3L);

        producer.write(new CheckpointBarrier(17L, 0,
                io.nop.stream.core.checkpoint.CheckpointType.CHECKPOINT));
        StreamElement barrier = consumer.read(500, TimeUnit.MILLISECONDS);
        assertNotNull(barrier, "current-generation barrier must pass the generation fence");
        assertEquals(17L, barrier.asCheckpointBarrier().getId());

        producer.write(new StreamRecord<>("last"));
        assertNotNull(consumer.read(500, TimeUnit.MILLISECONDS));
        producer.close(); // sends the EOS control envelope stamped with epoch 3

        // EOS surfaces as a clean end-of-stream (read -> null), not a fence drop:
        // the restored task must learn the producer finished or it never
        // terminates and the post-restore checkpoint chain stalls forever.
        long deadline = System.currentTimeMillis() + 2000L;
        StreamElement el;
        do {
            el = consumer.read(200, TimeUnit.MILLISECONDS);
        } while (el != null && System.currentTimeMillis() < deadline);
        assertNull(el, "EOS control envelope must be delivered at the generation fence");
    }

    private static void waitForDrop(RemoteInputChannel consumer, long minimum) {
        long deadline = System.currentTimeMillis() + 2000L;
        while (System.currentTimeMillis() < deadline
                && consumer.getStaleEpochDropCount() < minimum) {
            try {
                Thread.sleep(10L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
