package io.nop.refactor.core.cli;

import io.nop.refactor.core.NopRefactorException;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.DeclarationIndex;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.Resolution;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SourceFile;
import io.nop.refactor.core.symbol.SymbolResolverAdapter.SymbolTarget;
import io.nop.refactor.core.symbol.RenameResolution;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rename CLI's adapter-resolution matrix (plan 2655/WI-R1, adjudication
 * 1): exactly one SPI provider passes; zero providers is a structured error
 * naming the missing nop-refactor-java runtime dependency; more than one is
 * a structured error listing every provider class — never a silent first
 * pick. The fakes live in core's test scope (pure SPI implementations, zero
 * nop-refactor-java dependency — the reactor-cycle constraint).
 */
public class TestRenameCliSupport {

    static class FakeResolver implements SymbolResolverAdapter {
        @Override
        public DeclarationIndex buildIndex(List<SourceFile> files) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Resolution resolveReference(DeclarationIndex index, SymbolTarget target) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RenameResolution renameResolution(DeclarationIndex index, SymbolTarget target,
                                                 String newName) {
            throw new UnsupportedOperationException();
        }
    }

    static final class AnotherFakeResolver extends FakeResolver {
    }

    @Test
    void exactlyOneProviderPasses() {
        FakeResolver resolver = new FakeResolver();
        assertSame(resolver, RenameCliSupport.resolveResolver(List.of(resolver)));
    }

    @Test
    void zeroProvidersIsAStructuredErrorNamingTheRuntimeDependency() {
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(List.of()));
        assertTrue(e.getMessage().contains("nop-refactor-java"),
                "the error names the missing runtime dependency: " + e.getMessage());
        assertTrue(e.getMessage().contains("SymbolResolverAdapter"), e.getMessage());
    }

    @Test
    void multipleProvidersIsAStructuredErrorListingAllOfThem() {
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(
                        List.of(new FakeResolver(), new AnotherFakeResolver())));
        assertTrue(e.getMessage().contains(FakeResolver.class.getName()),
                "the error lists every provider class: " + e.getMessage());
        assertTrue(e.getMessage().contains(AnotherFakeResolver.class.getName()),
                e.getMessage());
    }
}
