package io.nop.code.cli;

import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code symbol get}: exactly one of {@code --id} / {@code --qualified-name} selects the symbol.
 * A miss returns the service null, written as the {@code null} payload with exit code 0.
 */
@Command(name = "get", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Get one symbol by id or qualified name.")
public class SymbolGetCommand extends AbstractSymbolCommand {
    @Option(names = "--id", paramLabel = "<symbolId>",
            description = "Symbol id (mutually exclusive with --qualified-name).")
    String id;

    @Option(names = "--qualified-name", paramLabel = "<qn>",
            description = "Qualified name (mutually exclusive with --id).")
    String qualifiedName;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        boolean hasId = id != null && !id.isEmpty();
        boolean hasQualifiedName = qualifiedName != null && !qualifiedName.isEmpty();
        if (hasId == hasQualifiedName) {
            throw CliCommandSupport.usage(spec,
                    "Exactly one of --id or --qualified-name is required");
        }
        return hasId
                ? service.getSymbolById(indexId, id)
                : service.findSymbolByQualifiedName(indexId, qualifiedName);
    }
}
