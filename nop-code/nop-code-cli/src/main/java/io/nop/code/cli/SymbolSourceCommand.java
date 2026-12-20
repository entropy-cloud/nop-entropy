package io.nop.code.cli;

import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code symbol source}: source text of one symbol over
 * {@link ICodeIndexService#showSymbolSource}; {@code --no-body} asks for the signature only.
 */
@Command(name = "source", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Show the source of one symbol.")
public class SymbolSourceCommand extends AbstractSymbolCommand {
    @Option(names = "--qualified-name", required = true, paramLabel = "<qn>",
            description = "Qualified name of the symbol.")
    String qualifiedName;

    @Option(names = "--no-body", description = "Return the signature only, without the body.")
    boolean noBody;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        return service.showSymbolSource(indexId, qualifiedName, !noBody);
    }
}
