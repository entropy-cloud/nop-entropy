package io.nop.code.cli;

import io.nop.api.core.beans.PageBean;
import io.nop.code.api.dto.CallHierarchyDTO;
import io.nop.code.api.dto.FileOutlineDTO;
import io.nop.code.api.dto.IndexStatsDTO;
import io.nop.code.api.dto.ReferenceDTO;
import io.nop.code.api.dto.SymbolSourceDTO;
import io.nop.code.api.dto.TypeHierarchyDTO;
import io.nop.code.core.model.CodeSymbol;
import io.nop.code.core.model.CodeSymbolKind;
import io.nop.code.service.impl.CodeIndexService;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test double for the service contract: overrides only the methods the CLI uses, so a command test
 * can assert calls and inject failures without a container. Production code never sees this class.
 */
final class FakeCodeIndexService extends CodeIndexService {
    final AtomicInteger indexDirectoryCalls = new AtomicInteger();
    final AtomicInteger materializeCalls = new AtomicInteger();
    final AtomicInteger statsCalls = new AtomicInteger();
    final AtomicInteger deleteCalls = new AtomicInteger();
    final AtomicInteger rootPathCalls = new AtomicInteger();
    final AtomicInteger fingerprintCalls = new AtomicInteger();
    final AtomicInteger exportGraphCalls = new AtomicInteger();
    final AtomicInteger getSymbolByIdCalls = new AtomicInteger();
    final AtomicInteger findByQualifiedNameCalls = new AtomicInteger();
    final AtomicInteger findSymbolsPageCalls = new AtomicInteger();
    final AtomicInteger fileOutlineCalls = new AtomicInteger();
    final AtomicInteger symbolSourceCalls = new AtomicInteger();
    final AtomicInteger referencedByCalls = new AtomicInteger();
    final AtomicInteger typeHierarchyCalls = new AtomicInteger();
    final AtomicInteger callHierarchyCalls = new AtomicInteger();
    final List<String> deletedIds = new ArrayList<>();

    String lastIndexId;
    String lastVfsPath;
    String lastFilePattern;
    String lastGraphFormat;
    boolean lastCommunityView;
    String lastSymbolId;
    String lastQualifiedName;
    String lastQuery;
    List<CodeSymbolKind> lastKinds;
    String lastPackageName;
    long lastOffset;
    int lastLimit;
    String lastFilePath;
    boolean lastIncludeBody;
    String lastReferenceKind;
    String lastHierarchyDirection;
    int lastMaxDepth;

    int indexFileCount;
    RuntimeException indexDirectoryFailure;
    RuntimeException materializeFailure;
    RuntimeException graphFailure;
    RuntimeException queryFailure;

    List<String> indexIds = new ArrayList<>();
    IndexStatsDTO stats;
    String rootPath;
    String graphFingerprint;
    String graphDocument;
    CodeSymbol symbol;
    CodeSymbol symbolByQualifiedName;
    PageBean<CodeSymbol> symbolPage = new PageBean<>();
    FileOutlineDTO fileOutline;
    SymbolSourceDTO symbolSource;
    List<ReferenceDTO> references = new ArrayList<>();
    TypeHierarchyDTO typeHierarchy;
    CallHierarchyDTO callHierarchy;

    @Override
    public int indexDirectory(String indexId, String vfsPath, String filePattern) {
        indexDirectoryCalls.incrementAndGet();
        lastIndexId = indexId;
        lastVfsPath = vfsPath;
        lastFilePattern = filePattern;
        if (indexDirectoryFailure != null) {
            throw indexDirectoryFailure;
        }
        return indexFileCount;
    }

    @Override
    public void materializeGraphMetrics(String indexId) {
        materializeCalls.incrementAndGet();
        if (materializeFailure != null) {
            throw materializeFailure;
        }
    }

    @Override
    public List<String> getIndexIds() {
        return new ArrayList<>(indexIds);
    }

    @Override
    public IndexStatsDTO getIndexStats(String indexId) {
        statsCalls.incrementAndGet();
        return stats;
    }

    @Override
    public String getIndexRootPath(String indexId) {
        rootPathCalls.incrementAndGet();
        return rootPath;
    }

    @Override
    public String getGraphFingerprint(String indexId) {
        fingerprintCalls.incrementAndGet();
        return graphFingerprint;
    }

    @Override
    public void deleteIndex(String indexId) {
        deleteCalls.incrementAndGet();
        deletedIds.add(indexId);
    }

    @Override
    public String exportGraph(String indexId, String format, boolean communityView) {
        exportGraphCalls.incrementAndGet();
        lastIndexId = indexId;
        lastGraphFormat = format;
        lastCommunityView = communityView;
        if (graphFailure != null) {
            throw graphFailure;
        }
        return graphDocument;
    }

    @Override
    public CodeSymbol getSymbolById(String indexId, String symbolId) {
        getSymbolByIdCalls.incrementAndGet();
        lastIndexId = indexId;
        lastSymbolId = symbolId;
        failQueryIfConfigured();
        return symbol;
    }

    @Override
    public CodeSymbol findSymbolByQualifiedName(String indexId, String qualifiedName) {
        findByQualifiedNameCalls.incrementAndGet();
        lastIndexId = indexId;
        lastQualifiedName = qualifiedName;
        failQueryIfConfigured();
        return symbolByQualifiedName;
    }

    @Override
    public PageBean<CodeSymbol> findSymbolsPage(String indexId, String query, List<CodeSymbolKind> kinds,
                                                String packageName, long offset, int limit) {
        findSymbolsPageCalls.incrementAndGet();
        lastIndexId = indexId;
        lastQuery = query;
        lastKinds = kinds;
        lastPackageName = packageName;
        lastOffset = offset;
        lastLimit = limit;
        failQueryIfConfigured();
        return symbolPage;
    }

    @Override
    public FileOutlineDTO getFileOutline(String indexId, String filePath) {
        fileOutlineCalls.incrementAndGet();
        lastIndexId = indexId;
        lastFilePath = filePath;
        failQueryIfConfigured();
        return fileOutline;
    }

    @Override
    public SymbolSourceDTO showSymbolSource(String indexId, String qualifiedName, boolean includeBody) {
        symbolSourceCalls.incrementAndGet();
        lastIndexId = indexId;
        lastQualifiedName = qualifiedName;
        lastIncludeBody = includeBody;
        failQueryIfConfigured();
        return symbolSource;
    }

    @Override
    public List<ReferenceDTO> findReferencedBy(String indexId, String qualifiedName, String kind, int limit) {
        referencedByCalls.incrementAndGet();
        lastIndexId = indexId;
        lastQualifiedName = qualifiedName;
        lastReferenceKind = kind;
        lastLimit = limit;
        failQueryIfConfigured();
        return references;
    }

    @Override
    public TypeHierarchyDTO getTypeHierarchy(String indexId, String qualifiedName, String direction, int maxDepth) {
        typeHierarchyCalls.incrementAndGet();
        lastIndexId = indexId;
        lastQualifiedName = qualifiedName;
        lastHierarchyDirection = direction;
        lastMaxDepth = maxDepth;
        failQueryIfConfigured();
        return typeHierarchy;
    }

    @Override
    public CallHierarchyDTO getCallHierarchy(String indexId, String qualifiedName, String direction, int maxDepth) {
        callHierarchyCalls.incrementAndGet();
        lastIndexId = indexId;
        lastQualifiedName = qualifiedName;
        lastHierarchyDirection = direction;
        lastMaxDepth = maxDepth;
        failQueryIfConfigured();
        return callHierarchy;
    }

    private void failQueryIfConfigured() {
        if (queryFailure != null) {
            throw queryFailure;
        }
    }
}
