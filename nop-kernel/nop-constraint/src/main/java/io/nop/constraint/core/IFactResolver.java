/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Read-only runtime fact source; {@code FactCall}/{@code FactBool} are the only AST nodes that
 * reach it (design {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 4.4). A
 * missing fact returns {@link FactResult#missing()}, which the engine maps to UNKNOWN — never to a
 * false value.
 *
 * <p>The synchronous {@link #resolve} entry is used by {@code ConstraintEngine.validate}, which
 * never blocks: a {@link FactResult.Status#PENDING} answer maps to UNKNOWN. The asynchronous entry
 * {@link #resolveAsync} is used by {@code ConstraintEngine.validateAsync} to await pending facts.
 * The resolver owns its own timeout behaviour (an engine-side {@code FactResult.timeout()}); the
 * engine's validation timeout budget does not bound resolver calls.</p>
 */
public interface IFactResolver {

    /**
     * Resolves the named fact synchronously with the given call arguments.
     */
    FactResult resolve(String name, List<Object> args);

    /**
     * Resolves the named fact asynchronously. The default bridges to the synchronous entry;
     * asynchronous fact providers override this method and return a stage that completes with the
     * eventual {@link FactResult}.
     */
    default CompletionStage<FactResult> resolveAsync(String name, List<Object> args) {
        return CompletableFuture.completedFuture(resolve(name, args));
    }
}
