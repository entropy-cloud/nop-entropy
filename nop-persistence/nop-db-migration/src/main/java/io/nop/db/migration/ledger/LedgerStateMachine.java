package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATE_TRANSITION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;

/**
 * Explicit history / change state machine (design 01 §6.2). There is no implicit
 * "any state to any state" rule: every edge is listed, and an edge that the
 * design reserves for a later work item is reported as {@link Support#UNSUPPORTED}
 * instead of being silently executed or silently skipped.
 *
 * <p>The initial pseudo-state (no row yet) is expressed as {@code null}.</p>
 */
public final class LedgerStateMachine {

    /**
     * Classification of an edge.
     */
    public enum Support {
        /** Implemented by this work item. */
        SUPPORTED,
        /** Listed in the design but reserved for a later work item (repair / recovery). */
        UNSUPPORTED,
        /** Not an edge at all; the caller must not perform it. */
        INVALID
    }

    private static final Set<String> HISTORY_STATES = setOf(
            LedgerStates.PENDING, LedgerStates.RUNNING, LedgerStates.SUCCEEDED, LedgerStates.FAILED,
            LedgerStates.DIRTY, LedgerStates.MARKED_RAN, LedgerStates.ROLLING_BACK, LedgerStates.ROLLED_BACK);

    private static final Set<String> CHANGE_STATES = setOf(
            LedgerStates.PENDING, LedgerStates.RUNNING, LedgerStates.SUCCEEDED,
            LedgerStates.ALREADY_SATISFIED, LedgerStates.FAILED, LedgerStates.COMPENSATED,
            LedgerStates.COMPENSATION_FAILED, LedgerStates.SKIPPED);

    private static final Set<String> INITIAL_HISTORY_STATES = setOf(LedgerStates.PENDING);
    private static final Set<String> INITIAL_CHANGE_STATES = setOf(LedgerStates.RUNNING, LedgerStates.SKIPPED);

    private static final Map<String, Set<String>> HISTORY_SUPPORTED = edges(
            LedgerStates.PENDING, setOf(LedgerStates.RUNNING, LedgerStates.MARKED_RAN),
            LedgerStates.RUNNING, setOf(LedgerStates.SUCCEEDED, LedgerStates.FAILED, LedgerStates.DIRTY),
            LedgerStates.SUCCEEDED, setOf(LedgerStates.RUNNING, LedgerStates.ROLLING_BACK),
            LedgerStates.ROLLING_BACK, setOf(LedgerStates.ROLLED_BACK, LedgerStates.DIRTY),
            LedgerStates.ROLLED_BACK, setOf(LedgerStates.PENDING));

    private static final Map<String, Set<String>> HISTORY_UNSUPPORTED = edges(
            LedgerStates.FAILED, setOf(LedgerStates.RUNNING, LedgerStates.PENDING),
            LedgerStates.DIRTY, setOf(LedgerStates.RUNNING, LedgerStates.SUCCEEDED, LedgerStates.PENDING),
            LedgerStates.MARKED_RAN, setOf(LedgerStates.PENDING));

    /**
     * History edges that only the explicit {@code repair} entry may perform (design 01 §6.2,
     * plan D2/D15). They are kept separate from the normal table on purpose: {@code migrate} /
     * {@code rollback} must keep rejecting them as {@code UNSUPPORTED}, while a repair
     * sub-action can use them. The table grows with the repair sub-actions that land; an edge
     * that is not listed here stays unreachable from repair too.
     */
    private static final Map<String, Set<String>> HISTORY_REPAIR = edges(
            LedgerStates.FAILED, setOf(LedgerStates.RUNNING, LedgerStates.PENDING),
            LedgerStates.DIRTY, setOf(LedgerStates.RUNNING, LedgerStates.SUCCEEDED, LedgerStates.PENDING));

    /**
     * History edges that only the explicit fake entries may perform (design 01 §6.2,
     * plan D13): {@code migrate --fake} writes {@code PENDING -> SUCCEEDED(fake)} in one
     * conditional update, and {@code rollback --fake} cancels a marker with
     * {@code SUCCEEDED(fake) -> PENDING} or {@code MARKED_RAN -> PENDING}.
     *
     * <p>The table is separate from the normal and repair tables on purpose: a normal
     * {@code migrate} / {@code rollback} keeps rejecting these edges, so the fake-only
     * edges can never be reached by an ordinary command.</p>
     */
    private static final Map<String, Set<String>> HISTORY_FAKE = edges(
            LedgerStates.PENDING, setOf(LedgerStates.SUCCEEDED),
            LedgerStates.SUCCEEDED, setOf(LedgerStates.PENDING),
            LedgerStates.MARKED_RAN, setOf(LedgerStates.PENDING));

    private static final Map<String, Set<String>> CHANGE_SUPPORTED = edges(
            LedgerStates.RUNNING, setOf(LedgerStates.SUCCEEDED, LedgerStates.FAILED,
                    LedgerStates.ALREADY_SATISFIED),
            LedgerStates.SUCCEEDED, setOf(LedgerStates.COMPENSATED, LedgerStates.COMPENSATION_FAILED),
            LedgerStates.COMPENSATION_FAILED, setOf(LedgerStates.COMPENSATED));

    /**
     * {@code RUNNING -> ALREADY_SATISFIED} is enabled by the guard work item (the effect
     * already exists). {@code RUNNING -> PENDING} stays reserved: enabling the guard edge
     * must not open a "start over" edge at the same time.
     */
    private static final Map<String, Set<String>> CHANGE_UNSUPPORTED = edges(
            LedgerStates.RUNNING, setOf(LedgerStates.PENDING));

    private LedgerStateMachine() {
    }

    public static boolean isKnownHistoryState(String state) {
        return state != null && HISTORY_STATES.contains(state);
    }

    public static boolean isKnownChangeState(String state) {
        return state != null && CHANGE_STATES.contains(state);
    }

    /**
     * A state token read from the database must belong to the state machine. It is
     * never interpreted as "not applied" or as any other known state.
     */
    public static void requireKnownHistoryState(String state, String tableName) {
        if (!isKnownHistoryState(state)) {
            throw unknownState(state, tableName);
        }
    }

    public static void requireKnownChangeState(String state, String tableName) {
        if (!isKnownChangeState(state)) {
            throw unknownState(state, tableName);
        }
    }

    /**
     * Classifies one history edge. {@code repeatable} is part of the edge condition:
     * {@code SUCCEEDED -> RUNNING} is only legal for repeatable migrations.
     */
    public static Support historyTransition(String from, String to, boolean repeatable) {
        if (to == null || !isKnownHistoryState(to)) {
            return Support.INVALID;
        }
        if (from == null) {
            return INITIAL_HISTORY_STATES.contains(to) ? Support.SUPPORTED : Support.INVALID;
        }
        if (!isKnownHistoryState(from)) {
            return Support.INVALID;
        }
        if (contains(HISTORY_SUPPORTED, from, to)) {
            if (LedgerStates.SUCCEEDED.equals(from) && LedgerStates.RUNNING.equals(to)) {
                return repeatable ? Support.SUPPORTED : Support.INVALID;
            }
            return Support.SUPPORTED;
        }
        if (contains(HISTORY_UNSUPPORTED, from, to)) {
            return Support.UNSUPPORTED;
        }
        return Support.INVALID;
    }

    /**
     * Classifies one history edge on the <b>repair</b> surface: the repair-only edges of
     * {@link #HISTORY_REPAIR} are supported, everything else follows the normal table. The
     * normal surface ({@link #historyTransition(String, String, boolean)}) deliberately keeps
     * returning {@code UNSUPPORTED} for them.
     */
    public static Support repairHistoryTransition(String from, String to, boolean repeatable) {
        if (to == null || !isKnownHistoryState(to)) {
            return Support.INVALID;
        }
        if (from != null && !isKnownHistoryState(from)) {
            return Support.INVALID;
        }
        if (contains(HISTORY_REPAIR, from, to)) {
            return Support.SUPPORTED;
        }
        return historyTransition(from, to, repeatable);
    }

    /**
     * Classifies one history edge on the <b>fake</b> surface: only the fake-only edges of
     * {@link #HISTORY_FAKE} are supported. The normal surface keeps rejecting them, so an
     * ordinary command can never perform a fake write.
     */
    public static Support fakeHistoryTransition(String from, String to) {
        if (to == null || !isKnownHistoryState(to)) {
            return Support.INVALID;
        }
        if (from != null && !isKnownHistoryState(from)) {
            return Support.INVALID;
        }
        return contains(HISTORY_FAKE, from, to) ? Support.SUPPORTED : Support.INVALID;
    }

    /**
     * Classifies one change edge.
     */
    public static Support changeTransition(String from, String to) {
        if (to == null || !isKnownChangeState(to)) {
            return Support.INVALID;
        }
        if (from == null) {
            return INITIAL_CHANGE_STATES.contains(to) ? Support.SUPPORTED : Support.INVALID;
        }
        if (!isKnownChangeState(from)) {
            return Support.INVALID;
        }
        if (contains(CHANGE_SUPPORTED, from, to)) {
            return Support.SUPPORTED;
        }
        if (contains(CHANGE_UNSUPPORTED, from, to)) {
            return Support.UNSUPPORTED;
        }
        return Support.INVALID;
    }

    /**
     * Requires a supported history edge, otherwise fails loudly. A state read from the
     * database that the state machine does not know is reported as
     * {@code UNKNOWN_LEDGER_STATE}, never treated as "not applied".
     */
    public static void requireHistoryTransition(String version, String from, String to, boolean repeatable) {
        if (from != null && !isKnownHistoryState(from)) {
            throw unknownState(from, "nop_db_migration_history");
        }
        switch (historyTransition(from, to, repeatable)) {
            case SUPPORTED:
                return;
            case UNSUPPORTED:
                throw new NopException(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, from)
                        .param(ARG_EXPECTED_STATE, to)
                        .param(ARG_DETAIL, "the edge is reserved for a later work item (repair/recovery)");
            default:
                throw new NopException(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, from)
                        .param(ARG_EXPECTED_STATE, to);
        }
    }

    /**
     * Requires a history edge on the repair surface. The normal surface is untouched: a
     * repair-only edge is still {@code UNSUPPORTED} for {@code migrate} / {@code rollback}.
     */
    public static void requireRepairHistoryTransition(String version, String from, String to,
                                                      boolean repeatable) {
        if (from != null && !isKnownHistoryState(from)) {
            throw unknownState(from, "nop_db_migration_history");
        }
        switch (repairHistoryTransition(from, to, repeatable)) {
            case SUPPORTED:
                return;
            case UNSUPPORTED:
                throw new NopException(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, from)
                        .param(ARG_EXPECTED_STATE, to)
                        .param(ARG_DETAIL, "the edge is not a repair edge of this command");
            default:
                throw new NopException(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, from)
                        .param(ARG_EXPECTED_STATE, to);
        }
    }

    /**
     * Requires one fake-only history edge, otherwise fails loudly. Only the explicit fake
     * entries call this; the normal and repair surfaces remain unchanged.
     */
    public static void requireFakeHistoryTransition(String version, String from, String to) {
        if (from != null && !isKnownHistoryState(from)) {
            throw unknownState(from, "nop_db_migration_history");
        }
        if (fakeHistoryTransition(from, to) != Support.SUPPORTED) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION)
                    .param(ARG_VERSION, version)
                    .param(ARG_STATE, from)
                    .param(ARG_EXPECTED_STATE, to);
        }
    }

    public static void requireChangeTransition(String version, String from, String to) {
        if (from != null && !isKnownChangeState(from)) {
            throw unknownState(from, "nop_db_migration_change");
        }
        switch (changeTransition(from, to)) {
            case SUPPORTED:
                return;
            case UNSUPPORTED:
                throw new NopException(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, from)
                        .param(ARG_EXPECTED_STATE, to)
                        .param(ARG_DETAIL, "the edge is reserved for a later work item (guard/recovery)");
            default:
                throw new NopException(ERR_DB_MIGRATION_INVALID_STATE_TRANSITION)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, from)
                        .param(ARG_EXPECTED_STATE, to);
        }
    }

    private static NopException unknownState(String state, String tableName) {
        return new NopException(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE)
                .param(ARG_STATE, state)
                .param(ARG_TABLE_NAME, tableName);
    }

    private static boolean contains(Map<String, Set<String>> edges, String from, String to) {
        Set<String> targets = edges.get(from);
        return targets != null && targets.contains(to);
    }

    @SafeVarargs
    private static <T> Set<T> setOf(T... values) {
        return Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(values)));
    }

    /**
     * Builds an edge map from alternating {@code from, to} pairs where {@code to} is a
     * single state or a set of states.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Set<String>> edges(Object... pairs) {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            String from = (String) pairs[i];
            Object to = pairs[i + 1];
            Set<String> targets = map.computeIfAbsent(from, key -> new LinkedHashSet<>());
            if (to instanceof Set) {
                targets.addAll((Set<String>) to);
            } else {
                targets.add((String) to);
            }
        }
        Map<String, Set<String>> ret = new LinkedHashMap<>();
        map.forEach((key, value) -> ret.put(key, Collections.unmodifiableSet(value)));
        return Collections.unmodifiableMap(ret);
    }
}
