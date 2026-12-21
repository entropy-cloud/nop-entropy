/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.http.api.server.IHttpServerContext;
import io.nop.http.api.server.IHttpServerFilter;
import io.nop.api.core.util.IOrdered;

import jakarta.inject.Inject;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Workbench static assets must revalidate on every load: the UI is updated in
 * place (no content-hash filenames), so Quarkus's default immutable long cache
 * would pin visitors to a broken script after an in-place fix (observed in
 * T2b/T3). Serves {@code Cache-Control: no-cache} for {@code /api-workbench/*}
 * responses; ETag/Last-Modified revalidation (304) keeps it cheap.
 */
public class ApiWorkbenchCacheFilter implements IHttpServerFilter {
    static final String PATH_PREFIX = "/api-workbench/";

    @Override
    public int order() {
        return IOrdered.NORMAL_PRIORITY - 40;
    }

    @Override
    public CompletionStage<Void> filterAsync(IHttpServerContext context, Supplier<CompletionStage<Void>> next) {
        if (context.getRequestPath().startsWith(PATH_PREFIX))
            context.setResponseHeader("Cache-Control", "no-cache");
        return next.get();
    }
}
