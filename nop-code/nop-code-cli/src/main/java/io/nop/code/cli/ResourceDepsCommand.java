package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.code.service.api.IResourceDependencyIndexService;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.File;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;

import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_EMPTY_RESOURCE_GRAPH;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INDEX_ROOT_INVALID;

/**
 * {@code resource-deps} command (design §3.3/§3.4/§3.5): a write trigger over
 * {@link IResourceDependencyIndexService}. The CLI only validates input, routes output and maps
 * exit codes; the resource root and the graph fingerprint come from the index row through
 * read-only {@link ICodeIndexService} accessors.
 */
@Command(name = "resource-deps", mixinStandardHelpOptions = true,
        versionProvider = NopCodeCliVersionProvider.class,
        description = "Build and persist the resource dependency graph for an index.")
public class ResourceDepsCommand implements Callable<Integer> {
    @Spec
    CommandSpec spec;

    @Option(names = "--index-id", required = true, paramLabel = "<id>",
            description = "Index id whose resource graph is rebuilt.")
    String indexId;

    @Option(names = "--force",
            description = "Accept an empty resource graph (a warning is still printed).")
    boolean force;

    private ICodeIndexService codeIndexService;
    private IResourceDependencyIndexService resourceDependencyIndexService;

    /**
     * Production resolution is from the container; unit tests inject fakes through the setters.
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

    IResourceDependencyIndexService resourceDependencyIndexService() {
        if (resourceDependencyIndexService == null) {
            resourceDependencyIndexService = BeanContainer.instance()
                    .getBeanByType(IResourceDependencyIndexService.class);
            if (resourceDependencyIndexService == null) {
                throw new IllegalStateException("IResourceDependencyIndexService bean is not available");
            }
        }
        return resourceDependencyIndexService;
    }

    void setResourceDependencyIndexService(IResourceDependencyIndexService service) {
        this.resourceDependencyIndexService = service;
    }

    @Override
    public Integer call() {
        String id = CliCommandSupport.requireValidIndexId(spec, indexId);
        CliCommandSupport.requireIndexExists(codeIndexService(), id);

        String rootPath = codeIndexService().getIndexRootPath(id);
        validateRoot(rootPath);

        // Bean resolution happens before the call: only a failure of the rebuild itself can have
        // touched the stored graph (design §3.4).
        IResourceDependencyIndexService service = resourceDependencyIndexService();
        int edgeCount;
        try {
            edgeCount = service.indexResourceDependencies(id, rootPath);
        } catch (RuntimeException e) {
            // The service deletes the old edges before it persists: any failure after the call
            // may leave the graph cleared or incomplete (design §3.4).
            warn("the resource graph of index '" + id
                    + "' may have been cleared or left incomplete by the failed rebuild");
            throw e;
        }

        String fingerprint = codeIndexService().getGraphFingerprint(id);
        if (edgeCount == 0 || fingerprint == null) {
            warn("the resource graph of index '" + id
                    + "' may have been cleared; rerun with --force to accept an empty result");
            if (!force) {
                throw new NopException(ERR_CLI_EMPTY_RESOURCE_GRAPH)
                        .param("indexId", id)
                        .param("edgeCount", edgeCount);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command", "resource-deps");
        payload.put("indexId", id);
        payload.put("rootPath", rootPath);
        payload.put("edgeCount", edgeCount);
        payload.put("graphFingerprint", fingerprint);
        CliCommandSupport.writePayload(spec, payload);
        return NopCodeCliMain.EXIT_SUCCESS;
    }

    /**
     * The stored root is already normalized by the index side; the CLI resolves it as-is
     * through the platform VFS (design §3.6) and never re-normalizes it.
     */
    private void validateRoot(String rootPath) {
        if (rootPath == null || rootPath.isEmpty() || "/".equals(rootPath)) {
            throw invalidRoot(rootPath);
        }
        IResource resource;
        try {
            resource = VirtualFileSystem.instance().getResource(rootPath);
        } catch (RuntimeException e) {
            throw invalidRoot(rootPath);
        }
        if (resource == null || !resource.exists() || !resource.isDirectory()) {
            throw invalidRoot(rootPath);
        }
        boolean readable = true;
        try {
            File file = resource.toFile();
            readable = file == null || Files.isReadable(file.toPath());
        } catch (RuntimeException ignored) {
            // Non-file VFS resource: existence and directory are the available signals.
        }
        if (!readable) {
            throw invalidRoot(rootPath);
        }
    }

    private NopException invalidRoot(String rootPath) {
        return new NopException(ERR_CLI_INDEX_ROOT_INVALID).param("path", String.valueOf(rootPath));
    }

    /** Warning only; diagnostics keep the one-line stderr discipline (design §3.4). */
    private void warn(String message) {
        PrintWriter err = spec.commandLine().getErr();
        err.println("nop-code: warning: " + message);
        err.flush();
    }
}
