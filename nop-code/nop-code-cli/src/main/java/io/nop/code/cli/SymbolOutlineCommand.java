package io.nop.code.cli;

import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code symbol outline}: the structure of one indexed file over
 * {@link ICodeIndexService#getFileOutline}. {@code --file} is the stored path text exactly as the
 * index persisted it; the CLI does not absolutize or prefix-match it.
 */
@Command(name = "outline", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Show the symbol outline of one indexed file.")
public class SymbolOutlineCommand extends AbstractSymbolCommand {
    @Option(names = "--file", required = true, paramLabel = "<path>",
            description = "Stored file path (as returned by export files[].filePath).")
    String file;

    @Override
    Object query(ICodeIndexService service, String indexId) {
        return service.getFileOutline(indexId, file);
    }
}
