package io.nop.code.cli;

import io.nop.code.service.api.IResourceDependencyIndexService;

import java.util.Collection;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test double for the resource dependency write trigger: records the call and can fail after
 * the destructive step, which is the failure shape the command must warn about.
 */
final class FakeResourceDependencyIndexService implements IResourceDependencyIndexService {
    final AtomicInteger fullCalls = new AtomicInteger();
    String lastIndexId;
    String lastVfsPath;
    int edgeCount;
    RuntimeException failure;

    @Override
    public int indexResourceDependencies(String indexId, String vfsPath) {
        fullCalls.incrementAndGet();
        lastIndexId = indexId;
        lastVfsPath = vfsPath;
        if (failure != null) {
            throw failure;
        }
        return edgeCount;
    }

    @Override
    public int rebuildEdgesForChangedPaths(String indexId, Collection<String> changedVfsPaths) {
        throw new UnsupportedOperationException("not used by the resource-deps command");
    }
}
