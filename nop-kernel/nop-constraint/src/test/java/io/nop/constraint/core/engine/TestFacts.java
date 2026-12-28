/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.FactResult;
import io.nop.constraint.core.IFactResolver;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static io.nop.constraint.core.engine.EngineTestSupport.assertSatisfied;
import static io.nop.constraint.core.engine.EngineTestSupport.assertUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.contextWithFacts;
import static io.nop.constraint.core.engine.EngineTestSupport.model;
import static io.nop.constraint.core.engine.EngineTestSupport.unknownRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FactCall/FactBool status mapping (all non-VALUE statuses map to UNKNOWN; the synchronous entry
 * never blocks on PENDING) and the validateAsync entry awaiting asynchronous facts.
 */
public class TestFacts {

    private static io.nop.constraint.model.BoolExpr factBool(String name) {
        return ConstraintModelBuilder.factBool(name, List.of());
    }

    private static io.nop.constraint.model.ConstraintRule checkFact(String name) {
        return ConstraintModelBuilder.check(factBool(name));
    }

    private static io.nop.constraint.model.ConstraintRule checkFactValue() {
        // FactCall in value position compared to its expected result
        return ConstraintModelBuilder.check(ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.EQ, ConstraintModelBuilder.factCall("answer", List.of(),
                        io.nop.constraint.model.TypeRef.of("int")), ConstraintModelBuilder.lit(42L)));
    }

    private void assertUnknownForStatus(FactResult factResult) {
        IFactResolver resolver = (name, args) -> factResult;
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(checkFact("f")), contextWithFacts(resolver));
        assertUnknown(result);
        assertTrue(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.fact.unknown")),
                () -> "expected a fact UNKNOWN diagnostic for " + factResult.status());
    }

    @Test
    public void testAllNonValueStatusesMapToUnknown() {
        assertUnknownForStatus(FactResult.missing());
        assertUnknownForStatus(FactResult.error());
        assertUnknownForStatus(FactResult.pending());
        assertUnknownForStatus(FactResult.timeout());
        assertUnknownForStatus(FactResult.cancelled());
    }

    @Test
    public void testValueFactSatisfiesCheck() {
        IFactResolver resolver = (name, args) -> FactResult.value(Boolean.TRUE);
        assertSatisfied(io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(checkFact("f")), contextWithFacts(resolver)));
    }

    @Test
    public void testFactCallValuePosition() {
        IFactResolver resolver = (name, args) -> FactResult.value(42L);
        assertSatisfied(io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(checkFactValue()), contextWithFacts(resolver)));
    }

    @Test
    public void testNoResolverConfiguredIsUnknown() {
        assertUnknown(io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(checkFact("f")), EngineTestSupport.context()));
    }

    @Test
    public void testMissingArgValueIsUnknownWithoutCallingResolver() {
        // an UNKNOWN argument short-circuits the fact call
        IFactResolver resolver = (name, args) -> {
            throw new IllegalStateException("resolver must not be called with an unknown argument");
        };
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(ConstraintModelBuilder.check(ConstraintModelBuilder.factBool("farg", List.of(
                        ConstraintModelBuilder.factCall("unknown", List.of(),
                                io.nop.constraint.model.TypeRef.DYNAMIC))))),
                contextWithFacts(resolver));
        assertUnknown(result);
    }

    @Test
    public void testValidateAsyncAwaitsAsyncFact() {
        CompletableFuture<FactResult> stage = new CompletableFuture<>();
        IFactResolver asyncResolver = new IFactResolver() {
            @Override
            public FactResult resolve(String name, List<Object> args) {
                // synchronous entry sees a pending fact and must not block on it
                return FactResult.pending();
            }

            @Override
            public java.util.concurrent.CompletionStage<FactResult> resolveAsync(String name,
                                                                                 List<Object> args) {
                return stage;
            }
        };
        io.nop.constraint.model.ConstraintRule rule = unknownRule();

        // synchronous entry: PENDING -> UNKNOWN
        ConstraintResult sync = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(rule), contextWithFacts(asyncResolver));
        assertUnknown(sync);

        // async entry: awaits the stage, then VALUE -> SATISFIED
        CompletableFuture<ConstraintResult> future = io.nop.constraint.core.engine.ConstraintEngine
                .validateAsync(null, model(rule), contextWithFacts(asyncResolver))
                .toCompletableFuture();
        stage.complete(FactResult.value(Boolean.TRUE));
        ConstraintResult async = future.join();
        assertSatisfied(async);
    }

    @Test
    public void testValidateAsyncDefaultsToSyncResolver() {
        IFactResolver resolver = (name, args) -> FactResult.value(Boolean.TRUE);
        CompletableFuture<ConstraintResult> future = io.nop.constraint.core.engine.ConstraintEngine
                .validateAsync(null, model(checkFact("f")), contextWithFacts(resolver))
                .toCompletableFuture();
        assertSatisfied(future.join());
    }

    @Test
    public void testAsyncStageFailureMapsToUnknown() {
        IFactResolver resolver = new IFactResolver() {
            @Override
            public FactResult resolve(String name, List<Object> args) {
                return FactResult.pending();
            }

            @Override
            public java.util.concurrent.CompletionStage<FactResult> resolveAsync(String name,
                                                                                 List<Object> args) {
                CompletableFuture<FactResult> failed = new CompletableFuture<>();
                failed.completeExceptionally(new IllegalStateException("fact service down"));
                return failed;
            }
        };
        CompletableFuture<ConstraintResult> future = io.nop.constraint.core.engine.ConstraintEngine
                .validateAsync(null, model(checkFact("f")), contextWithFacts(resolver))
                .toCompletableFuture();
        assertUnknown(future.join());
    }

    @Test
    public void testResolverThrowingMapsToUnknown() {
        IFactResolver resolver = (name, args) -> {
            throw new IllegalStateException("resolver exploded");
        };
        assertUnknown(io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                model(checkFact("f")), contextWithFacts(resolver)));
    }
}
