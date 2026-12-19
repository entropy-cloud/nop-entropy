package io.nop.code.cli;

import io.nop.code.api.dto.IndexStatsDTO;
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
    final List<String> deletedIds = new ArrayList<>();

    String lastIndexId;
    String lastVfsPath;
    String lastFilePattern;

    int indexFileCount;
    RuntimeException indexDirectoryFailure;
    RuntimeException materializeFailure;

    List<String> indexIds = new ArrayList<>();
    IndexStatsDTO stats;
    String rootPath;
    String graphFingerprint;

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
}
