package io.nop.code.cli;

import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code symbol type-hierarchy}: super/sub type traversal over
 * {@link ICodeIndexService#getTypeHierarchy}. The service compares the lower-case direction
 * string, so the CLI normalizes case-insensitively before forwarding.
 */
@Command(name = "type-hierarchy", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Show the super/sub type hierarchy of a symbol.")
public class SymbolTypeHierarchyCommand extends AbstractSymbolCommand {
    @Option(names = "--qualified-name", required = true, paramLabel = "<qn>",
            description = "Qualified name of the type.")
    String qualifiedName;

    @Option(names = "--direction", paramLabel = "<super|sub|both>",
            description = "Traversal direction (case-insensitive; default: both).")
    String direction = "both";

    @Option(names = "--max-depth", paramLabel = "<n>",
            description = "Maximum traversal depth (> 0; default: 5).")
    int maxDepth = 5;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        String normalized = normalizeDirection("--direction", direction, "super", "sub", "both");
        int depth = requirePositive("--max-depth", maxDepth);
        return service.getTypeHierarchy(indexId, qualifiedName, normalized, depth);
    }
}
