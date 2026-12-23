package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.xlang.xmeta.SchemaLoader;
import io.nop.xlang.xdsl.XDslKeys;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * N12.2 (plan 43): offline xdef validation for development XML artifacts. Per file: parse to
 * {@link XNode}, read the {@code x:schema} attribute, load the xdef through the platform xlang
 * API ({@link SchemaLoader}) and validate. No validation logic is replicated here — the command
 * only adapts: file reading, stdout payload, diagnostics and exit-code mapping.
 */
@CommandLine.Command(name = "validate", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Validate XML files offline against the xdef referenced by their x:schema attribute.")
public class ValidateCommand implements Callable<Integer> {
    @Spec
    CommandSpec spec;

    @CommandLine.Option(names = "--files", split = ",", paramLabel = "<file>",
            description = "Comma separated XML files to validate (relative or absolute paths).")
    List<String> files;

    @CommandLine.Option(names = "--format", defaultValue = "json", paramLabel = "<json|text>",
            description = "Output format: json (default) or text.")
    String format;

    @Override
    public Integer call() {
        if (files == null || files.isEmpty()) {
            throw CliCommandSupport.usage(spec, "Missing required option: '--files'");
        }
        boolean text;
        if ("json".equals(format)) {
            text = false;
        } else if ("text".equals(format)) {
            text = true;
        } else {
            throw CliCommandSupport.usage(spec, "Invalid --format value: '" + format
                    + "' (expected json or text)");
        }

        PrintWriter err = spec.commandLine().getErr();
        List<Map<String, Object>> results = new ArrayList<>();
        boolean allValid = true;
        for (String fileName : files) {
            Map<String, Object> result = validateOne(fileName.trim());
            results.add(result);
            if (!Boolean.TRUE.equals(result.get("valid"))) {
                allValid = false;
            }
        }

        if (text) {
            writeText(results);
        } else {
            CliCommandSupport.writePayload(spec, results);
        }
        return allValid ? NopCodeCliMain.EXIT_SUCCESS : NopCodeCliMain.EXIT_FAILURE;
    }

    /**
     * Missing file, unreadable XML or a missing {@code x:schema} attribute are explicit command
     * failures (NopException → exit 1 through {@link NopCodeCliExceptionHandler}); a schema
     * violation produces a per-file result and does not abort the remaining files.
     */
    private Map<String, Object> validateOne(String fileName) {
        Path path = resolvePath(fileName);
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_VALIDATE_FILE_NOT_FOUND)
                    .param("path", path);
        }

        String content;
        try {
            content = Files.readString(path);
        } catch (java.io.IOException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_VALIDATE_FILE_NOT_READABLE, e)
                    .param("path", path);
        }

        SourceLocation loc = SourceLocation.fromPath(path.toString());
        XNode node = parse(loc, content, path);

        String schema = node.attrText(XDslKeys.DEFAULT.SCHEMA);
        if (StringHelper.isEmpty(schema)) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_VALIDATE_NO_SCHEMA)
                    .param("path", path);
        }

        IXDefinition xdef = SchemaLoader.loadXDefinition(schema);
        try {
            SchemaLoader.validateNode(node, xdef.getRootNode(), true);
        } catch (NopException e) {
            return violationResult(fileName, loc, e);
        }
        return validResult(fileName);
    }

    private Path resolvePath(String fileName) {
        try {
            return Path.of(fileName).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_INVALID_PATH, e).param("path", fileName);
        }
    }

    private XNode parse(SourceLocation loc, String content, Path path) {
        try {
            return XNodeParser.instance().parseFromText(loc, content);
        } catch (NopException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_VALIDATE_XML_PARSE_FAIL, e)
                    .param("path", path);
        }
    }

    private Map<String, Object> validResult(String fileName) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("file", fileName);
        result.put("valid", true);
        result.put("violations", List.of());
        return result;
    }

    private Map<String, Object> violationResult(String fileName, SourceLocation loc, NopException e) {
        SourceLocation errorLoc = e.getErrorLocation() != null ? e.getErrorLocation() : loc;

        Map<String, Object> violation = new LinkedHashMap<>();
        violation.put("location", String.valueOf(errorLoc));
        violation.put("message", CliCommandSupport.oneLine(e));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("file", fileName);
        result.put("valid", false);
        result.put("violations", List.of(violation));
        return result;
    }

    private void writeText(List<Map<String, Object>> results) {
        PrintWriter out = spec.commandLine().getOut();
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> result : results) {
            sb.append(result.get("valid")).append(' ').append(result.get("file")).append('\n');
            Object violations = result.get("violations");
            if (violations instanceof List<?> list) {
                for (Object item : list) {
                    Map<?, ?> violation = (Map<?, ?>) item;
                    sb.append("  ").append(violation.get("location")).append(": ")
                            .append(violation.get("message")).append('\n');
                }
            }
        }
        out.print(sb);
        out.flush();
    }
}
