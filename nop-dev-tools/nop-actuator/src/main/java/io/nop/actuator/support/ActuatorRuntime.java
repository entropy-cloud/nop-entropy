/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.support;

import io.nop.actuator.model.NopActuatorResultMeta;
import io.nop.actuator.security.ActuatorAccessGuard;
import io.nop.actuator.security.ActuatorRateLimiter;
import io.nop.actuator.security.ActuatorRedactor;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;

import java.util.ArrayList;

import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_DEFAULT_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_MODEL_BYTES;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_PAGE_SIZE;
import static io.nop.actuator.ActuatorConfigs.CFG_ACTUATOR_MAX_RESPONSE_BYTES;
import static io.nop.actuator.ActuatorConstants.WARN_LIMIT_CLAMPED;
import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * Shared actuator runtime (design §4.3): owns the guard, the redactor and the rate limiter, and creates the
 * per-request budget and result metadata. Registered as a single bean gated by {@code nop.actuator.enabled}.
 */
public class ActuatorRuntime {
    private final ActuatorAccessGuard accessGuard = new ActuatorAccessGuard();

    private final ActuatorRedactor redactor = new ActuatorRedactor();

    private final ActuatorRateLimiter rateLimiter = new ActuatorRateLimiter();

    public ActuatorRuntime() {
        // Fail fast at startup instead of silently clamping or failing on the first request (design §4.3).
        requirePositive(CFG_ACTUATOR_MAX_PAGE_SIZE.get(), "nop.actuator.max-page-size");
        requirePositive(CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get(), "nop.actuator.default-page-size");
        requirePositive(CFG_ACTUATOR_MAX_RESPONSE_BYTES.get(), "nop.actuator.max-response-bytes");
        requirePositive(CFG_ACTUATOR_MAX_MODEL_BYTES.get(), "nop.actuator.max-model-bytes");
        if (CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get() > CFG_ACTUATOR_MAX_PAGE_SIZE.get())
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "nop.actuator.default-page-size must be <= nop.actuator.max-page-size: "
                            + CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get() + " > " + CFG_ACTUATOR_MAX_PAGE_SIZE.get());
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, name + " must be positive: " + value);
    }

    public ActuatorAccessGuard getAccessGuard() {
        return accessGuard;
    }

    public ActuatorRedactor getRedactor() {
        return redactor;
    }

    public ActuatorRateLimiter getRateLimiter() {
        return rateLimiter;
    }

    /**
     * Creates the single shared budget of one request: {@code min(requested, module hard limit)}. A null
     * request value uses the module limit; a non-positive request value is rejected instead of clamped.
     */
    public OutputBudget newBudget(Integer maxBytes) {
        int hardLimit = CFG_ACTUATOR_MAX_RESPONSE_BYTES.get();
        if (maxBytes == null)
            return new OutputBudget(hardLimit);
        if (maxBytes <= 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "maxBytes must be positive: " + maxBytes);
        return new OutputBudget(Math.min(maxBytes, hardLimit));
    }

    /**
     * Clamps a page limit into {@code [1, min(max-page-size, endpoint hard limit)]} and records a warning when
     * clamping happened.
     */
    public int clampLimit(Integer limit, int endpointMax, NopActuatorResultMeta meta) {
        int effectiveMax = Math.max(1, Math.min(CFG_ACTUATOR_MAX_PAGE_SIZE.get(), endpointMax));
        int requested = limit == null ? CFG_ACTUATOR_DEFAULT_PAGE_SIZE.get() : limit;
        int clamped = Math.max(1, Math.min(requested, effectiveMax));
        if (clamped != requested)
            meta.getWarnings().add(WARN_LIMIT_CLAMPED);
        return clamped;
    }

    public NopActuatorResultMeta newMeta(String endpointId) {
        NopActuatorResultMeta meta = new NopActuatorResultMeta();
        meta.setEndpoint(endpointId);
        meta.setGeneratedAt(CoreMetrics.currentTimeMillis());
        meta.setTruncated(false);
        meta.setNextCursor(null);
        meta.setWarnings(new ArrayList<>());
        meta.setRedactedCount(0);
        return meta;
    }

    /**
     * Folds the budget truncation state into the response metadata.
     */
    public void markTruncated(NopActuatorResultMeta meta, OutputBudget budget) {
        if (budget != null && budget.isTruncated())
            meta.setTruncated(true);
    }
}
