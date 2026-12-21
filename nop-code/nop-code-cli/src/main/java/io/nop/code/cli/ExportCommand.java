package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.graph.ICodeIndexExporter;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static io.nop.code.service.NopCodeErrors.ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_PATH;

/**
 * {@code export} command (design §3.3/§3.4): a thin adapter over {@link ICodeIndexExporter}.
 * The collection list, row serialization and split manifest/NDJSON all come from the exporter;
 * the CLI only parses options, validates input, routes stdout/stderr and maps exit codes.
 */
@Command(name = "export", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Export a code index as a single JSON document, split NDJSON artifacts, or a file.")
public class ExportCommand implements Callable<Integer> {
    @Spec
    CommandSpec spec;

    @Option(names = "--index-id", required = true, paramLabel = "<id>",
            description = "Index id to export.")
    String indexId;

    @Option(names = "--collections", paramLabel = "<c,...>",
            description = "Comma-separated collection names (default: all).")
    String collections;

    @Option(names = "--split",
            description = "Write NDJSON artifacts plus manifest.json under the artifact root.")
    boolean split;

    @Option(names = "--debug", description = "Include parser intermediate fields (files/symbols).")
    boolean debug;

    @Option(names = "--skip-semantic-edges", description = "Do not export semantic edges.")
    boolean skipSemanticEdges;

    @Option(names = "--out", paramLabel = "<file>",
            description = "Write the single JSON document to this file.")
    String out;

    @Option(names = "--force", description = "Overwrite an existing --out file.")
    boolean force;

    private ICodeIndexExporter exporter;
    private ICodeIndexService codeIndexService;

    /**
     * Production resolution is from the container; unit tests inject fakes through the setters.
     */
    ICodeIndexExporter exporter() {
        if (exporter == null) {
            exporter = BeanContainer.instance().getBeanByType(ICodeIndexExporter.class);
            if (exporter == null) {
                throw new IllegalStateException("ICodeIndexExporter bean is not available");
            }
        }
        return exporter;
    }

    void setExporter(ICodeIndexExporter exporter) {
        this.exporter = exporter;
    }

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
        validateFlags();
        String id = CliCommandSupport.requireValidIndexId(spec, indexId);
        CliCommandSupport.requireIndexExists(codeIndexService(), id);

        ExportOptions options = new ExportOptions();
        options.setCollections(parseCollections());
        options.setSplit(split);
        options.setDebug(debug);
        options.setIncludeSemanticEdges(!skipSemanticEdges);

        ExportResultDTO result;
        try {
            result = exporter().exportIndex(id, options);
        } catch (NopException e) {
            if (ERR_CODE_EXPORT_PAYLOAD_TOO_LARGE.getErrorCode().equals(e.getErrorCode())) {
                PrintWriter err = spec.commandLine().getErr();
                err.println("nop-code: hint: the single JSON export exceeds "
                        + "nop.code.export.single-json-max-bytes; rerun with --split to write NDJSON artifacts");
                err.flush();
            }
            throw e;
        }
        if (result == null) {
            throw new IllegalStateException("ICodeIndexExporter.exportIndex() returned null");
        }

        if (split) {
            writeSplitReceipt(result);
        } else if (out != null) {
            writeOutReceipt(result);
        } else {
            String singleJson = result.getSingleJson();
            if (singleJson == null) {
                throw new IllegalStateException(
                        "ICodeIndexExporter returned no singleJson for a non-split export");
            }
            CliCommandSupport.writeRawLine(spec, singleJson);
        }
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    private void validateFlags() {
        if (split && out != null) {
            throw CliCommandSupport.usage(spec, "--split and --out are mutually exclusive");
        }
        if (force && out == null) {
            throw CliCommandSupport.usage(spec, "--force is only valid with --out");
        }
    }

    /**
     * Comma-separated collection names, trimmed per token. Empty tokens are usage errors; duplicates
     * are removed. Unknown names are not judged here: the exporter owns the collection list and
     * raises {@code nop.err.code.export-unknown-collection} (exit 1).
     */
    private List<String> parseCollections() {
        if (collections == null) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (String token : collections.split(",", -1)) {
            String name = token.trim();
            if (name.isEmpty()) {
                throw CliCommandSupport.usage(spec, "--collections contains an empty collection name");
            }
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        return names;
    }

    private void writeSplitReceipt(ExportResultDTO result) {
        String artifactDir = result.getArtifactDir();
        if (artifactDir == null) {
            throw new IllegalStateException("ICodeIndexExporter returned no artifactDir for a split export");
        }
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("indexId", indexId);
        receipt.put("formatVersion", result.getFormatVersion());
        receipt.put("artifactDir", artifactDir);
        receipt.put("manifestPath", Path.of(artifactDir).resolve("manifest.json").toString());
        CliCommandSupport.writePayload(spec, receipt);
    }

    private void writeOutReceipt(ExportResultDTO result) {
        String singleJson = result.getSingleJson();
        if (singleJson == null) {
            throw new IllegalStateException("ICodeIndexExporter returned no singleJson for --out");
        }
        Path target;
        try {
            target = Path.of(out).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_INVALID_PATH, e).param("path", out);
        }
        byte[] bytes = singleJson.getBytes(StandardCharsets.UTF_8);
        CliCommandSupport.writeOutputFile(target, bytes, force);

        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("indexId", indexId);
        receipt.put("formatVersion", result.getFormatVersion());
        receipt.put("path", target.toString());
        receipt.put("bytes", bytes.length);
        CliCommandSupport.writePayload(spec, receipt);
    }
}
