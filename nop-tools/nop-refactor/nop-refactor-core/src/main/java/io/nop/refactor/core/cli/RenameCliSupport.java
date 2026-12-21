package io.nop.refactor.core.cli;

import io.nop.refactor.core.NopRefactorException;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

/**
 * The rename CLI's adapter wiring (plan 2655/WI-R1, adjudication 1): the
 * rename face's language semantics arrive through the core
 * {@link SymbolResolverAdapter} SPI — {@code nop-refactor-java} declares its
 * implementation in {@code META-INF/services}, so a container-less CLI
 * process discovers the same {@code JavaSymbolResolverAdapter} class the
 * GraphQL face gets through its IoC bean (same source, different discovery
 * channel). Fail-closed on the provider count: exactly one provider passes;
 * zero providers is a structured error naming the missing
 * {@code nop-refactor-java} runtime dependency (never a silent empty
 * result); more than one is a structured error listing every provider class
 * (never a silent first pick).
 */
public final class RenameCliSupport {

    private RenameCliSupport() {
    }

    /**
     * Resolves the rename resolver through {@link ServiceLoader} — the
     * production entry.
     */
    public static SymbolResolverAdapter resolveResolver() {
        return resolveResolver(ServiceLoader.load(SymbolResolverAdapter.class));
    }

    /**
     * The injection seam (the NopLintCli runFull precedent): the provider
     * iterable rides the argument so the zero-provider and multi-provider
     * faces are component-testable without touching the classpath.
     */
    public static SymbolResolverAdapter resolveResolver(Iterable<SymbolResolverAdapter> providers) {
        List<SymbolResolverAdapter> found = new ArrayList<>();
        List<String> classNames = new ArrayList<>();
        for (SymbolResolverAdapter provider : providers) {
            found.add(provider);
            classNames.add(provider.getClass().getName());
        }
        if (found.isEmpty()) {
            throw new NopRefactorException("no SymbolResolverAdapter provider on the "
                    + "classpath — the rename face cannot resolve symbols without its "
                    + "language adapter (add the nop-refactor-java runtime dependency; "
                    + "a missing adapter is a deployment error, never a silent empty "
                    + "result)");
        }
        if (found.size() > 1) {
            throw new NopRefactorException("ambiguous SymbolResolverAdapter providers ("
                    + found.size() + ") — exactly one language adapter must be registered "
                    + "via META-INF/services: " + String.join(", ", classNames)
                    + " (fail-closed, never a silent first pick)");
        }
        return found.get(0);
    }
}
