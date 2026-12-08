package io.nop.ib.service;

/**
 * Plan 2609 W5: typed rejection when a project lane is at {@code MAX_QUEUE}.
 * Carries the lane's live queue depth and the limit so {@code POST /v1/run}
 * can answer 429 with an observable body ({@code queueDepth}/{@code
 * queueLimit}) instead of a bare message — the client can then decide to
 * back off and retry with the same {@code clientRequestId}.
 */
public class QueueFullException extends IllegalStateException {
    private final int queueDepth;
    private final int queueLimit;

    public QueueFullException(String projectDir, int queueDepth, int queueLimit) {
        super("queue full for project " + projectDir + " (depth " + queueDepth
                + ", limit " + queueLimit + ")");
        this.queueDepth = queueDepth;
        this.queueLimit = queueLimit;
    }

    public int getQueueDepth() {
        return queueDepth;
    }

    public int getQueueLimit() {
        return queueLimit;
    }
}
