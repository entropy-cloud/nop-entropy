/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Sequential multi-querySpace contract (D9): the querySpaces of one command are
 * normalized, deduplicated and processed in lexicographic order, one at a time.
 *
 * <p>For every querySpace the lock is acquired, the command runs and the lock is
 * released before the next querySpace starts, so the holding intervals never
 * overlap and a command never holds more than one migration lock at a time. This
 * helper only fixes that order and invariant: the full multi-database execution
 * driver (per-querySpace subgraphs, failure isolation policy) is a separate
 * deliverable, and the caller decides whether to continue after a failure.</p>
 *
 * <p>It provides no cross-querySpace atomicity. A failing querySpace releases its
 * own lock (through {@link IMigrationLock#withLock}) and the failure propagates
 * unchanged; earlier querySpaces keep their committed effects.</p>
 */
public final class MigrationQuerySpaceOrder {

    /** The querySpace used by {@link IMigrationLock#resourceId} for a null/blank value. */
    public static final String DEFAULT_QUERY_SPACE = "default";

    /**
     * The result of one querySpace of {@link #runInOrder(Collection, Function, Function, boolean)}:
     * either the command result or the failure, never both.
     */
    public static final class Outcome<T> {
        private final String querySpace;
        private final T result;
        private final RuntimeException failure;

        private Outcome(String querySpace, T result, RuntimeException failure) {
            this.querySpace = querySpace;
            this.result = result;
            this.failure = failure;
        }

        static <T> Outcome<T> success(String querySpace, T result) {
            return new Outcome<>(querySpace, result, null);
        }

        static <T> Outcome<T> failure(String querySpace, RuntimeException failure) {
            return new Outcome<>(querySpace, null, failure);
        }

        public String getQuerySpace() {
            return querySpace;
        }

        public T getResult() {
            return result;
        }

        public RuntimeException getFailure() {
            return failure;
        }

        public boolean isSuccess() {
            return failure == null;
        }

        @Override
        public String toString() {
            return "Outcome[querySpace=" + querySpace
                    + (failure == null ? ",result=" + result : ",failure=" + failure) + "]";
        }
    }

    /**
     * The collected outcomes of a sequential multi-querySpace run, in execution order.
     */
    public static final class BatchResult<T> {
        private final List<Outcome<T>> outcomes;

        BatchResult(List<Outcome<T>> outcomes) {
            this.outcomes = Collections.unmodifiableList(new ArrayList<>(outcomes));
        }

        public List<Outcome<T>> getOutcomes() {
            return outcomes;
        }

        /**
         * The successful results in execution order.
         */
        public List<T> getResults() {
            List<T> results = new ArrayList<>();
            for (Outcome<T> outcome : outcomes) {
                if (outcome.isSuccess()) {
                    results.add(outcome.getResult());
                }
            }
            return results;
        }

        public boolean hasFailure() {
            return getFirstFailure() != null;
        }

        public Outcome<T> getFirstFailure() {
            for (Outcome<T> outcome : outcomes) {
                if (!outcome.isSuccess()) {
                    return outcome;
                }
            }
            return null;
        }

        @Override
        public String toString() {
            return "BatchResult" + outcomes;
        }
    }

    private MigrationQuerySpaceOrder() {
    }

    /**
     * Normalizes one querySpace the same way {@link IMigrationLock#resourceId} does:
     * null or blank means {@code default}, everything else is kept verbatim.
     */
    public static String normalize(String querySpace) {
        return querySpace == null || querySpace.trim().isEmpty() ? DEFAULT_QUERY_SPACE : querySpace;
    }

    /**
     * The querySpaces of one command in execution order: normalized, deduplicated and
     * sorted lexicographically (the natural {@link String} order).
     */
    public static List<String> ordered(Collection<String> querySpaces) {
        TreeSet<String> sorted = new TreeSet<>();
        if (querySpaces != null) {
            for (String querySpace : querySpaces) {
                sorted.add(normalize(querySpace));
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(sorted));
    }

    /**
     * Runs the command of every querySpace in {@link #ordered} order, one querySpace at
     * a time: the lock of a querySpace is released before the next one is acquired.
     *
     * @param querySpaces the querySpaces to process (may be null or contain duplicates)
     * @param lockFactory the lock subgraph of one querySpace
     * @param command     the command body of one querySpace
     * @return the command results in execution order (a failing querySpace aborts the
     *         run, so it has no result)
     */
    public static <T> List<T> runInOrder(Collection<String> querySpaces,
                                        Function<String, IMigrationLock> lockFactory,
                                        Function<String, T> command) {
        Objects.requireNonNull(lockFactory, "lockFactory must not be null");
        Objects.requireNonNull(command, "command must not be null");
        List<T> results = new ArrayList<>();
        for (String querySpace : ordered(querySpaces)) {
            IMigrationLock lock = lockFactory.apply(querySpace);
            if (lock == null) {
                throw new IllegalStateException("no migration lock for querySpace: " + querySpace);
            }
            results.add(lock.withLock(querySpace, () -> command.apply(querySpace)));
        }
        return results;
    }

    /**
     * Runs the command of every querySpace in {@link #ordered} order, one querySpace at
     * a time, and collects the outcomes instead of aborting on the first failure.
     *
     * <p>Each querySpace is fully acquired and released before the next starts, so the
     * lock intervals never overlap. {@code failFast=true} stops after the first failure;
     * {@code failFast=false} continues with the next querySpace. The caller decides what
     * the collected failures mean for the command (for example the startup failure
     * policy).</p>
     */
    public static <T> BatchResult<T> runInOrder(Collection<String> querySpaces,
                                               Function<String, IMigrationLock> lockFactory,
                                               Function<String, T> command,
                                               boolean failFast) {
        Objects.requireNonNull(lockFactory, "lockFactory must not be null");
        Objects.requireNonNull(command, "command must not be null");
        List<Outcome<T>> outcomes = new ArrayList<>();
        for (String querySpace : ordered(querySpaces)) {
            IMigrationLock lock = lockFactory.apply(querySpace);
            if (lock == null) {
                throw new IllegalStateException("no migration lock for querySpace: " + querySpace);
            }
            try {
                T result = lock.withLock(querySpace, () -> command.apply(querySpace));
                outcomes.add(Outcome.success(querySpace, result));
            } catch (RuntimeException e) {
                outcomes.add(Outcome.failure(querySpace, e));
                if (failFast) {
                    break;
                }
            }
        }
        return new BatchResult<>(outcomes);
    }
}
