/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.sdk;

import io.nop.api.core.exceptions.ErrorCode;

import java.util.Objects;

/**
 * Typed {@link UnsupportedOperationException} of the migration SDK: the requested platform
 * abstraction is not available in the current migration runtime.
 *
 * <p>It carries the {@link ErrorCode} so callers can branch on the failure the same way they
 * do for {@code NopException}, while the exception type stays the one the SDK contract
 * declares.</p>
 */
public class MigrationSdkUnsupportedException extends UnsupportedOperationException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode errorCode;

    public MigrationSdkUnsupportedException(ErrorCode errorCode, String detail) {
        super(Objects.requireNonNull(errorCode, "errorCode").getErrorCode()
                + (detail == null || detail.isEmpty() ? "" : ": " + detail));
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
