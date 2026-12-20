package io.nop.code.cli;

import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code symbol find}: paged symbol search over {@link ICodeIndexService#findSymbolsPage}. The
 * payload is the service {@code PageBean<CodeSymbol>} JSON, unchanged (even when nothing matches).
 */
@Command(name = "find", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Find symbols by text, kind and package (paged).")
public class SymbolFindCommand extends AbstractSymbolCommand {
    @Option(names = "--query", paramLabel = "<q>",
            description = "Text matched against the symbol name and qualified name.")
    String query;

    @Option(names = "--kind", paramLabel = "<k,...>", split = ",",
            description = "CodeSymbolKind names (repeatable, comma-separated, case-insensitive).")
    List<String> kinds;

    @Option(names = "--package", paramLabel = "<p>",
            description = "Package prefix filter.")
    String packageName;

    @Option(names = "--offset", paramLabel = "<n>",
            description = "Result offset (>= 0; default: 0).")
    long offset;

    @Option(names = "--limit", paramLabel = "<n>",
            description = "Page size (> 0; default: 20).")
    int limit = 20;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        if (offset < 0) {
            throw CliCommandSupport.usage(spec, "--offset must be >= 0");
        }
        int pageSize = requirePositive("--limit", limit);
        return service.findSymbolsPage(indexId, query, parseKinds(), packageName, offset, pageSize);
    }

    /** Comma-separated and repeated values, case-insensitive, de-duplicated in first-seen order. */
    private List<CodeSymbolKind> parseKinds() {
        if (kinds == null) {
            return null;
        }
        List<CodeSymbolKind> parsed = new ArrayList<>();
        for (String raw : kinds) {
            CodeSymbolKind kind;
            try {
                kind = CodeSymbolKind.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw CliCommandSupport.usage(spec, "Invalid --kind value: '" + raw
                        + "' (expected a CodeSymbolKind name)");
            }
            if (!parsed.contains(kind)) {
                parsed.add(kind);
            }
        }
        return parsed;
    }
}
