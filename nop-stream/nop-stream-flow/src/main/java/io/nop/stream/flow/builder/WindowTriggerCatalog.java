/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.builder;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.windowing.evictors.Evictor;
import io.nop.stream.core.windowing.triggers.Trigger;

import java.util.function.Function;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_REF_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_REF_TYPE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REF_UNKNOWN;

/**
 * Phase 3 (plan 2026-12-02 post-2597, FDP-4 Decision): the single trigger/evictor
 * declaration catalog shared by BOTH build paths — the legacy DataStream DSL face
 * ({@code AdvancedTransforms.resolveTrigger/resolveEvictor} delegate here) and the
 * IR launch face ({@code IrStreamLauncher} pre-resolves the declared
 * triggerId/evictorId through this catalog before assembly). One grammar, two
 * consumers — no dual-implementation drift.
 *
 * <p>Bean refs resolve through the caller-supplied lookup (the DSL face uses the
 * builder's bean resolver, the launch face the AssemblyContext FunctionResolver);
 * the catalog grammar (event-time / processing-time / count / continuous-event-time /
 * continuous-processing-time / purging / processing-timeout for triggers,
 * count / time for evictors) is identical to the
 * WI5/WI6 surfaces.
 */
public final class WindowTriggerCatalog {

    private WindowTriggerCatalog() {
    }

    /**
     * WI10: parses a duration string with ms/s/m suffix into milliseconds.
     * Plain numbers are interpreted as milliseconds. Non-positive values are
     * rejected (zero or negative window size is a semantic error).
     */
    public static long parseDurationMillis(String duration) {
        if (duration == null || duration.isEmpty())
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "duration must not be empty");
        String unit = "ms";
        String num = duration;
        if (duration.endsWith("ms")) {
            num = duration.substring(0, duration.length() - 2);
        } else if (duration.endsWith("s") || duration.endsWith("m")) {
            unit = duration.substring(duration.length() - 1);
            num = duration.substring(0, duration.length() - 1);
        }
        long value;
        try {
            value = Long.parseLong(num.trim());
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "invalid duration: " + duration);
        }
        if (value <= 0)
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "duration must be positive: " + duration);
        switch (unit) {
            case "s":
                return value * 1000L;
            case "m":
                return value * 60_000L;
            case "ms":
                return value;
            default:
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "duration").param(ARG_DETAIL, "unknown duration unit: " + duration);
        }
    }

    /**
     * The trigger declaration catalog (WI5). Resolution order: a bean ref carrying a
     * {@link Trigger} instance (via {@code beanLookup}, null = not a bean) wins, then
     * the grammar, then {@code ERR_STREAM_REF_UNKNOWN} — never a silent default.
     *
     * @param beanLookup maps a candidate ref to a Trigger bean instance, or null when
     *                   the ref is not a resolvable bean
     */
    public static Trigger<?, ?> resolveTrigger(String triggerId,
                                               Function<String, Object> beanLookup, int depth) {
        if (depth > 4) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "triggerId")
                    .param(ARG_DETAIL, "trigger nesting deeper than 4 levels: " + triggerId);
        }
        if (beanLookup != null) {
            Object bean = beanLookup.apply(triggerId);
            if (bean instanceof Trigger) {
                return (Trigger<?, ?>) bean;
            }
        }
        switch (triggerId) {
            case "event-time":
                return io.nop.stream.core.windowing.triggers.EventTimeTrigger.create();
            case "processing-time":
                return io.nop.stream.core.windowing.triggers.ProcessingTimeTrigger.create();
            default:
                break;
        }
        if (triggerId.startsWith("count:")) {
            long maxCount = parseCount(triggerId.substring("count:".length()), triggerId);
            return io.nop.stream.core.windowing.triggers.CountTrigger.of(maxCount);
        }
        if (triggerId.startsWith("continuous-event-time:")) {
            long millis = parseDurationMillis(triggerId.substring("continuous-event-time:".length()));
            return io.nop.stream.core.windowing.triggers.ContinuousEventTimeTrigger.of(
                    java.time.Duration.ofMillis(millis));
        }
        if (triggerId.startsWith("continuous-processing-time:")) {
            long millis = parseDurationMillis(triggerId.substring("continuous-processing-time:".length()));
            return io.nop.stream.core.windowing.triggers.ContinuousProcessingTimeTrigger.of(
                    java.time.Duration.ofMillis(millis));
        }
        if (triggerId.startsWith("purging:")) {
            Trigger<?, ?> nested = resolveTrigger(triggerId.substring("purging:".length()),
                    beanLookup, depth + 1);
            return io.nop.stream.core.windowing.triggers.PurgingTrigger.of(nested);
        }
        if (triggerId.startsWith("processing-timeout:")) {
            String rest = triggerId.substring("processing-timeout:".length());
            int lastColon = rest.lastIndexOf(':');
            if (lastColon <= 0) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "triggerId")
                        .param(ARG_DETAIL, "processing-timeout trigger requires '<inner>:<duration>' "
                                + "after the prefix, got: " + triggerId);
            }
            long timeout = parseDurationMillis(rest.substring(lastColon + 1));
            Trigger<?, ?> nested = resolveTrigger(rest.substring(0, lastColon), beanLookup, depth + 1);
            return io.nop.stream.core.windowing.triggers.ProcessingTimeoutTrigger.of(
                    nested, java.time.Duration.ofMillis(timeout));
        }
        throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                .param(ARG_REF_TYPE, "triggerId").param(ARG_REF_NAME, triggerId);
    }

    /**
     * The evictor declaration catalog (WI6). Resolution order mirrors the trigger
     * face: bean ref, then the {@code count:N}/{@code time:<dur>} grammar, then
     * {@code ERR_STREAM_REF_UNKNOWN}.
     */
    public static Evictor<?, ?> resolveEvictor(String evictorId,
                                               Function<String, Object> beanLookup) {
        if (beanLookup != null) {
            Object bean = beanLookup.apply(evictorId);
            if (bean instanceof Evictor) {
                return (Evictor<?, ?>) bean;
            }
        }
        if (evictorId.startsWith("count:")) {
            long maxCount = parseCount(evictorId.substring("count:".length()), evictorId);
            return io.nop.stream.core.windowing.evictors.CountEvictor.of(maxCount);
        }
        if (evictorId.startsWith("time:")) {
            long millis = parseDurationMillis(evictorId.substring("time:".length()));
            return io.nop.stream.core.windowing.evictors.TimeEvictor.of(
                    java.time.Duration.ofMillis(millis));
        }
        throw new StreamException(ERR_STREAM_REF_UNKNOWN)
                .param(ARG_REF_TYPE, "evictorId").param(ARG_REF_NAME, evictorId);
    }

    private static long parseCount(String raw, String declaration) {
        try {
            long value = Long.parseLong(raw.trim());
            if (value <= 0) {
                throw new NumberFormatException("non-positive");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "triggerId")
                    .param(ARG_DETAIL, "count declaration requires a positive integer, got: " + declaration);
        }
    }
}
