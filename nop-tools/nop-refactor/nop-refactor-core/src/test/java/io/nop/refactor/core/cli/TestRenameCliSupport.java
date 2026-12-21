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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rename CLI's adapter-resolution matrix (plan 2655/WI-R1, adjudication
 * 1; evolved per plan 2658/WI-R2 adjudication 1): selection is id-filtered —
 * exactly one provider with the requested {@code languageId()} passes; zero
 * matches is a structured error listing the available ids; several providers
 * claiming one id is a structured error listing every provider class; zero
 * providers keeps the R1 deployment error naming the missing runtime
 * dependency. The no-id overload keeps the R1 global-exactly-one face and
 * directs multi-provider classpaths at the id filter. The fakes live in
 * core's test scope (pure SPI implementations, zero language-adapter
 * dependency — the reactor-cycle constraint); their ids derive from the
 * class names through the default {@code languageId()}.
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

    /**
     * A distinct class that claims the same id — the same-id duplicate face.
     */
    static final class DuplicateIdResolver extends FakeResolver {
        @Override
        public String languageId() {
            return "fake-resolver";
        }
    }

    @Test
    void exactlyOneProviderPasses() {
        FakeResolver resolver = new FakeResolver();
        assertSame(resolver, RenameCliSupport.resolveResolver(List.of(resolver)));
    }

    @Test
    void idFilteredSelectionPassesTheMatchingProviderAmongMany() {
        FakeResolver resolver = new FakeResolver();
        AnotherFakeResolver another = new AnotherFakeResolver();
        assertSame(another, RenameCliSupport.resolveResolver(List.of(resolver, another),
                another.languageId()));
        assertSame(resolver, RenameCliSupport.resolveResolver(List.of(resolver, another),
                resolver.languageId()));
    }

    @Test
    void languageIdDerivesFromTheClassName() {
        assertEquals("fake-resolver", new FakeResolver().languageId());
        assertEquals("another-fake-resolver", new AnotherFakeResolver().languageId());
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
    void zeroMatchingIdListsTheAvailableIds() {
        FakeResolver resolver = new FakeResolver();
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(List.of(resolver), "java"));
        assertTrue(e.getMessage().contains("no SymbolResolverAdapter provider with "
                + "languageId 'java'"), e.getMessage());
        assertTrue(e.getMessage().contains(resolver.languageId()),
                "the error lists the available ids: " + e.getMessage());
    }

    @Test
    void duplicateIdsIsAStructuredErrorListingAllOfThem() {
        FakeResolver first = new FakeResolver();
        DuplicateIdResolver second = new DuplicateIdResolver();
        String id = first.languageId();
        assertEquals(id, second.languageId(), "the two fakes claim one id");
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(List.of(first, second), id));
        assertTrue(e.getMessage().contains("ambiguous"), e.getMessage());
        assertTrue(e.getMessage().contains(first.getClass().getName())
                        && e.getMessage().contains(second.getClass().getName()),
                "the error lists every provider class: " + e.getMessage());
    }

    @Test
    void noIdOverloadOnMultiProviderClasspathPointsAtTheIdFilter() {
        NopRefactorException e = assertThrows(NopRefactorException.class,
                () -> RenameCliSupport.resolveResolver(
                        List.of(new FakeResolver(), new AnotherFakeResolver())));
        assertTrue(e.getMessage().contains("--language"),
                "the error directs the caller at the id filter: " + e.getMessage());
    }

    @Test
    void spiToLintIdMappingIsExplicitAndFailClosed() {
        assertEquals("java", RenameCliSupport.lintLanguageIdFor("java"));
        assertEquals("xml", RenameCliSupport.lintLanguageIdFor("orm"));
        assertEquals("xml", RenameCliSupport.lintLanguageIdFor(" ORM "));
        assertTrue(RenameCliSupport.lintLanguageIdFor("klingon") == null,
                "an unknown id is unmapped — the CLI rejects it at flag validation");
    }
}
