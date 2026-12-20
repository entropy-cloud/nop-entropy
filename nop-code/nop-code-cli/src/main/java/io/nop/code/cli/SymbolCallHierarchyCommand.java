package io.nop.code.cli;

import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code symbol call-hierarchy}: caller/callee traversal over
 * {@link ICodeIndexService#getCallHierarchy}. The service compares the lower-case direction
 * string, so the CLI normalizes case-insensitively before forwarding.
 */
@Command(name = "call-hierarchy", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Show the caller/callee hierarchy of a symbol.")
public class SymbolCallHierarchyCommand extends AbstractSymbolCommand {
    @Option(names = "--qualified-name", required = true, paramLabel = "<qn>",
            description = "Qualified name of the method.")
    String qualifiedName;

    @Option(names = "--direction", paramLabel = "<incoming|outgoing|both>",
            description = "Traversal direction (case-insensitive; default: both).")
    String direction = "both";

    @Option(names = "--max-depth", paramLabel = "<n>",
            description = "Maximum traversal depth (> 0; default: 3).")
    int maxDepth = 3;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        String normalized = normalizeDirection("--direction", direction, "incoming", "outgoing", "both");
        int depth = requirePositive("--max-depth", maxDepth);
        return service.getCallHierarchy(indexId, qualifiedName, normalized, depth);
    }
}
