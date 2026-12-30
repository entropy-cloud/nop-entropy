package io.nop.stream.cep.operator;

import io.nop.stream.cep.CepTestUtils;
import io.nop.stream.cep.Event;
import io.nop.stream.cep.functions.PatternProcessFunction;
import io.nop.stream.cep.functions.TimedOutPartialMatchHandler;
import io.nop.stream.cep.nfa.compiler.NFACompiler;
import io.nop.stream.cep.pattern.Pattern;
import io.nop.stream.cep.pattern.conditions.SimpleCondition;
import io.nop.stream.core.common.typeutils.TypeSerializer;
import io.nop.stream.core.operators.ProcessingTimeService;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.test.TestOutput;
import io.nop.stream.core.util.Collector;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit 2026-12-30 (CEP finding 1, P1): a per-state (PREVIOUS_AND_CURRENT) window
 * timer is registered at the match-START guess ({@code startTimestamp + w}), while
 * the NFA enforces the TRUE deadline ({@code previousTimestamp + w} — it moves
 * forward with every taken event). The pre-fix fire-time ledger cleanup
 * ({@code removeIf(timer <= time)}) dropped the entry at the guess fire even though
 * the enforced deadline had not arrived, and since {@code processWatermark} selects
 * due keys ONLY from the timer ledger, a quiet key never saw {@code advanceTime}
 * again: the per-state timeout never fired and the match's SharedBuffer entries +
 * partial match leaked in keyed state forever.
 *
 * <p>Repro shape (event-time): {@code begin("x") ... followedBy("a").oneOrMore(10ms)},
 * events x@0, a@7, then silence. The a:0 state's enforced deadline is 7+10=17 while
 * the registered guess fires at 10. Watermarks 5 → match start; 10 → guess fire (no
 * timeout yet — 10-7 < 10); 12 → nothing due; 17/18 → timeout MUST fire.
 */
public class TestCepPerStateWindowQuietKeyTimeout {

    private static final ProcessingTimeService MOCK_PTS = new ProcessingTimeService() {
        private long time = 1000;

        @Override
        public long getCurrentProcessingTime() {
            return time++;
        }

        @Override
        public ScheduledFuture<?> registerTimer(long timestamp, ProcessingTimeCallback target) {
            return null;
        }
    };

    private CepOperator<Event, Integer, String> createOperator(
            TestOutput<String> matchOutput, List<String> timeoutResults) throws Exception {
        // Per-state inner window (no global within): every iteration of the a-loop
        // must complete within 10ms of the PREVIOUS event, not of the match start.
        Pattern<Event, ?> pattern = Pattern.<Event>begin("x")
                .where(SimpleCondition.of(event -> event.getId() == 1))
                .followedBy("a")
                .where(SimpleCondition.of(event -> event.getId() == 2))
                .oneOrMore(Duration.ofMillis(10));

        CepOperator<Event, Integer, String> operator = new CepOperator<>(
                new EventTypeSerializer(),
                false,
                NFACompiler.compileFactory(pattern, true),
                null,
                null,
                new TimeoutOnlyFunction(timeoutResults),
                null
        );
        operator.setOutput(matchOutput);
        CepTestUtils.injectProcessingTimeService(operator, MOCK_PTS);
        operator.open();
        return operator;
    }

    @Test
    void quietKeyPerStateWindowTimeoutFiresAtEnforcedDeadline() throws Exception {
        TestOutput<String> matchOutput = new TestOutput<>();
        List<String> timeoutResults = new ArrayList<>();
        CepOperator<Event, Integer, String> operator = createOperator(matchOutput, timeoutResults);

        // x@t=0 starts the match; registered guess timer: 0 + 10 = 10.
        operator.processElement(new StreamRecord<>(new Event(1, "x"), 0));
        // a@t=7 moves the match into the windowed a:0 state — enforced deadline 7+10=17.
        operator.processElement(new StreamRecord<>(new Event(2, "a"), 7));

        // Watermark 5: drains the start bucket (match started, guess timer armed at 10).
        operator.processWatermark(new Watermark(5));
        assertTrue(timeoutResults.isEmpty(),
                "no timeout before the enforced deadline, got " + timeoutResults);

        // Watermark 10: the guess fires; 10 - 7 < 10 → no timeout YET. The pre-fix
        // ledger cleanup dropped the key here — every later watermark was invisible.
        operator.processWatermark(new Watermark(10));
        assertTrue(timeoutResults.isEmpty(),
                "no timeout at the guess fire (enforced deadline 17 not reached), got "
                        + timeoutResults);

        // Watermark 12: still before the enforced deadline.
        operator.processWatermark(new Watermark(12));
        assertTrue(timeoutResults.isEmpty(),
                "no timeout between the guess fire and the enforced deadline, got "
                        + timeoutResults);

        // Watermark 18: PAST the enforced deadline (7+10=17) — the timeout MUST fire
        // for the quiet key. Pre-fix this never happened (ledger was empty after the
        // guess fire; the deadline was never evaluated again).
        operator.processWatermark(new Watermark(18));
        assertFalse(timeoutResults.isEmpty(),
                "per-state window timeout must fire at the ENFORCED deadline for a quiet key"
                        + " (previousTimestamp + window), got " + timeoutResults);
        assertTrue(timeoutResults.stream().anyMatch(s -> s.matches("timeout:a:[1-9]\\d*")),
                "timed-out partial match must carry the pending loop state (a with ≥1 event;"
                        + " size 0 would mean the pending loop was dropped), got " + timeoutResults);

        operator.close();
    }

    private static class TimeoutOnlyFunction
            extends PatternProcessFunction<Event, String>
            implements TimedOutPartialMatchHandler<Event> {

        private final List<String> timeoutResults;

        TimeoutOnlyFunction(List<String> timeoutResults) {
            this.timeoutResults = timeoutResults;
        }

        @Override
        public void processMatch(Map<String, List<Event>> match, Context ctx, Collector<String> out) {
            // matches terminate the oneOrMore loop only via timeout in this scenario
        }

        @Override
        public void processTimedOutMatch(Map<String, List<Event>> match, Context ctx) {
            List<Event> loop = match.get("a");
            timeoutResults.add("timeout:a:" + (loop == null ? 0 : loop.size()));
        }
    }

    private static class EventTypeSerializer implements TypeSerializer<Event> {
        @Override
        public boolean isImmutableType() {
            return false;
        }

        @Override
        public TypeSerializer<Event> duplicate() {
            return this;
        }

        @Override
        public Event createInstance() {
            return new Event();
        }

        @Override
        public Event copy(Event from) {
            return new Event(from.getId(), from.getName());
        }

        @Override
        public Event copy(Event from, Event reuse) {
            return new Event(from.getId(), from.getName());
        }

        @Override
        public int getLength() {
            return -1;
        }
    }
}
