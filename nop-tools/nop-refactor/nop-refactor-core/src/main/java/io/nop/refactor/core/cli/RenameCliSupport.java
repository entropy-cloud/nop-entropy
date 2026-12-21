package io.nop.refactor.core.cli;

import io.nop.refactor.core.NopRefactorException;
import io.nop.refactor.core.symbol.SymbolResolverAdapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;

/**
 * The rename CLI's adapter wiring (plan 2655/WI-R1, adjudication 1; evolved
 * by plan 2658/WI-R2 adjudication 1): the rename face's language semantics
 * arrive through the core {@link SymbolResolverAdapter} SPI — language
 * adapter modules declare their implementations in {@code META-INF/services},
 * so a container-less CLI process discovers them without any IoC wiring.
 *
 * <p>Provider selection (the WI-R2 evolution of the R1 exactly-one rule):
 * once a second adapter lands, the classpath carries several providers, so
 * selection is id-filtered — {@link #resolveResolver(Iterable, String)}
 * keeps the providers whose {@link SymbolResolverAdapter#languageId()}
 * matches the request. Exactly one match passes; zero matches is a
 * structured error listing the available ids; several providers claiming
 * one id is a structured error listing every provider class — never a
 * silent first pick. The zero-provider face keeps the R1 deployment-error
 * message naming the missing runtime dependency. The no-id overloads keep
 * the R1 global-exactly-one semantics for single-provider classpaths and
 * component tests; on a multi-provider classpath they fail closed and point
 * the caller at the id-filtered entry (the CLI's {@code --language}).</p>
 */
public final class RenameCliSupport {

    /**
     * The explicit SPI-languageId → lint-languageId mapping (plan 2658
     * adjudication 3): the SPI id selects the adapter, the lint id names the
     * reparse language. The SPI {@code orm} id has no lint binding — the
     * lint face re-parses XML models through the core {@code xml} binding.
     * An id outside this map is rejected at the CLI flag-validation point
     * (fail-closed), so {@code registry.resolve("orm")} can never be reached.
     */
    private static final Map<String, String> SPI_TO_LINT_LANGUAGE_ID =
            Map.of("java", "java", "orm", "xml");

    private RenameCliSupport() {
    }

    /**
     * The lint language id an SPI language id maps onto (adjudication 3), or
     * null when the id is outside the explicit map (the CLI then rejects it
     * at flag validation — an unknown {@code --language} never reaches the
     * registry).
     */
    public static String lintLanguageIdFor(String spiLanguageId) {
        if (spiLanguageId == null) {
            return null;
        }
        return SPI_TO_LINT_LANGUAGE_ID.get(normalize(spiLanguageId));
    }

    /**
     * Resolves the rename resolver through {@link ServiceLoader} — the
     * production no-id entry (R1 compatibility face: passes only when the
     * classpath carries exactly one provider).
     */
    public static SymbolResolverAdapter resolveResolver() {
        return resolveResolver(ServiceLoader.load(SymbolResolverAdapter.class));
    }

    /**
     * The production id-filtered entry (WI-R2): discovers the providers and
     * selects the one whose {@code languageId()} matches.
     */
    public static SymbolResolverAdapter resolveResolver(String spiLanguageId) {
        return resolveResolver(ServiceLoader.load(SymbolResolverAdapter.class),
                spiLanguageId);
    }

    /**
     * The injection seam (the NopLintCli runFull precedent): the provider
     * iterable rides the argument so the zero-provider and multi-provider
     * faces are component-testable without touching the classpath.
     * R1 global-exactly-one semantics: passes only on a single-provider
     * iterable; a multi-provider classpath is directed to the id-filtered
     * overload (the CLI's {@code --language}).
     */
    public static SymbolResolverAdapter resolveResolver(Iterable<SymbolResolverAdapter> providers) {
        List<SymbolResolverAdapter> found = collect(providers);
        if (found.isEmpty()) {
            throw zeroProviderError();
        }
        if (found.size() > 1) {
            throw new NopRefactorException("ambiguous SymbolResolverAdapter providers ("
                    + found.size() + ") — the classpath carries several language adapters; "
                    + "select one explicitly via --language <id> (ids: "
                    + String.join(", ", idsOf(found)) + ") (fail-closed, never a "
                    + "silent first pick): " + String.join(", ", classNamesOf(found)));
        }
        return found.get(0);
    }

    /**
     * The id-filtered selection (plan 2658 adjudication 1): exactly one
     * provider with the requested {@code languageId()} passes; zero matches
     * is a structured error listing the available ids; several providers
     * claiming one id is a structured error listing every provider class.
     */
    public static SymbolResolverAdapter resolveResolver(Iterable<SymbolResolverAdapter> providers,
                                                        String spiLanguageId) {
        if (spiLanguageId == null || spiLanguageId.isBlank()) {
            throw new NopRefactorException("resolver selection requires a non-blank "
                    + "SPI language id (the CLI's --language; fail-closed)");
        }
        String requested = normalize(spiLanguageId);
        List<SymbolResolverAdapter> found = collect(providers);
        if (found.isEmpty()) {
            throw zeroProviderError();
        }
        List<SymbolResolverAdapter> matched = new ArrayList<>();
        for (SymbolResolverAdapter provider : found) {
            if (requested.equals(normalize(provider.languageId()))) {
                matched.add(provider);
            }
        }
        if (matched.size() == 1) {
            return matched.get(0);
        }
        if (matched.isEmpty()) {
            throw new NopRefactorException("no SymbolResolverAdapter provider with "
                    + "languageId '" + requested + "' on the classpath — available ids: ["
                    + String.join(", ", idsOf(found)) + "] (add the matching language "
                    + "adapter runtime dependency or fix --language; fail-closed, never "
                    + "a silent empty result)");
        }
        throw new NopRefactorException("ambiguous SymbolResolverAdapter providers for "
                + "languageId '" + requested + "' (" + matched.size()
                + ") — exactly one adapter must claim an id: "
                + String.join(", ", classNamesOf(matched))
                + " (fail-closed, never a silent first pick)");
    }

    private static List<SymbolResolverAdapter> collect(Iterable<SymbolResolverAdapter> providers) {
        List<SymbolResolverAdapter> found = new ArrayList<>();
        for (SymbolResolverAdapter provider : providers) {
            found.add(provider);
        }
        return found;
    }

    private static NopRefactorException zeroProviderError() {
        return new NopRefactorException("no SymbolResolverAdapter provider on the "
                + "classpath — the rename face cannot resolve symbols without its "
                + "language adapter (add the nop-refactor-java runtime dependency; "
                + "a missing adapter is a deployment error, never a silent empty "
                + "result)");
    }

    private static List<String> idsOf(List<SymbolResolverAdapter> providers) {
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (SymbolResolverAdapter provider : providers) {
            seen.putIfAbsent(normalize(provider.languageId()), Boolean.TRUE);
        }
        return new ArrayList<>(seen.keySet());
    }

    private static List<String> classNamesOf(List<SymbolResolverAdapter> providers) {
        List<String> names = new ArrayList<>();
        for (SymbolResolverAdapter provider : providers) {
            names.add(provider.getClass().getName());
        }
        return names;
    }

    private static String normalize(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }
}
