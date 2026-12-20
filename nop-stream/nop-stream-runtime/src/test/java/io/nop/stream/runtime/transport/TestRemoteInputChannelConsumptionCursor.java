package io.nop.stream.runtime.transport;

import io.nop.api.core.message.IMessageConsumeContext;
import io.nop.api.core.message.IMessageConsumer;
import io.nop.api.core.message.IMessageService;
import io.nop.api.core.message.IMessageSubscription;
import io.nop.stream.core.execution.transport.StreamElementCodec;
import io.nop.stream.core.execution.transport.StreamMessageEnvelope;
import io.nop.stream.core.streamrecord.StreamElement;
import io.nop.stream.core.streamrecord.StreamRecord;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2648 Phase 3 / F-nop-stream-runtime-03 regression: the consumption cut
 * must be the durable id of the last row the task ACTUALLY consumed.
 *
 * <p>Pre-fix bug: {@code onDispatch} enqueued the durable id BEFORE the fence
 * check in {@code onMessage}, so a fenced (wrong-epoch) row left an orphan id
 * in {@code pendingDispatchIds}; the next consumed element then paired with
 * that smaller id and {@code lastConsumedDispatchId} lagged behind the real
 * consumption position (checkpoint cursor too low -> duplicate replay on
 * recovery). The durable ids here model the PollingJdbcMessageService row ids
 * (strictly increasing, dispatched id-first then message, in order).
 *
 * <p>queue.offer-failure adjudication (recorded per plan 2648 Phase 3): an
 * element that times out on {@code queue.offer} never enters the local queue,
 * so its staged dispatch id is retracted instead of becoming an orphan; the
 * channel additionally fails typed (ERR_STREAM_CHANNEL_OVERFLOW) so no
 * checkpoint can be taken through a failed channel. Decode-failure rows:
 * id is staged-then-added, but the channel fails typed (decodeError) so no
 * cursor is persisted through the failed channel either.
 */
class TestRemoteInputChannelConsumptionCursor {

    /**
     * Test backend that drives the channel's consumer synchronously with
     * explicit durable dispatch ids (the PollingJdbcMessageService contract:
     * onDispatch(id) then onMessage(message), in row order).
     */
    static class IdAssigningMessageService implements IMessageService {
        IMessageConsumer consumer;

        @Override
        public IMessageSubscription subscribe(String topic, IMessageConsumer listener,
                                              io.nop.api.core.message.MessageSubscribeOptions options) {
            this.consumer = listener;
            return new IMessageSubscription() {
                @Override
                public void cancel() {
                }

                @Override
                public boolean isSuspended() {
                    return false;
                }

                @Override
                public boolean isCancelled() {
                    return false;
                }

                @Override
                public void suspend() {
                }

                @Override
                public void resume() {
                }
            };
        }

        @Override
        public void send(String topic, Object message, io.nop.api.core.message.MessageSendOptions options) {
            throw new UnsupportedOperationException("producer side not used in this test");
        }

        @Override
        public java.util.concurrent.CompletionStage<Void> sendAsync(String topic, Object message,
                                                                    io.nop.api.core.message.MessageSendOptions options) {
            throw new UnsupportedOperationException("producer side not used in this test");
        }

        void deliver(String topic, Object message, long dispatchId) {
            if (consumer instanceof DispatchIdAwareMessageConsumer) {
                ((DispatchIdAwareMessageConsumer) consumer).onDispatch(topic, message, null, dispatchId);
            }
            consumer.onMessage(topic, message, null);
        }
    }

    private static StreamMessageEnvelope recordEnvelope(String value, long epochId) {
        return StreamElementCodec.encode(new StreamRecord<>(value),
                String.class.getName(), epochId);
    }

    @Test
    void testFencedRowIdDoesNotDragTheConsumptionCursor() throws Exception {
        IdAssigningMessageService messageService = new IdAssigningMessageService();
        RemoteInputChannel channel = new RemoteInputChannel(messageService, "job.p2648.cursor",
                1L, RemoteInputChannel.DEFAULT_QUEUE_CAPACITY, 0L);

        // Row 1: wrong epoch -> fenced/dropped. Pre-fix: its durable id was
        // already enqueued by onDispatch (the orphan small id).
        messageService.deliver("job.p2648.cursor", recordEnvelope("stale", 2L), 1L);
        assertEquals(1L, channel.getStaleEpochDropCount(), "row 1 is fenced");
        assertEquals(-1L, channel.consumedMessageCursor(0), "nothing consumed yet");

        // Row 2 (id 2) and row 3 (id 3): current generation -> delivered.
        messageService.deliver("job.p2648.cursor", recordEnvelope("live-a", 1L), 2L);
        messageService.deliver("job.p2648.cursor", recordEnvelope("live-b", 1L), 3L);

        StreamElement el1 = channel.read(1000, TimeUnit.MILLISECONDS);
        assertNotNull(el1, "row 2 must be delivered");
        assertEquals("live-a", el1.asRecord().getValue());
        long cursorAfterFirst = channel.consumedMessageCursor(0);
        assertEquals(2L, cursorAfterFirst,
                "cursor after consuming row 2 equals row 2's durable id "
                        + "(pre-fix it paired with the fenced row's orphan id 1)");

        StreamElement el2 = channel.read(1000, TimeUnit.MILLISECONDS);
        assertNotNull(el2, "row 3 must be delivered");
        assertEquals("live-b", el2.asRecord().getValue());
        assertEquals(3L, channel.consumedMessageCursor(0),
                "cursor must equal the durable id of the last consumed row");
    }

    @Test
    void testConsumedCursorMonotonicUnderFencedTraffic() throws Exception {
        IdAssigningMessageService messageService = new IdAssigningMessageService();
        RemoteInputChannel channel = new RemoteInputChannel(messageService, "job.p2648.cursor2",
                5L, RemoteInputChannel.DEFAULT_QUEUE_CAPACITY, 0L);

        // Interleave fenced rows (id 10, 12) with consumed rows (id 11, 13):
        // the cursor must follow only the consumed ids, monotonically.
        messageService.deliver("job.p2648.cursor2", recordEnvelope("fenced-a", 9L), 10L);
        messageService.deliver("job.p2648.cursor2", recordEnvelope("live-a", 5L), 11L);
        messageService.deliver("job.p2648.cursor2", recordEnvelope("fenced-b", 9L), 12L);
        messageService.deliver("job.p2648.cursor2", recordEnvelope("live-b", 5L), 13L);

        assertNotNull(channel.read(1000, TimeUnit.MILLISECONDS));
        assertEquals(11L, channel.consumedMessageCursor(0), "first consumed row id");
        assertNotNull(channel.read(1000, TimeUnit.MILLISECONDS));
        assertEquals(13L, channel.consumedMessageCursor(0), "second consumed row id");
        assertTrue(channel.getStaleEpochDropCount() >= 2, "both fenced rows counted");
    }
}
