package io.nop.code.cli;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.TypeConversionException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * {@code graph} command (design §3.3/§3.4/§3.5): a thin adapter over
 * {@link ICodeIndexService#exportGraph(String, String, boolean)}. The CLI owns option parsing,
 * enum and range validation, indexId checks, stdout/stderr routing and exit-code mapping only; it
 * never assembles the call graph, runs community detection or formats the document itself.
 */
@Command(name = "graph", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Export the call graph of an index as JSON, GraphML or Mermaid.")
public class GraphCommand implements Callable<Integer> {
    /** Accepted {@code --format} values; the service receives the canonical upper-case name. */
    enum Format {
        JSON, GRAPHML, MERMAID;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Case-insensitive format conversion: an invalid value is a parse error (exit 2). */
    static final class FormatConverter implements ITypeConverter<Format> {
        @Override
        public Format convert(String value) {
            try {
                return Format.valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new TypeConversionException("Invalid format '" + value
                        + "': expected json, graphml or mermaid (case-insensitive)");
            }
        }
    }

    @Spec
    CommandSpec spec;

    @Option(names = "--index-id", required = true, paramLabel = "<id>",
            description = "Index id to export.")
    String indexId;

    @Option(names = "--format", paramLabel = "<json|graphml|mermaid>",
            converter = FormatConverter.class,
            description = "Document format (case-insensitive; default: json).")
    Format format = Format.JSON;

    @Option(names = "--community-view",
            description = "Aggregate the graph into detected communities.")
    boolean communityView;

    @Option(names = "--out", paramLabel = "<file>",
            description = "Write the document to this file instead of stdout.")
    String out;

    @Option(names = "--force", description = "Overwrite an existing --out file.")
    boolean force;

    private ICodeIndexService codeIndexService;

    /**
     * Production resolution is from the container; unit tests inject a fake through
     * {@link #setCodeIndexService(ICodeIndexService)}.
     */
    ICodeIndexService codeIndexService() {
        if (codeIndexService == null) {
            codeIndexService = BeanContainer.instance().getBeanByType(ICodeIndexService.class);
            if (codeIndexService == null) {
                throw new IllegalStateException("ICodeIndexService bean is not available");
            }
        }
        return codeIndexService;
    }

    void setCodeIndexService(ICodeIndexService codeIndexService) {
        this.codeIndexService = codeIndexService;
    }

    @Override
    public Integer call() {
        if (force && out == null) {
            throw CliCommandSupport.usage(spec, "--force is only valid with --out");
        }
        String id = CliCommandSupport.requireValidIndexId(spec, indexId);
        CliCommandSupport.requireIndexExists(codeIndexService(), id);

        String document = codeIndexService().exportGraph(id, format.name(), communityView);
        if (document == null) {
            throw new IllegalStateException("ICodeIndexService.exportGraph() returned null");
        }

        if (out != null) {
            writeOut(document, id);
        } else {
            CliCommandSupport.writeDocumentLine(spec, document);
        }
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    private void writeOut(String document, String id) {
        Path target = Path.of(out).toAbsolutePath().normalize();
        byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
        CliCommandSupport.writeOutputFile(target, bytes, force);

        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("indexId", id);
        receipt.put("format", format.id());
        receipt.put("path", target.toString());
        receipt.put("bytes", bytes.length);
        CliCommandSupport.writePayload(spec, receipt);
    }
}
