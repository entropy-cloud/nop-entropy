/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.dao.dialect.IDialect;

/**
 * Bounds of one before-image capture (plan D6): the query is probed with {@code maxRows + 1}
 * rows and a serialized document above {@code maxBytes} (or above the known dialect capacity)
 * is never stored - it becomes a typed {@code NOT_CAPTURED} instead of a truncated image.
 *
 * <p>The content column is a CLOB. {@code clobCapacityBytes} is the capacity known for the
 * target dialect: {@link IDialect} does not expose a CLOB ceiling, so its declared maximum
 * string payload is used as the conservative known bound. A database that still rejects a
 * document as too long is mapped from the typed nop-dao error, never from error text.</p>
 */
public final class BeforeImageLimits {

    public static final int DEFAULT_MAX_ROWS = 10000;
    public static final int DEFAULT_MAX_BYTES = 1024 * 1024;

    private final int maxRows;
    private final int maxBytes;
    private final int clobCapacityBytes;

    public BeforeImageLimits(int maxRows, int maxBytes, int clobCapacityBytes) {
        if (maxRows < 1) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
        if (maxBytes < 1) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        if (clobCapacityBytes < 1) {
            throw new IllegalArgumentException("clobCapacityBytes must be positive");
        }
        this.maxRows = maxRows;
        this.maxBytes = maxBytes;
        this.clobCapacityBytes = clobCapacityBytes;
    }

    public static BeforeImageLimits defaults(IDialect dialect) {
        return new BeforeImageLimits(DEFAULT_MAX_ROWS, DEFAULT_MAX_BYTES, clobCapacity(dialect));
    }

    /**
     * The known capacity of one content value. {@code IDialect.getMaxStringSize()} is the
     * dialect's declared maximum payload of a single character value; no CLOB-specific
     * ceiling exists in the platform metadata, so this is the conservative known bound.
     */
    public static int clobCapacity(IDialect dialect) {
        if (dialect == null) {
            return DEFAULT_MAX_BYTES;
        }
        int maxStringSize = dialect.getMaxStringSize();
        return maxStringSize > 0 ? maxStringSize : DEFAULT_MAX_BYTES;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public int getMaxBytes() {
        return maxBytes;
    }

    public int getClobCapacityBytes() {
        return clobCapacityBytes;
    }

    /** The effective content ceiling: the stricter of the byte limit and the known capacity. */
    public int contentLimitBytes() {
        return Math.min(maxBytes, clobCapacityBytes);
    }

    public BeforeImageLimits withMaxRows(int maxRows) {
        return new BeforeImageLimits(maxRows, maxBytes, clobCapacityBytes);
    }

    public BeforeImageLimits withMaxBytes(int maxBytes) {
        return new BeforeImageLimits(maxRows, maxBytes, clobCapacityBytes);
    }

    public BeforeImageLimits withClobCapacityBytes(int clobCapacityBytes) {
        return new BeforeImageLimits(maxRows, maxBytes, clobCapacityBytes);
    }

    @Override
    public String toString() {
        return "BeforeImageLimits{maxRows=" + maxRows + ", maxBytes=" + maxBytes
                + ", clobCapacityBytes=" + clobCapacityBytes + '}';
    }
}
