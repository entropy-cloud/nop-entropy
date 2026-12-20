package io.nop.code.cli;

import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code symbol refs}: reverse references of one symbol over
 * {@link ICodeIndexService#findReferencedBy}. {@code --kind} is an opaque usage kind string
 * (equality filter owned by the service), not a {@code CodeSymbolKind}.
 */
@Command(name = "refs", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Find who references a symbol.")
public class SymbolRefsCommand extends AbstractSymbolCommand {
    @Option(names = "--qualified-name", required = true, paramLabel = "<qn>",
            description = "Qualified name of the referenced symbol.")
    String qualifiedName;

    @Option(names = "--kind", paramLabel = "<k>",
            description = "Opaque usage kind filter (exact match).")
    String kind;

    @Option(names = "--limit", paramLabel = "<n>",
            description = "Maximum number of references (> 0; default: 50).")
    int limit = 50;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        int max = requirePositive("--limit", limit);
        if (kind != null && kind.trim().isEmpty()) {
            throw CliCommandSupport.usage(spec, "--kind must not be empty");
        }
        return service.findReferencedBy(indexId, qualifiedName, kind, max);
    }
}
