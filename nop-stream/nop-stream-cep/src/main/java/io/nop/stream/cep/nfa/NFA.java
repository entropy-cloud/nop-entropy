/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.nop.stream.cep.nfa;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.Stack;

import io.nop.api.core.util.Guard;
import io.nop.commons.tuple.Tuple2;
import io.nop.commons.util.CollectionHelper;

import io.nop.stream.cep.nfa.aftermatch.AfterMatchSkipStrategy;
import io.nop.stream.cep.nfa.compiler.NFACompiler;
import io.nop.stream.cep.nfa.sharedbuffer.EventId;
import io.nop.stream.cep.nfa.sharedbuffer.NodeId;
import io.nop.stream.cep.nfa.sharedbuffer.SharedBuffer;
import io.nop.stream.cep.nfa.sharedbuffer.SharedBufferAccessor;
import io.nop.stream.cep.operator.CepOperator;
import io.nop.stream.cep.pattern.conditions.IterativeCondition;
import io.nop.stream.cep.pattern.Pattern;
import io.nop.stream.cep.time.TimeContext;
import io.nop.stream.core.common.functions.RuntimeContext;
import io.nop.stream.core.configuration.Configuration;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.cep.NopCepErrors;
import static io.nop.stream.cep.NopCepErrors.ARG_STATE_NAME;
import static io.nop.stream.cep.NopCepErrors.ERR_CEP_NFA_FINAL_STATE_CHECK_FAILED;
import static io.nop.stream.cep.NopCepErrors.ERR_CEP_NFA_FILTER_EXECUTION_FAILED;
import static io.nop.stream.cep.NopCepErrors.ERR_CEP_NFA_START_STATE_CHECK_FAILED;
import static io.nop.stream.cep.NopCepErrors.ERR_CEP_NFA_STOP_STATE_CHECK_FAILED;
import io.nop.stream.core.util.FunctionUtils;

/**
 * Non-deterministic finite automaton implementation.
 *
 * <p>The {@link CepOperator CEP operator} keeps one NFA per key, for
 * keyed input streams, and a single global NFA for non-keyed ones. When an event gets processed, it
 * updates the NFA's internal state machine.
 *
 * <p>An event that belongs to a partially matched sequence is kept in an internal {@link
 * SharedBuffer buffer}, which is a memory-optimized data-structure exactly for this purpose. Events
 * in the buffer are removed when all the matched sequences that contain them are:
 *
 * <ol>
 *   <li>emitted (success)
 *   <li>discarded (patterns containing NOT)
 *   <li>timed-out (windowed patterns)
 * </ol>
 *
 * <p>The implementation is strongly based on the paper "Efficient Pattern Matching over Event
 * Streams".
 *
 * @param <T> Type of the processed events
 * @see <a href="https://people.cs.umass.edu/~yanlei/publications/sase-sigmod08.pdf">
 * https://people.cs.umass.edu/~yanlei/publications/sase-sigmod08.pdf</a>
 */
public class NFA<T> {

    /**
     * A set of all the valid NFA states, as returned by the {@link NFACompiler NFACompiler}. These
     * are directly derived from the user-specified pattern.
     */
    private final Map<String, State<T>> states;

    /**
     * The lengths of a windowed pattern, as specified using the {@link
     * Pattern#within(Time, WithinType)} Pattern.within(Time,
     * WithinType)} method with {@code WithinType.PREVIOUS_AND_CURRENT}.
     */
    private final Map<String, Long> windowTimes;

    /**
     * The length of a windowed pattern, as specified using the {@link
     * Pattern#within(Time) Pattern.within(Time)} method.
     */
    private final long windowTime;

    /**
     * A flag indicating if we want timed-out patterns (in case of windowed patterns) to be emitted
     * ({@code true}), or silently discarded ({@code false}).
     */
    private final boolean handleTimeout;

    public NFA(
            final Collection<State<T>> validStates,
            final Map<String, Long> windowTimes,
            final long windowTime,
            final boolean handleTimeout) {
        this.windowTime = windowTime;
        this.handleTimeout = handleTimeout;
        this.states = loadStates(validStates);
        this.windowTimes = windowTimes;
    }

    private Map<String, State<T>> loadStates(final Collection<State<T>> validStates) {
        Map<String, State<T>> tmp = CollectionHelper.newHashMap(4);
        for (State<T> state : validStates) {
            tmp.put(state.getName(), state);
        }
        return Collections.unmodifiableMap(tmp);
    }

    public long getWindowTime() {
        return windowTime;
    }

    public Map<String, Long> getWindowTimes() {
        return Collections.unmodifiableMap(windowTimes);
    }

    public Collection<State<T>> getStates() {
        return states.values();
    }

    public NFAState createInitialNFAState() {
        Queue<ComputationState> startingStates = new LinkedList<>();
        for (State<T> state : states.values()) {
            if (state.isStart()) {
                startingStates.add(ComputationState.createStartState(state.getName()));
            }
        }
        return new NFAState(startingStates);
    }

    private State<T> getState(ComputationState state) {
        return states.get(state.getCurrentStateName());
    }

    private boolean isStartState(ComputationState state) {
        State<T> stateObject = getState(state);
        if (stateObject == null) {
            throw new StreamException(ERR_CEP_NFA_START_STATE_CHECK_FAILED)
                    .param(ARG_STATE_NAME, state.getCurrentStateName());
        }

        return stateObject.isStart();
    }

    private boolean isStopState(ComputationState state) {
        State<T> stateObject = getState(state);
        if (stateObject == null) {
            throw new StreamException(ERR_CEP_NFA_STOP_STATE_CHECK_FAILED)
                    .param(ARG_STATE_NAME, state.getCurrentStateName());
        }

        return stateObject.isStop();
    }

    private boolean isFinalState(ComputationState state) {
        State<T> stateObject = getState(state);
        if (stateObject == null) {
            throw new StreamException(ERR_CEP_NFA_FINAL_STATE_CHECK_FAILED)
                    .param(ARG_STATE_NAME, state.getCurrentStateName());
        }

        return stateObject.isFinal();
    }

    /**
     * Initialization method for the NFA. It is called before any element is passed and thus
     * suitable for one time setup work.
     *
     * @param cepRuntimeContext runtime context of the enclosing operator
     * @param conf              The configuration containing the parameters attached to the contract.
     */
    public void open(RuntimeContext cepRuntimeContext, Configuration conf) {
        for (State<T> state : getStates()) {
            for (StateTransition<T> transition : state.getStateTransitions()) {
                IterativeCondition<T> condition = transition.getCondition();
                FunctionUtils.setFunctionRuntimeContext(condition, cepRuntimeContext);
                FunctionUtils.openFunction(condition, conf);
            }
        }
    }

    /**
     * Tear-down method for the NFA.
     */
    public void close() {
        for (State<T> state : getStates()) {
            for (StateTransition<T> transition : state.getStateTransitions()) {
                IterativeCondition<T> condition = transition.getCondition();
                FunctionUtils.closeFunction(condition);
            }
        }
    }

    /**
     * Processes the next input event. If some of the computations reach a final state then the
     * resulting event sequences are returned. If computations time out and timeout handling is
     * activated, then the timed out event patterns are returned.
     *
     * <p>If computations reach a stop state, the path forward is discarded and currently
     * constructed path is returned with the element that resulted in the stop state.
     *
     * @param sharedBufferAccessor   the accessor to SharedBuffer object that we need to work upon
     *                               while processing
     * @param nfaState               The NFAState object that we need to affect while processing
     * @param event                  The current event to be processed (must not be null; pruning
     *                               of timed-out partial matches is driven by {@link #advanceTime})
     * @param timestamp              The timestamp of the current event
     * @param afterMatchSkipStrategy The skip strategy to use after per match
     * @param timerService           gives access to processing time and time characteristic, needed for
     *                               condition evaluation
     * @return Tuple of the collection of matched patterns (e.g. the result of computations which
     * have reached a final state) and the collection of timed out patterns (if timeout handling
     * is activated)
     * @throws Exception Thrown if the system cannot access the state.
     */
    public Collection<Map<String, List<T>>> process(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final NFAState nfaState,
            final T event,
            final long timestamp,
            final AfterMatchSkipStrategy afterMatchSkipStrategy,
            final TimeContext timerService) {
        try (EventWrapper eventWrapper = new EventWrapper(event, timestamp, sharedBufferAccessor)) {
            return doProcess(
                    sharedBufferAccessor,
                    nfaState,
                    eventWrapper,
                    afterMatchSkipStrategy,
                    timerService);
        }
    }

    /**
     * Prunes states assuming there will be no events with timestamp <b>lower</b> than the given
     * one. It clears the sharedBuffer and also emits all timed out partial matches.
     *
     * @param sharedBufferAccessor the accessor to SharedBuffer object that we need to work upon
     *                             while processing
     * @param nfaState             The NFAState object that we need to affect while processing
     * @param timestamp            timestamp that indicates that there will be no more events with lower
     *                             timestamp
     * @return all pending matches and timed outed partial matches
     * @throws Exception Thrown if the system cannot access the state.
     */
    public Tuple2<Collection<Map<String, List<T>>>, Collection<Tuple2<Map<String, List<T>>, Long>>>
    advanceTime(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final NFAState nfaState,
            final long timestamp,
            final AfterMatchSkipStrategy afterMatchSkipStrategy) {

        final List<Map<String, List<T>>> result = new ArrayList<>();
        final Collection<Tuple2<Map<String, List<T>>, Long>> timeoutResult = new ArrayList<>();
        final PriorityQueue<ComputationState> potentialMatches =
                new PriorityQueue<>(NFAState.COMPUTATION_STATE_COMPARATOR);

        final PriorityQueue<ComputationState> newPartialMatches =
                timeoutPartialMatches(sharedBufferAccessor, nfaState, timestamp, timeoutResult, potentialMatches);

        advanceComputationStates(
                sharedBufferAccessor,
                nfaState,
                timestamp,
                afterMatchSkipStrategy,
                potentialMatches,
                newPartialMatches,
                result);

        return Tuple2.of(result, timeoutResult);
    }

    /**
     * Scans the current partial matches and splits them into timed-out and still active
     * states. Timed-out states have their shared buffer entries released (pending states
     * indirectly, via the pruning performed by
     * {@link #processMatchesAccordingToSkipStrategy}; all others directly here) and,
     * when timeout handling is enabled, their materialized patterns are appended to
     * {@code timeoutResult}. Still active states are collected into the returned queue.
     */
    private PriorityQueue<ComputationState> timeoutPartialMatches(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final NFAState nfaState,
            final long timestamp,
            final Collection<Tuple2<Map<String, List<T>>, Long>> timeoutResult,
            final PriorityQueue<ComputationState> potentialMatches) {

        final PriorityQueue<ComputationState> newPartialMatches =
                new PriorityQueue<>(NFAState.COMPUTATION_STATE_COMPARATOR);

        for (ComputationState computationState : nfaState.getPartialMatches()) {
            String currentStateName = computationState.getCurrentStateName();
            Long stateWindowTime = windowTimeForState(windowTimes, currentStateName);
            boolean isTimeoutForPreviousEvent =
                    stateWindowTime != null
                            && isStateTimedOut(
                            computationState,
                            timestamp,
                            computationState.getPreviousTimestamp(),
                            stateWindowTime);
            boolean isTimeoutForFirstEvent =
                    isStateTimedOut(
                            computationState,
                            timestamp,
                            computationState.getStartTimestamp(),
                            windowTime);
            if (isTimeoutForPreviousEvent || isTimeoutForFirstEvent) {
                nfaState.setStateChanged();

                if (getState(computationState).isPending()) {
                    // Pending states' SharedBuffer entries are released via the
                    // processMatchesAccordingToSkipStrategy → prune() → releaseNode() path.
                    // prune() is called in processMatchesAccordingToSkipStrategy (lines 457, 459)
                    // for each pruned computation state, which calls sharedBufferAccessor.releaseNode().
                    // Therefore the continue here is safe — no memory leak occurs because the
                    // SharedBuffer entries will be released when potentialMatches are processed below.
                    potentialMatches.add(computationState);
                    continue;
                }

                if (handleTimeout) {
                    // extract the timed out event pattern
                    Map<String, List<T>> timedOutPattern =
                            sharedBufferAccessor.materializeMatch(
                                    extractCurrentMatches(sharedBufferAccessor, computationState));
                    timeoutResult.add(
                            Tuple2.of(
                                    timedOutPattern,
                                    isTimeoutForPreviousEvent
                                            ? computationState.getPreviousTimestamp()
                                            + stateWindowTime
                                            : computationState.getStartTimestamp() + windowTime));
                }

                // release timeout states
                sharedBufferAccessor.releaseNode(
                        computationState.getPreviousBufferEntry(), computationState.getVersion());
            } else {
                newPartialMatches.add(computationState);
            }
        }

        return newPartialMatches;
    }

    /**
     * Advances the states that survived the timeout scan: emits and prunes completed
     * matches according to the skip strategy, commits the surviving partial matches as
     * the NFA state's new partial matches, and advances the shared buffer's notion of
     * time.
     */
    private void advanceComputationStates(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final NFAState nfaState,
            final long timestamp,
            final AfterMatchSkipStrategy afterMatchSkipStrategy,
            final PriorityQueue<ComputationState> potentialMatches,
            final PriorityQueue<ComputationState> newPartialMatches,
            final List<Map<String, List<T>>> result) {

        // If a timeout partial match "frees" some completed matches
        // Or if completed not-followed-by matches need pruning
        processMatchesAccordingToSkipStrategy(
                sharedBufferAccessor,
                nfaState,
                afterMatchSkipStrategy,
                potentialMatches,
                newPartialMatches,
                result);

        nfaState.setNewPartialMatches(newPartialMatches);

        sharedBufferAccessor.advanceTime(timestamp);
    }

    /**
     * Audit 2026-12-30 (CEP finding 1, deep face): resolves the per-state
     * (PREVIOUS_AND_CURRENT) window time for a LIVE computation state name.
     *
     * <p>The compiler registers windowTimes only for the state names whose unique
     * internal name happens to carry the {@code ":"} delimiter (createState's
     * {@code times.getWindowSize()} branch is gated on
     * {@code name.contains(STATE_NAME_DELIM)} — a naming-order artifact). For a
     * {@code oneOrMore(Duration)} pattern the FIRST-created state keeps the bare
     * pattern name ("a") and the later one gets "a:1" — so a match that has taken
     * its first loop element sits in the bare-named looping state whose window was
     * never registered, and the exact-name lookup used to miss it: the per-iteration
     * deadline was never enforced (missed timeout + SharedBuffer/partial-match leak
     * for quiet keys). All members of one pattern's name family carry the SAME
     * window declaration, so resolving by the family (name before the first
     * delimiter) is value-unambiguous. Public static: the operator-side timer
     * ledger re-arm uses the same resolution.
     */
    public static Long windowTimeForState(Map<String, Long> windowTimes, String stateName) {
        if (windowTimes == null || stateName == null) {
            return null;
        }
        Long exact = windowTimes.get(stateName);
        if (exact != null) {
            return exact;
        }
        String family = familyOf(stateName);
        for (Map.Entry<String, Long> entry : windowTimes.entrySet()) {
            if (familyOf(entry.getKey()).equals(family)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String familyOf(String stateName) {
        int delim = stateName.indexOf(':');
        return delim >= 0 ? stateName.substring(0, delim) : stateName;
    }

    private boolean isStateTimedOut(
            final ComputationState state,
            final long timestamp,
            final long startTimestamp,
            final long windowTime) {
        return !isStartState(state) && windowTime > 0L && timestamp - startTimestamp >= windowTime;
    }

    private Collection<Map<String, List<T>>> doProcess(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final NFAState nfaState,
            final EventWrapper event,
            final AfterMatchSkipStrategy afterMatchSkipStrategy,
            final TimeContext timerService) {

        final PriorityQueue<ComputationState> newPartialMatches =
                new PriorityQueue<>(NFAState.COMPUTATION_STATE_COMPARATOR);
        PriorityQueue<ComputationState> potentialMatches =
                new PriorityQueue<>(NFAState.COMPUTATION_STATE_COMPARATOR);

        // iterate over all current computations
        for (ComputationState computationState : nfaState.getPartialMatches()) {
            final Collection<ComputationState> newComputationStates =
                    computeNextStates(sharedBufferAccessor, computationState, event, timerService);

            if (newComputationStates.size() != 1) {
                nfaState.setStateChanged();
            } else if (!newComputationStates.iterator().next().equals(computationState)) {
                nfaState.setStateChanged();
            }

            // delay adding new computation states in case a stop state is reached and we discard
            // the path.
            final Collection<ComputationState> statesToRetain = new ArrayList<>();
            // if stop state reached in this path
            boolean shouldDiscardPath = false;
            for (final ComputationState newComputationState : newComputationStates) {

                if (isStartState(computationState) && newComputationState.getStartTimestamp() >= 0) {
                    nfaState.setNewStartPartialMatch();
                }

                if (isFinalState(newComputationState)) {
                    potentialMatches.add(newComputationState);
                } else if (isStopState(newComputationState)) {
                    // reached stop state. release entry for the stop state
                    shouldDiscardPath = true;
                    sharedBufferAccessor.releaseNode(
                            newComputationState.getPreviousBufferEntry(),
                            newComputationState.getVersion());
                } else {
                    // add new computation state; it will be processed once the next event arrives
                    statesToRetain.add(newComputationState);
                }
            }

            if (shouldDiscardPath) {
                // a stop state was reached in this branch. release entry for the branch which results in removing
                // previous event from
                // the buffer
                for (final ComputationState state : statesToRetain) {
                    // Null guard mirrors the release in computeNextStates: the re-added start
                    // state carries a null previousBufferEntry, and releaseNode(null, ...) would
                    // crash (Guava cache rejects null keys). Today the Pattern API rejects the
                    // pattern shapes that could pair a stop state with the re-added start state
                    // in one batch (notNext/notFollowedBy after optional, optional NOT), but the
                    // NFA itself must stay defensive: it is public and hand-built state graphs
                    // are not validated by the compiler.
                    if (state.getPreviousBufferEntry() != null) {
                        sharedBufferAccessor.releaseNode(
                                state.getPreviousBufferEntry(), state.getVersion());
                    }
                }
            } else {
                newPartialMatches.addAll(statesToRetain);
            }
        }

        if (!potentialMatches.isEmpty()) {
            nfaState.setStateChanged();
        }

        List<Map<String, List<T>>> result = new ArrayList<>();
        processMatchesAccordingToSkipStrategy(
                sharedBufferAccessor,
                nfaState,
                afterMatchSkipStrategy,
                potentialMatches,
                newPartialMatches,
                result);

        nfaState.setNewPartialMatches(newPartialMatches);

        return result;
    }

    private void processMatchesAccordingToSkipStrategy(
            SharedBufferAccessor<T> sharedBufferAccessor,
            NFAState nfaState,
            AfterMatchSkipStrategy afterMatchSkipStrategy,
            PriorityQueue<ComputationState> potentialMatches,
            PriorityQueue<ComputationState> partialMatches,
            List<Map<String, List<T>>> result) {

        nfaState.getCompletedMatches().addAll(potentialMatches);

        ComputationState earliestMatch;
        while ((earliestMatch = nfaState.getCompletedMatches().peek()) != null) {

            // Care for ordering when it's not NO_SKIP
            if (afterMatchSkipStrategy.isSkipStrategy()) {
                ComputationState earliestPartialMatch = partialMatches.peek();
                if (earliestPartialMatch != null
                        && !isEarlier(earliestMatch, earliestPartialMatch)) {
                    break;
                }
            }

            nfaState.setStateChanged();
            nfaState.getCompletedMatches().poll();
            List<Map<String, List<EventId>>> matchedResult =
                    sharedBufferAccessor.extractPatterns(
                            earliestMatch.getPreviousBufferEntry(), earliestMatch.getVersion());

            if (matchedResult.isEmpty()) {
                sharedBufferAccessor.releaseNode(
                        earliestMatch.getPreviousBufferEntry(), earliestMatch.getVersion());
                continue;
            }

            afterMatchSkipStrategy.prune(partialMatches, matchedResult, sharedBufferAccessor);

            afterMatchSkipStrategy.prune(
                    nfaState.getCompletedMatches(), matchedResult, sharedBufferAccessor);

            result.add(sharedBufferAccessor.materializeMatch(matchedResult.get(0)));
            sharedBufferAccessor.releaseNode(
                    earliestMatch.getPreviousBufferEntry(), earliestMatch.getVersion());
        }
    }

    private boolean isEarlier(
            ComputationState earliestMatch, ComputationState earliestPartialMatch) {
        return NFAState.COMPUTATION_STATE_COMPARATOR.compare(earliestMatch, earliestPartialMatch)
                <= 0;
    }

    private static <T> boolean isEquivalentState(final State<T> s1, final State<T> s2) {
        return s1.getName().equals(s2.getName());
    }

    /**
     * Class for storing resolved transitions. It counts at insert time the number of branching
     * transitions both for IGNORE and TAKE actions.
     */
    private static class OutgoingEdges<T> {
        private List<StateTransition<T>> edges = new ArrayList<>();

        private final State<T> currentState;

        private int totalTakeBranches = 0;
        private int totalIgnoreBranches = 0;

        OutgoingEdges(final State<T> currentState) {
            this.currentState = currentState;
        }

        void add(StateTransition<T> edge) {

            if (!isSelfIgnore(edge)) {
                if (edge.getAction() == StateTransitionAction.IGNORE) {
                    totalIgnoreBranches++;
                } else if (edge.getAction() == StateTransitionAction.TAKE) {
                    totalTakeBranches++;
                }
            }

            edges.add(edge);
        }

        int getTotalIgnoreBranches() {
            return totalIgnoreBranches;
        }

        int getTotalTakeBranches() {
            return totalTakeBranches;
        }

        List<StateTransition<T>> getEdges() {
            return edges;
        }

        private boolean isSelfIgnore(final StateTransition<T> edge) {
            return isEquivalentState(edge.getTargetState(), currentState)
                    && edge.getAction() == StateTransitionAction.IGNORE;
        }
    }

    /**
     * Helper class that ensures event is registered only once throughout the life of this object
     * and released on close of this object. This allows to wrap whole processing of the event with
     * try-with-resources block.
     */
    private class EventWrapper implements AutoCloseable {

        private final T event;

        private long timestamp;

        private final SharedBufferAccessor<T> sharedBufferAccessor;

        private EventId eventId;

        EventWrapper(T event, long timestamp, SharedBufferAccessor<T> sharedBufferAccessor) {
            this.event = event;
            this.timestamp = timestamp;
            this.sharedBufferAccessor = sharedBufferAccessor;
        }

        EventId getEventId()  {
            if (eventId == null) {
                this.eventId = sharedBufferAccessor.registerEvent(event, timestamp);
            }

            return eventId;
        }

        T getEvent() {
            return event;
        }

        public long getTimestamp() {
            return timestamp;
        }

        @Override
        public void close() {
            if (eventId != null) {
                sharedBufferAccessor.releaseEvent(eventId);
            }
        }
    }

    /**
     * Computes the next computation states based on the given computation state, the current event,
     * its timestamp and the internal state machine. The algorithm is:
     *
     * <ol>
     *   <li>Decide on valid transitions and number of branching paths. See {@link OutgoingEdges}
     *   <li>Perform transitions:
     *       <ol>
     *         <li>IGNORE (links in {@link SharedBuffer} will still point to the previous event)
     *             <ul>
     *               <li>do not perform for Start State - special case
     *               <li>if stays in the same state increase the current stage for future use with
     *                   number of outgoing edges
     *               <li>if after PROCEED increase current stage and add new stage (as we change the
     *                   state)
     *               <li>lock the entry in {@link SharedBuffer} as it is needed in the created
     *                   branch
     *             </ul>
     *         <li>TAKE (links in {@link SharedBuffer} will point to the current event)
     *             <ul>
     *               <li>add entry to the shared buffer with version of the current computation
     *                   state
     *               <li>add stage and then increase with number of takes for the future computation
     *                   states
     *               <li>peek to the next state if it has PROCEED path to a Final State, if true
     *                   create Final ComputationState to emit results
     *             </ul>
     *       </ol>
     *   <li>Handle the Start State, as it always have to remain
     *   <li>Release the corresponding entries in {@link SharedBuffer}.
     * </ol>
     *
     * <p><b>DeweyNumber versioning invariant (current behavior):</b> the computation
     * states forked from one source state must receive distinct Dewey versions,
     * decreasing in visit order, so that {@link SharedBuffer} can discriminate between
     * parallel branches. Three counters, initialized from the {@link OutgoingEdges}
     * branch counts, track the remaining version budget and are decremented as edges
     * are visited:
     * <ul>
     *   <li>{@code takeBranchesToVisit} starts at {@code max(0, totalTakeBranches - 1)}.
     *       When a TAKE edge is visited, the counter still equals the number of TAKE
     *       siblings that follow it, so {@code version.increase(takeBranchesToVisit)}
     *       reserves exactly one version slot per remaining sibling; the counter is
     *       decremented afterwards. Because {@code K} sibling branches occupy {@code K}
     *       contiguous slots, the largest single increase is {@code K - 1} — hence the
     *       {@code totalTakeBranches - 1} start. The computation state created by a TAKE
     *       does not run on {@code currentVersion} itself but on
     *       {@code new DeweyNumber(currentVersion).addStage()}: TAKE moves the match to
     *       the target state, which opens a new stage.</li>
     *   <li>{@code ignoreBranchesToVisit} starts at {@code totalIgnoreBranches} and is
     *       decremented once per visited non-self IGNORE edge (an IGNORE reached through
     *       PROCEED). Its version is
     *       {@code version.increase(totalTakeToSkip + ignoreBranchesToVisit).addStage()}:
     *       the constant {@code totalTakeToSkip} (= {@code max(0, totalTakeBranches - 1)})
     *       reserves the version space consumed by the TAKE branches at the same level,
     *       the decreasing {@code ignoreBranchesToVisit} orders the IGNORE siblings among
     *       themselves, and {@code addStage()} marks the state change caused by
     *       PROCEED.</li>
     *   <li>IGNORE edges that stay in the same state (self-loop or singleton) and the
     *       re-added start state never add a stage: they widen the current one by
     *       {@code calculateIncreasingSelfState(totalIgnoreBranches, totalTakeBranches)}
     *       (= {@code ignoreBranches + max(1, takeBranches)}, or 0 when both counts are
     *       0), which reserves room for every branching edge forked below without
     *       opening a new stage.</li>
     * </ul>
     *
     * @param sharedBufferAccessor The accessor to shared buffer that we need to change
     * @param computationState     Current computation state
     * @param event                Current event which is processed
     * @param timerService         timer service which provides access to time related features
     * @return Collection of computation states which result from the current one
     * @throws Exception Thrown if the system cannot access the state.
     */
    private Collection<ComputationState> computeNextStates(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final ComputationState computationState,
            final EventWrapper event,
            final TimeContext timerService) {

        final ConditionContext context =
                new ConditionContext(
                        sharedBufferAccessor, computationState, timerService, event.getTimestamp());

        // Conditions are deterministic per (event, context), so the per-call
        // verdict cache is semantics-preserving: createDecisionGraph evaluates
        // every transition condition while walking the PROCEED chains, and
        // findFinalStateAfterProceed reuses those verdicts instead of
        // re-evaluating the SAME PROCEED transitions of the same event.
        final LazyVerdictCache<T> conditionVerdicts = new LazyVerdictCache<>();

        final OutgoingEdges<T> outgoingEdges =
                createDecisionGraph(context, computationState, event.getEvent(), conditionVerdicts);

        // Create the computing version based on the previously computed edges
        // We need to defer the creation of computation states until we know how many edges start
        // at this computation state so that we can assign proper version
        final List<StateTransition<T>> edges = outgoingEdges.getEdges();
        int takeBranchesToVisit = Math.max(0, outgoingEdges.getTotalTakeBranches() - 1);
        int ignoreBranchesToVisit = outgoingEdges.getTotalIgnoreBranches();
        int totalTakeToSkip = Math.max(0, outgoingEdges.getTotalTakeBranches() - 1);

        final List<ComputationState> resultingComputationStates = new ArrayList<>();
        for (StateTransition<T> edge : edges) {
            switch (edge.getAction()) {
                case IGNORE:
                    ignoreBranchesToVisit = handleIgnoreEdge(
                            sharedBufferAccessor,
                            computationState,
                            edge,
                            outgoingEdges,
                            totalTakeToSkip,
                            ignoreBranchesToVisit,
                            resultingComputationStates);
                    break;
                case TAKE:
                    takeBranchesToVisit = handleTakeEdge(
                            sharedBufferAccessor,
                            computationState,
                            edge,
                            event,
                            context,
                            conditionVerdicts,
                            takeBranchesToVisit,
                            resultingComputationStates);
                    break;
            }
        }

        if (isStartState(computationState)) {
            int totalBranches =
                    calculateIncreasingSelfState(
                            outgoingEdges.getTotalIgnoreBranches(),
                            outgoingEdges.getTotalTakeBranches());

            DeweyNumber startVersion = computationState.getVersion().increase(totalBranches);
            ComputationState startState =
                    ComputationState.createStartState(
                            computationState.getCurrentStateName(), startVersion);
            resultingComputationStates.add(startState);
        }

        if (computationState.getPreviousBufferEntry() != null) {
            // release the shared entry referenced by the current computation state.
            sharedBufferAccessor.releaseNode(
                    computationState.getPreviousBufferEntry(), computationState.getVersion());
        }

        return resultingComputationStates;
    }

    /**
     * Handles a single IGNORE edge: for a non-start state the branch stays on the
     * previous buffer entry (the shared buffer link keeps pointing to the previous
     * event) and is versioned according to the branch budget documented in
     * {@link #computeNextStates}. Returns the updated {@code ignoreBranchesToVisit}
     * counter so the caller can carry it across edges.
     */
    private int handleIgnoreEdge(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final ComputationState computationState,
            final StateTransition<T> edge,
            final OutgoingEdges<T> outgoingEdges,
            final int totalTakeToSkip,
            final int ignoreBranchesToVisit,
            final List<ComputationState> resultingComputationStates) {

        int remainingIgnoreBranchesToVisit = ignoreBranchesToVisit;
        if (!isStartState(computationState)) {
            final DeweyNumber version;
            if (isEquivalentState(
                    edge.getTargetState(), getState(computationState))) {
                // Stay in the same state (it can be either looping one or
                // singleton)
                final int toIncrease =
                        calculateIncreasingSelfState(
                                outgoingEdges.getTotalIgnoreBranches(),
                                outgoingEdges.getTotalTakeBranches());
                version = computationState.getVersion().increase(toIncrease);
            } else {
                // IGNORE after PROCEED
                version =
                        computationState
                                .getVersion()
                                .increase(totalTakeToSkip + remainingIgnoreBranchesToVisit)
                                .addStage();
                remainingIgnoreBranchesToVisit--;
            }

            addComputationState(
                    sharedBufferAccessor,
                    resultingComputationStates,
                    edge.getTargetState(),
                    computationState.getPreviousBufferEntry(),
                    version,
                    computationState.getStartTimestamp(),
                    computationState.getPreviousTimestamp(),
                    computationState.getStartEventID());
        }
        return remainingIgnoreBranchesToVisit;
    }

    /**
     * Handles a single TAKE edge: puts the current event into the shared buffer as the
     * new entry for this branch, versions it according to the branch budget documented
     * in {@link #computeNextStates}, and creates the computation state for the target
     * state (plus one for a final state when the target has a PROCEED path to one).
     * Returns the updated {@code takeBranchesToVisit} counter so the caller can carry it
     * across edges.
     */
    private int handleTakeEdge(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final ComputationState computationState,
            final StateTransition<T> edge,
            final EventWrapper event,
            final ConditionContext context,
            LazyVerdictCache<T> conditionVerdicts,
            final int takeBranchesToVisit,
            final List<ComputationState> resultingComputationStates) {

        final State<T> nextState = edge.getTargetState();
        final State<T> currentState = edge.getSourceState();

        final NodeId previousEntry = computationState.getPreviousBufferEntry();

        final DeweyNumber currentVersion =
                computationState.getVersion().increase(takeBranchesToVisit);
        final DeweyNumber nextVersion = new DeweyNumber(currentVersion).addStage();
        final int remainingTakeBranchesToVisit = takeBranchesToVisit - 1;

        final NodeId newEntry =
                sharedBufferAccessor.put(
                        currentState.getName(),
                        event.getEventId(),
                        previousEntry,
                        currentVersion);

        final long startTimestamp;
        final EventId startEventId;
        if (isStartState(computationState)) {
            startTimestamp = event.getTimestamp();
            startEventId = event.getEventId();
        } else {
            startTimestamp = computationState.getStartTimestamp();
            startEventId = computationState.getStartEventID();
        }
        final long previousTimestamp = event.getTimestamp();

        addComputationState(
                sharedBufferAccessor,
                resultingComputationStates,
                nextState,
                newEntry,
                nextVersion,
                startTimestamp,
                previousTimestamp,
                startEventId);

        // check if newly created state is optional (have a PROCEED path to Final state)
        final State<T> finalState =
                findFinalStateAfterProceed(context, nextState, event.getEvent(), conditionVerdicts);
        if (finalState != null) {
            addComputationState(
                    sharedBufferAccessor,
                    resultingComputationStates,
                    finalState,
                    newEntry,
                    nextVersion,
                    startTimestamp,
                    previousTimestamp,
                    startEventId);
        }
        return remainingTakeBranchesToVisit;
    }

    private void addComputationState(
            SharedBufferAccessor<T> sharedBufferAccessor,
            List<ComputationState> computationStates,
            State<T> currentState,
            NodeId previousEntry,
            DeweyNumber version,
            long startTimestamp,
            long previousTimestamp,
            EventId startEventId) {
        ComputationState computationState =
                ComputationState.createState(
                        currentState.getName(),
                        previousEntry,
                        version,
                        startTimestamp,
                        previousTimestamp,
                        startEventId);
        computationStates.add(computationState);

        sharedBufferAccessor.lockNode(previousEntry, computationState.getVersion());
    }

    private State<T> findFinalStateAfterProceed(
            ConditionContext context,
            State<T> state,
            T event,
            LazyVerdictCache<T> conditionVerdicts) {
        final Stack<State<T>> statesToCheck = new Stack<>();
        statesToCheck.push(state);
        final Set<State<T>> visited = new HashSet<>();
        try {
            while (!statesToCheck.isEmpty()) {
                final State<T> currentState = statesToCheck.pop();
                if (!visited.add(currentState)) {
                    continue;
                }
                for (StateTransition<T> transition : currentState.getStateTransitions()) {
                    if (transition.getAction() == StateTransitionAction.PROCEED
                            && checkFilterCondition(context, transition.getCondition(), event, conditionVerdicts)) {
                        if (transition.getTargetState().isFinal()) {
                            return transition.getTargetState();
                        } else {
                            statesToCheck.push(transition.getTargetState());
                        }
                    }
                }
            }
        } catch (Exception e) {
            throw new StreamException(ERR_CEP_NFA_FILTER_EXECUTION_FAILED, e);
        }

        return null;
    }

    private int calculateIncreasingSelfState(int ignoreBranches, int takeBranches) {
        return takeBranches == 0 && ignoreBranches == 0
                ? 0
                : ignoreBranches + Math.max(1, takeBranches);
    }

    private OutgoingEdges<T> createDecisionGraph(
            ConditionContext context,
            ComputationState computationState,
            T event,
            LazyVerdictCache<T> conditionVerdicts) {
        State<T> state = getState(computationState);
        final OutgoingEdges<T> outgoingEdges = new OutgoingEdges<>(state);

        final Stack<State<T>> states = new Stack<>();
        states.push(state);
        final Set<State<T>> visited = new HashSet<>();
        visited.add(state);

        // First create all outgoing edges, so to be able to reason about the Dewey version
        while (!states.isEmpty()) {
            State<T> currentState = states.pop();
            Collection<StateTransition<T>> stateTransitions = currentState.getStateTransitions();

            // check all state transitions for each state
            for (StateTransition<T> stateTransition : stateTransitions) {
                try {
                    if (checkFilterCondition(context, stateTransition.getCondition(), event, conditionVerdicts)) {
                        // filter condition is true
                        switch (stateTransition.getAction()) {
                            case PROCEED:
                                if (visited.add(stateTransition.getTargetState())) {
                                    states.push(stateTransition.getTargetState());
                                }
                                break;
                            case IGNORE:
                            case TAKE:
                                outgoingEdges.add(stateTransition);
                                break;
                        }
                    }
                } catch (Exception e) {
                    throw new StreamException(ERR_CEP_NFA_FILTER_EXECUTION_FAILED, e);
                }
            }
        }
        return outgoingEdges;
    }

    private boolean checkFilterCondition(
            ConditionContext context,
            IterativeCondition<T> condition,
            T event,
            LazyVerdictCache<T> conditionVerdicts) throws Exception {
        if (condition == null) {
            return true;
        }
        Boolean cached = conditionVerdicts.get(condition);
        if (cached != null) {
            return cached;
        }
        boolean verdict = condition.filter(event, context);
        conditionVerdicts.put(condition, verdict);
        return verdict;
    }

    /**
     * Per-event verdict cache for {@link IterativeCondition} evaluation, keyed
     * by identity. Allocation is deferred to the first cached verdict: shallow
     * patterns where every condition is evaluated exactly once (the common
     * case) pay no map allocation per (event × partial-match) computation.
     */
    private static final class LazyVerdictCache<T> {
        private java.util.IdentityHashMap<IterativeCondition<T>, Boolean> delegate;

        Boolean get(IterativeCondition<T> condition) {
            return delegate == null ? null : delegate.get(condition);
        }

        void put(IterativeCondition<T> condition, boolean verdict) {
            if (delegate == null) {
                delegate = new java.util.IdentityHashMap<>(4);
            }
            delegate.put(condition, verdict);
        }
    }

    /**
     * Extracts all the sequences of events from the start to the given computation state. An event
     * sequence is returned as a map which contains the events and the names of the states to which
     * the events were mapped.
     *
     * @param sharedBufferAccessor The accessor to {@link SharedBuffer} from which to extract the
     *                             matches
     * @param computationState     The end computation state of the extracted event sequences
     * @return Collection of event sequences which end in the given computation state
     * @throws Exception Thrown if the system cannot access the state.
     */
    private Map<String, List<EventId>> extractCurrentMatches(
            final SharedBufferAccessor<T> sharedBufferAccessor,
            final ComputationState computationState) {
        if (computationState.getPreviousBufferEntry() == null) {
            return new HashMap<>();
        }

        List<Map<String, List<EventId>>> paths =
                sharedBufferAccessor.extractPatterns(
                        computationState.getPreviousBufferEntry(), computationState.getVersion());

        if (paths.isEmpty()) {
            return new HashMap<>();
        }
        // for a given computation state, we cannot have more than one matching patterns.
        Guard.checkState(paths.size() == 1);

        return paths.get(0);
    }

    /**
     * The context used when evaluating this computation state.
     */
    private class ConditionContext implements IterativeCondition.Context<T> {

        private final TimeContext timerService;

        private final long eventTimestamp;

        /**
         * The current computation state.
         */
        private ComputationState computationState;

        /**
         * The matched pattern so far. A condition will be evaluated over this pattern. This is
         * evaluated <b>only once</b>, as this is an expensive operation that traverses a path in
         * the {@link SharedBuffer}.
         */
        private Map<String, List<T>> matchedEvents;

        private SharedBufferAccessor<T> sharedBufferAccessor;

        ConditionContext(
                final SharedBufferAccessor<T> sharedBufferAccessor,
                final ComputationState computationState,
                final TimeContext timerService,
                final long eventTimestamp) {
            this.computationState = computationState;
            this.sharedBufferAccessor = sharedBufferAccessor;
            this.timerService = timerService;
            this.eventTimestamp = eventTimestamp;
        }

        @Override
        public Iterable<T> getEventsForPattern(final String key) throws Exception {
            Guard.notNull(key, "key");

            // the (partially) matched pattern is computed lazily when this method is called.
            // this is to avoid any overheads when using a simple, non-iterative condition.

            if (matchedEvents == null) {
                this.matchedEvents =
                        sharedBufferAccessor.materializeMatch(
                                extractCurrentMatches(sharedBufferAccessor, computationState));
            }

            return new Iterable<T>() {
                @Override
                public Iterator<T> iterator() {
                    List<T> elements = matchedEvents.get(key);
                    return elements == null
                            ? Collections.EMPTY_LIST.<T>iterator()
                            : elements.iterator();
                }
            };
        }

        @Override
        public long timestamp() {
            return eventTimestamp;
        }

        @Override
        public long currentProcessingTime() {
            return timerService.currentProcessingTime();
        }
    }
}
