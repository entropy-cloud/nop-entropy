/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.nop.commons.metrics.GlobalMeterRegistry;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.ledger.LedgerStates;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The metrics face of the migration observability SPI (plan 2682 WI20 Phase 4, design 04 §九).
 * The five meter names and tag keys below are verbatim the design 04:406-410 list — the only
 * naming SSOT; a drift in either direction is a Phase 4 red. No name or tag may be added.
 *
 * <ul>
 * <li>{@code nop.db.migration.command} counter, tags {@code command}/{@code state}/
 * {@code querySpace} — incremented once per finished engine command (success and typed
 * failure alike); fed at the command wrapper (the event payload has no command-name field,
 * the frozen D3 whitelist forbids one).</li>
 * <li>{@code nop.db.migration.migration} timer, tags {@code type}/{@code state} — records the
 * {@code durationMs} of every migration-level terminal edge; {@code type} is the ledger
 * migration type (VERSIONED / REPEATABLE, derived from the version prefix exactly like the
 * ledger's own {@code type} column).</li>
 * <li>{@code nop.db.migration.change} timer, tags {@code changeType}/{@code state} — records
 * the {@code durationMs} of every change-level terminal edge.</li>
 * <li>{@code nop.db.migration.dirty} gauge — the process-lifetime balance of observed DIRTY
 * edges (a migration entering DIRTY raises it, a terminal edge leaving DIRTY lowers it,
 * never below zero).</li>
 * <li>{@code nop.db.migration.unsafe-sql} counter — one per executed sql escape-hatch use
 * (design 04 §11: every use is counted and audited); fed by
 * {@code MigrationStatementExecutor} at the execution point.</li>
 * </ul>
 *
 * <p>The four event-fed meters observe the Phase 2 event face at the engine's publish seam
 * (the plan's "the event point is the metric instrumentation point" adjudication); they
 * update regardless of registered listeners and without occupying the listener registry, so
 * the D1 no-listener default SLF4J face stays intact. Timers only record terminal
 * edges that carry a duration; a {@code null} duration is never recorded.</p>
 */
public final class MigrationMetrics implements IMigrationEventListener {

    /** Design 04:406 — command counter name (verbatim). */
    public static final String METRIC_COMMAND = "nop.db.migration.command";
    /** Design 04:407 — migration timer name (verbatim). */
    public static final String METRIC_MIGRATION = "nop.db.migration.migration";
    /** Design 04:408 — change timer name (verbatim). */
    public static final String METRIC_CHANGE = "nop.db.migration.change";
    /** Design 04:409 — dirty gauge name (verbatim). */
    public static final String METRIC_DIRTY = "nop.db.migration.dirty";
    /** Design 04:410 — unsafe-sql counter name (verbatim). */
    public static final String METRIC_UNSAFE_SQL = "nop.db.migration.unsafe-sql";

    /** The ledger migration type tag value for a versioned migration. */
    public static final String TYPE_VERSIONED = "VERSIONED";
    /** The ledger migration type tag value for a repeatable migration. */
    public static final String TYPE_REPEATABLE = "REPEATABLE";

    private final MeterRegistry registry;
    private final AtomicLong dirtyCount = new AtomicLong();

    public MigrationMetrics() {
        this(GlobalMeterRegistry.instance());
    }

    public MigrationMetrics(MeterRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("meter registry must not be null");
        }
        this.registry = registry;
        Gauge.builder(METRIC_DIRTY, dirtyCount::get).register(registry);
    }

    /** The current dirty balance backing the gauge. */
    public long getDirtyCount() {
        return dirtyCount.get();
    }

    /**
     * The command counter, fed by the engine's command wrapper at COMMAND_FINISHED (success
     * and typed failure alike).
     */
    public void onCommandFinished(String command, String state, String querySpace) {
        Counter.builder(METRIC_COMMAND)
                .tag("command", dashIfEmpty(command))
                .tag("state", dashIfEmpty(state))
                .tag("querySpace", dashIfEmpty(querySpace))
                .register(registry)
                .increment();
    }

    /** One sql escape-hatch use has executed (design 04 §11: count every use). */
    public void onUnsafeSqlExecuted() {
        registry.counter(METRIC_UNSAFE_SQL).increment();
    }

    @Override
    public void onMigrationEvent(MigrationEvent event) {
        MigrationEventType type = event.getType();
        if (type.isMigrationLevel()) {
            if (type == MigrationEventType.MIGRATION_DIRTY) {
                dirtyCount.incrementAndGet();
            } else if (LedgerStates.DIRTY.equals(event.getFromState())) {
                // a terminal edge out of DIRTY (e.g. a repair finalize): the gauge tracks the
                // current balance, floored at zero
                dirtyCount.updateAndGet(current -> Math.max(0L, current - 1L));
            }
            recordTerminalDuration(METRIC_MIGRATION, "type", migrationTypeTag(event.getVersion()),
                    event);
        } else if (type.isChangeLevel()) {
            recordTerminalDuration(METRIC_CHANGE, "changeType", event.getChangeType(), event);
        }
    }

    /**
     * The migration {@code type} tag: the ledger migration type derived from the version
     * prefix, the same rule the ledger's own {@code type} column uses.
     */
    private static String migrationTypeTag(String version) {
        return MigrationVersionComparator.isRepeatable(version) ? TYPE_REPEATABLE : TYPE_VERSIONED;
    }

    private void recordTerminalDuration(String meterName, String firstTagKey, String firstTagValue,
                                        MigrationEvent event) {
        Long durationMs = event.getDurationMs();
        if (durationMs == null) {
            return;
        }
        Timer.builder(meterName)
                .tag(firstTagKey, dashIfEmpty(firstTagValue))
                .tag("state", dashIfEmpty(event.getToState()))
                .register(registry)
                .record(durationMs, TimeUnit.MILLISECONDS);
    }

    private static String dashIfEmpty(String value) {
        return value == null || value.isEmpty() ? "-" : value;
    }
}
