package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.code.api.dto.IndexStatsDTO;
import io.nop.code.service.api.ICodeIndexService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_PATH;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_PROJECT_NOT_DIRECTORY;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_PROJECT_NOT_FOUND;

/**
 * {@code index} command: exactly one of the four modes {@code --project} / {@code --list} /
 * {@code --stats} / {@code --delete} (design §3.3). The command only adapts: parameter validation,
 * path and indexId checks, stdout/stderr routing and exit-code mapping.
 */
@Command(name = "index", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Build, list, inspect or delete a code index.")
public class IndexCommand implements Callable<Integer> {
    @Spec
    CommandSpec spec;

    @Option(names = "--project", paramLabel = "<dir>",
            description = "Build the index for this project directory.")
    String project;

    @Option(names = "--index-id", paramLabel = "<id>",
            description = "Index id (default: derived from the project path).")
    String indexId;

    @Option(names = "--file-pattern", paramLabel = "<glob>",
            description = "Only index files matching this glob (default: registered language extensions).")
    String filePattern;

    @Option(names = "--no-metrics", description = "Skip graph metric materialization after indexing.")
    boolean noMetrics;

    @Option(names = "--list", description = "List all index ids.")
    boolean list;

    @Option(names = "--stats", description = "Show stats for --index-id.")
    boolean stats;

    @Option(names = "--delete", description = "Delete --index-id.")
    boolean delete;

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
        Mode mode = resolveMode();
        return switch (mode) {
            case PROJECT -> runProject();
            case LIST -> runList();
            case STATS -> runStats();
            case DELETE -> runDelete();
        };
    }

    // ===== mode matrix =====

    private enum Mode {PROJECT, LIST, STATS, DELETE}

    private Mode resolveMode() {
        int modes = (project != null ? 1 : 0) + (list ? 1 : 0) + (stats ? 1 : 0) + (delete ? 1 : 0);
        if (modes == 0) {
            throw CliCommandSupport.usage(spec, "Exactly one of --project, --list, --stats, --delete is required");
        }
        if (modes > 1) {
            throw CliCommandSupport.usage(spec,
                    "Options --project, --list, --stats, --delete are mutually exclusive");
        }
        if (list) {
            if (indexId != null) {
                throw CliCommandSupport.usage(spec, "--index-id cannot be used with --list");
            }
            rejectProjectOnlyOptions();
            return Mode.LIST;
        }
        if (stats || delete) {
            if (indexId == null) {
                throw CliCommandSupport.usage(spec, "Missing required option: '--index-id'");
            }
            rejectProjectOnlyOptions();
            return stats ? Mode.STATS : Mode.DELETE;
        }
        return Mode.PROJECT;
    }

    private void rejectProjectOnlyOptions() {
        if (filePattern != null) {
            throw CliCommandSupport.usage(spec, "--file-pattern is only valid with --project");
        }
        if (noMetrics) {
            throw CliCommandSupport.usage(spec, "--no-metrics is only valid with --project");
        }
    }

    // ===== modes =====

    private int runProject() {
        Path projectPath = resolveProjectPath();
        String id = indexId != null
                ? CliCommandSupport.requireValidIndexId(spec, indexId)
                : IndexIdSupport.derive(projectPath);

        int fileCount = codeIndexService().indexDirectory(id, projectPath.toString(), filePattern);

        String metrics = "skipped";
        if (!noMetrics) {
            try {
                codeIndexService().materializeGraphMetrics(id);
                metrics = "materialized";
            } catch (Exception e) {
                // Post-enhancement failure: the index itself succeeded, so the payload is still
                // written and the exit code stays 0 (design §3.4 two-stage semantics).
                metrics = "failed";
                PrintWriter err = spec.commandLine().getErr();
                err.println("nop-code: warning: graph metric materialization failed for index '"
                        + id + "': " + CliCommandSupport.oneLine(e));
                err.flush();
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command", "index");
        payload.put("indexId", id);
        payload.put("projectPath", projectPath.toString());
        payload.put("fileCount", fileCount);
        payload.put("metrics", metrics);
        CliCommandSupport.writePayload(spec, payload);
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    private int runList() {
        List<String> ids = codeIndexService().getIndexIds();
        if (ids == null) {
            throw new IllegalStateException("ICodeIndexService.getIndexIds() returned null");
        }
        List<String> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.naturalOrder());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("indexIds", sorted);
        CliCommandSupport.writePayload(spec, payload);
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    private int runStats() {
        String id = CliCommandSupport.requireValidIndexId(spec, indexId);
        CliCommandSupport.requireIndexExists(codeIndexService(), id);
        IndexStatsDTO stats = codeIndexService().getIndexStats(id);
        if (stats == null) {
            throw new IllegalStateException("ICodeIndexService.getIndexStats() returned null for index " + id);
        }
        CliCommandSupport.writePayload(spec, stats);
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    private int runDelete() {
        String id = CliCommandSupport.requireValidIndexId(spec, indexId);
        CliCommandSupport.requireIndexExists(codeIndexService(), id);
        codeIndexService().deleteIndex(id);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("indexId", id);
        payload.put("deleted", true);
        CliCommandSupport.writePayload(spec, payload);
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    // ===== shared input contract =====

    private Path resolveProjectPath() {
        if (project == null || project.trim().isEmpty()) {
            throw CliCommandSupport.usage(spec, "Project directory is empty", ERR_CLI_PROJECT_NOT_FOUND);
        }
        Path raw = toAbsolutePath(project);
        if (!Files.exists(raw)) {
            throw CliCommandSupport.usage(spec,
                    "Project directory does not exist: " + raw, ERR_CLI_PROJECT_NOT_FOUND);
        }
        if (!Files.isDirectory(raw)) {
            throw CliCommandSupport.usage(spec,
                    "Project path is not a directory: " + raw, ERR_CLI_PROJECT_NOT_DIRECTORY);
        }
        if (!Files.isReadable(raw)) {
            throw CliCommandSupport.usage(spec,
                    "Project directory is not readable: " + raw, ERR_CLI_PROJECT_NOT_FOUND);
        }
        try {
            return raw.toRealPath();
        } catch (IOException e) {
            throw CliCommandSupport.usage(spec,
                    "Project directory cannot be resolved: " + raw, ERR_CLI_PROJECT_NOT_FOUND);
        }
    }

    private static Path toAbsolutePath(String raw) {
        try {
            return Path.of(raw).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_INVALID_PATH, e).param("path", raw);
        }
    }
}
