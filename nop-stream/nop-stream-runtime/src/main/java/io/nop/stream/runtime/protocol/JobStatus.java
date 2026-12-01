/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.protocol;

import io.nop.api.core.annotations.core.Internal;

/**
 * G56: job-level terminal status tracked by {@link JobCoordinator}.
 *
 * <p>Transitions:
 * <ul>
 *   <li>{@code CREATED → RUNNING} on {@code JobCoordinator.start()}</li>
 *   <li>{@code RUNNING → FAILED} on {@code failJob(Throwable)} (e.g. when the
 *       global restart cap is exceeded)</li>
 *   <li>{@code RUNNING → CANCELED} on {@code terminate(CANCEL)} — Stage 28 closed
 *       the previously-known gap: {@code terminateCancel()} now sets
 *       {@code jobStatus = CANCELED} before {@code stop()}</li>
 * </ul>
 *
 * <p>Once {@code FAILED} or {@code CANCELED}, the coordinator stops accepting
 * new assignments / triggers.
 */
@Internal
public enum JobStatus {
    CREATED,
    RUNNING,
    FAILED,
    CANCELED,
    /**
     * AR-9 fix (2026-12-01 audit): a DRAIN/SUSPEND terminal-savepoint
     * completion is a normal FINISHED terminal state. The enum previously
     * lacked it, so a finished job reported the contradictory
     * {@code jobStatus=RUNNING, health=FINISHED} and a late failure could
     * bypass the terminal guard and overwrite the state to FAILED.
     */
    FINISHED;

    public boolean isTerminal() {
        return this == FAILED || this == CANCELED || this == FINISHED;
    }
}
