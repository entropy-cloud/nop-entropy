/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource.store;

import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.util.progress.IStepProgressListener;
import io.nop.commons.util.FileHelper;
import io.nop.commons.util.MavenDirHelper;
import io.nop.core.CoreConfigs;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IResourceNamespaceHandler;
import io.nop.core.resource.IResourceStore;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.impl.InMemoryTextResource;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code IVirtualFileSystem}/{@code IDeltaResourceStore}.getDeltaLayerIds() 契约测试（矩阵 A–H）。
 * <p>
 * 每个用例的断言消息前缀标注矩阵条目与构造层级（如 {@code A/DeltaResourceStore}），失败时可直接对应契约。
 * 不使用 AutoTest 快照、不启动 IoC 容器、不依赖 {@code CoreInitialization}；层内容全部用
 * {@link InMemoryResourceStore} + {@link InMemoryTextResource} 程序化构造。
 * <p>
 * 状态卫生：每例前后保存/恢复 cwd 与测试配置，不触碰全局 {@link VirtualFileSystem} 持有者
 * （测试体不调用 {@code VirtualFileSystem.instance()}/{@code registerInstance()}）。
 */
public class TestDeltaLayerIds extends BaseTestCase {

    private File savedDir;
    private Map<String, Object> savedConfigs;
    private boolean vfsInitializedBefore;
    private final List<DefaultVirtualFileSystem> createdVfs = new ArrayList<>();

    @BeforeEach
    public void setUp() {
        VfsConfigLoader.reset();
        savedDir = FileHelper.currentDir();
        FileHelper.setCurrentDir(MavenDirHelper.projectDir(TestDeltaLayerIds.class));
        savedConfigs = new HashMap<>(BaseTestCase.getTestConfigs());
        vfsInitializedBefore = VirtualFileSystem.isInitialized();
    }

    @AfterEach
    public void tearDown() {
        try {
            for (DefaultVirtualFileSystem vfs : createdVfs) {
                vfs.destroy();
            }
            createdVfs.clear();
        } finally {
            FileHelper.setCurrentDir(savedDir);
            for (String key : new ArrayList<>(BaseTestCase.getTestConfigs().keySet())) {
                if (!savedConfigs.containsKey(key))
                    BaseTestCase.clearTestConfig(key);
            }
            for (Map.Entry<String, Object> entry : savedConfigs.entrySet()) {
                BaseTestCase.setTestConfig(entry.getKey(), entry.getValue());
            }
            VfsConfigLoader.reset();
            // 不反射 private _instance：测试体从不调用 instance()/registerInstance()，这里只断言未被改变
            assertEquals(vfsInitializedBefore, VirtualFileSystem.isInitialized(),
                    "test must not change the global VirtualFileSystem holder");
        }
    }

    private DefaultVirtualFileSystem newVfs() {
        DefaultVirtualFileSystem vfs = new DefaultVirtualFileSystem();
        createdVfs.add(vfs);
        return vfs;
    }

    private static VfsConfig config(String builderClass, List<String> layerIds) {
        VfsConfig config = new VfsConfig();
        config.setStoreBuilderClass(builderClass);
        config.setDeltaLayerIds(layerIds);
        return config;
    }

    private static DeltaResourceStore newDeltaStore(List<String> layerIds) {
        DeltaResourceStore store = new DeltaResourceStore();
        store.setStore(new InMemoryResourceStore());
        store.setDeltaLayerIds(layerIds);
        return store;
    }

    // ---------------------------------------------------------------- A 顺序

    @Test
    public void testA_OrderIsLookupPriorityNotLexicographic() {
        DeltaResourceStore store = newDeltaStore(new ArrayList<>(List.of("platform", "app", "product")));
        assertEquals(List.of("platform", "app", "product"), store.getDeltaLayerIds(),
                "A/DeltaResourceStore: non-lexicographic order must be preserved (index 0 = highest priority)");

        store.setDeltaLayerIds(List.of("solo"));
        assertEquals(List.of("solo"), store.getDeltaLayerIds(), "A/DeltaResourceStore: single layer");

        store.setDeltaLayerIds(List.of("app", "app"));
        assertEquals(List.of("app", "app"), store.getDeltaLayerIds(),
                "A/DeltaResourceStore: duplicate ids are kept as-is (no dedup, no sort)");
    }

    // ---------------------------------------------------------------- B 空

    @Test
    public void testB_EmptyIsEmptyListNotNull() {
        DeltaResourceStore bare = new DeltaResourceStore();
        bare.setStore(new InMemoryResourceStore());
        assertNotNull(bare.getDeltaLayerIds(), "B/DeltaResourceStore: bare store must not return null");
        assertEquals(List.of(), bare.getDeltaLayerIds(), "B/DeltaResourceStore: unset layers -> []");

        bare.setDeltaLayerIds(Collections.emptyList());
        assertNotNull(bare.getDeltaLayerIds(), "B/DeltaResourceStore: explicit empty must not return null");
        assertEquals(List.of(), bare.getDeltaLayerIds(), "B/DeltaResourceStore: explicit empty -> []");
    }

    @Test
    public void testB_VfsAfterDestroyIsEmptyListNotNull() {
        VfsConfigLoader.registerDefault(config(LocalDeltaStoreBuilder.class.getName(), List.of("app")));
        DefaultVirtualFileSystem vfs = newVfs();
        assertEquals(List.of("app"), vfs.getDeltaLayerIds(), "B-VFS/DefaultVFS: built layers visible");

        vfs.destroy();
        assertNotNull(vfs.getDeltaLayerIds(), "B-VFS/DefaultVFS: destroyed VFS must not return null");
        assertEquals(List.of(), vfs.getDeltaLayerIds(), "B-VFS/DefaultVFS: destroyed VFS -> []");
    }

    // ---------------------------------------------------------------- C null

    @Test
    public void testC_UnsupportedDefaultsAreNullAndConcreteStoreIsNeverNull() {
        IDeltaResourceStore notOverridingStore = new NotOverridingDeltaResourceStore();
        assertNull(notOverridingStore.getDeltaLayerIds(),
                "C/IDeltaResourceStore-double: unoverridden default must be null (unsupported, not fake empty)");

        VfsConfigLoader.registerDefault(config(LocalDeltaStoreBuilder.class.getName(), List.of("app")));
        DefaultVirtualFileSystem vfs = newVfs();
        IVirtualFileSystem notOverridingVfs = new NotOverridingVirtualFileSystem(vfs);
        assertNull(notOverridingVfs.getDeltaLayerIds(),
                "C/IVirtualFileSystem-double: unoverridden default must be null");

        VfsConfigLoader.registerDefault(config(NotSupportingLayerInfoBuilder.class.getName(), null));
        DefaultVirtualFileSystem nullReturningVfs = newVfs();
        assertNull(nullReturningVfs.getDeltaLayerIds(),
                "C/DefaultVFS: must delegate faithfully (null), not rewrite to []");

        DeltaResourceStore concrete = new DeltaResourceStore();
        concrete.setStore(new InMemoryResourceStore());
        assertEquals(List.of(), concrete.getDeltaLayerIds(),
                "C/DeltaResourceStore: concrete store is never null");
    }

    // ---------------------------------------------------------------- D 不可变/快照

    @Test
    public void testD_ImmutableReadTimeSnapshot() {
        List<String> input = new ArrayList<>(List.of("d1", "d2"));
        DeltaResourceStore store = newDeltaStore(input);

        List<String> snapshot = store.getDeltaLayerIds();
        assertEquals(List.of("d1", "d2"), snapshot, "D/DeltaResourceStore: snapshot equals layers at call time");
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add("x"),
                "D/DeltaResourceStore: add must be rejected");
        assertThrows(UnsupportedOperationException.class, () -> snapshot.remove(0),
                "D/DeltaResourceStore: remove must be rejected");
        assertThrows(UnsupportedOperationException.class, snapshot::clear,
                "D/DeltaResourceStore: clear must be rejected");

        input.add("d3");
        assertEquals(List.of("d1", "d2"), snapshot,
                "D/DeltaResourceStore: input list mutation must not leak into earlier snapshot");

        store.setDeltaLayerIds(List.of("d4"));
        assertEquals(List.of("d4"), store.getDeltaLayerIds(),
                "D/DeltaResourceStore: getter equals layers at call time after set");
        assertEquals(List.of("d1", "d2"), snapshot,
                "D/DeltaResourceStore: earlier snapshot must not change after set");
    }

    // ---------------------------------------------------------------- E refresh 可见性

    @Test
    public void testE_RefreshVisibilityOnLocalVfs() {
        VfsConfigLoader.registerDefault(config(LocalDeltaStoreBuilder.class.getName(), List.of("a1", "a2")));
        DefaultVirtualFileSystem vfs = newVfs();
        List<String> beforeRefresh = vfs.getDeltaLayerIds();
        assertEquals(List.of("a1", "a2"), beforeRefresh, "E/DefaultVFS: config A visible");

        VfsConfigLoader.registerDefault(config(LocalDeltaStoreBuilder.class.getName(), List.of("b1")));
        vfs.refresh(false);
        assertEquals(List.of("b1"), vfs.getDeltaLayerIds(), "E/DefaultVFS: config B visible after refresh");
        assertEquals(List.of("a1", "a2"), beforeRefresh,
                "E/DefaultVFS: pre-refresh snapshot must stay unchanged");

        vfs.destroy();
        assertEquals(List.of(), vfs.getDeltaLayerIds(), "E/DefaultVFS: destroy -> []");
    }

    // ---------------------------------------------------------------- F 排除

    @Test
    public void testF_TenantMemoryAndBaseAreExcluded() {
        setTestConfig(CoreConfigs.CFG_TENANT_RESOURCE_ENABLED, true);
        try {
            InMemoryResourceStore base = new InMemoryResourceStore();
            base.addResource(new InMemoryTextResource("/nop/base.txt", "base"));
            base.addResource(new InMemoryTextResource("/_tenant/1/nop/tenant.txt", "tenant"));

            DeltaResourceStore store = new DeltaResourceStore();
            store.setStore(base);
            store.setDeltaLayerIds(List.of("app", "product"));

            InMemoryResourceStore memory = new InMemoryResourceStore();
            memory.addResource(new InMemoryTextResource("/nop/memory.txt", "memory"));
            store.updateInMemoryLayer(memory);

            assertNotNull(store.getInMemoryLayer(), "F/DeltaResourceStore: memory layer installed");
            assertEquals(List.of("app", "product"), store.getDeltaLayerIds(),
                    "F/DeltaResourceStore: tenant/memory/base must not appear in layer list");

            ContextProvider.runWithTenant("1", () -> {
                IResource tenantResource = store.getResource("/nop/tenant.txt", true);
                assertNotNull(tenantResource, "F/DeltaResourceStore: tenant resource must resolve");
                assertEquals("tenant", tenantResource.readText(), "F/DeltaResourceStore: tenant content");
                return null;
            });
        } finally {
            clearTestConfig(CoreConfigs.CFG_TENANT_RESOURCE_ENABLED.getName());
        }
    }

    // ---------------------------------------------------------------- G 层来源与自动层

    @Test
    public void testG_ConfigToBuilderToStoreToVfsGetterEndToEnd() {
        // 端到端（Anti-Hollow）：公开配置入口 registerDefault -> DeltaResourceStoreBuilder
        // -> DeltaResourceStore -> 局部 DefaultVirtualFileSystem -> getDeltaLayerIds()
        VfsConfigLoader.registerDefault(new VfsConfig());
        DefaultVirtualFileSystem autoDefaultVfs = newVfs();
        assertEquals(List.of("default"), autoDefaultVfs.getDeltaLayerIds(),
                "G/DefaultVFS+real builder: empty VfsConfig + classpath /_delta/default -> [default]");

        VfsConfig explicit = new VfsConfig();
        explicit.setDeltaLayerIds(List.of("app"));
        VfsConfigLoader.registerDefault(explicit);
        DefaultVirtualFileSystem explicitVfs = newVfs();
        assertEquals(List.of("app"), explicitVfs.getDeltaLayerIds(),
                "G/DefaultVFS+real builder: explicit layers must not append the auto default layer");
    }

    @Test
    public void testG_CsvConfigAndRegisterDefaultAreLayerSources() {
        setTestConfig(CoreConfigs.CFG_VFS_DELTA_LAYER_IDS, "csvA,csvB");
        setTestConfig(CoreConfigs.CFG_VFS_DELTA_RESOURCE_STORE_BUILDER_CLASS, LocalDeltaStoreBuilder.class.getName());
        VfsConfigLoader.reset();
        DefaultVirtualFileSystem csvVfs = newVfs();
        assertEquals(List.of("csvA", "csvB"), csvVfs.getDeltaLayerIds(),
                "G/DefaultVFS: nop.core.vfs.delta-layer-ids CSV keeps order");

        VfsConfigLoader.registerDefault(config(LocalDeltaStoreBuilder.class.getName(), List.of("regB", "regA")));
        DefaultVirtualFileSystem registeredVfs = newVfs();
        assertEquals(List.of("regB", "regA"), registeredVfs.getDeltaLayerIds(),
                "G/DefaultVFS: registerDefault list is used as-is");
    }

    // ---------------------------------------------------------------- H 并发/解析回归

    @Test
    public void testH1_ConcurrentCallsAreConsistentAndImmutable() throws Exception {
        DeltaResourceStore store = newDeltaStore(List.of("app", "product"));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(() -> {
                    for (int j = 0; j < 100; j++) {
                        List<String> ids = store.getDeltaLayerIds();
                        assertEquals(List.of("app", "product"), ids,
                                "H1/DeltaResourceStore: concurrent result must be stable");
                        assertThrows(UnsupportedOperationException.class, () -> ids.add("x"),
                                "H1/DeltaResourceStore: concurrent result must stay immutable");
                    }
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void testH2_ResolutionBehaviorUnchanged() {
        InMemoryResourceStore base = new InMemoryResourceStore();
        base.addResource(new InMemoryTextResource("/nop/x.txt", "base"));
        base.addResource(new InMemoryTextResource("/_delta/app/nop/x.txt", "app"));
        base.addResource(new InMemoryTextResource("/_delta/product/nop/x.txt", "product"));

        DeltaResourceStore layered = new DeltaResourceStore();
        layered.setStore(base);
        layered.setDeltaLayerIds(List.of("app", "product"));

        assertEquals("app", layered.getResource("/nop/x.txt").readText(),
                "H2/DeltaResourceStore: getResource follows layer order");
        assertEquals("product", layered.getSuperResource("/_delta/app/nop/x.txt", false).readText(),
                "H2/DeltaResourceStore: getSuperResource app -> product");
        assertEquals("base", layered.getSuperResource("/_delta/product/nop/x.txt", false).readText(),
                "H2/DeltaResourceStore: getSuperResource product -> base");
        assertEquals("base", layered.getRawResource("/nop/x.txt").readText(),
                "H2/DeltaResourceStore: getRawResource reads base only");

        DeltaResourceStore withoutLayers = new DeltaResourceStore();
        withoutLayers.setStore(base);
        assertEquals("base", withoutLayers.getResource("/nop/x.txt").readText(),
                "H2/DeltaResourceStore: no layers keeps base resolution");
    }

    // ---------------------------------------------------------------- 最小测试替身

    /**
     * 不覆盖 {@code getDeltaLayerIds()}，用于钉死 default 的 null（“不支持”）语义。
     */
    public static class NotOverridingDeltaResourceStore implements IDeltaResourceStore {
        private final DeltaResourceStore delegate = new DeltaResourceStore();

        public NotOverridingDeltaResourceStore() {
            delegate.setStore(new InMemoryResourceStore());
        }

        @Override
        public Set<String> getClassPathFiles() {
            return Collections.emptySet();
        }

        @Override
        public IResource getSuperResource(String path, boolean returnNullIfNotExists) {
            return delegate.getSuperResource(path, returnNullIfNotExists);
        }

        @Override
        public IResource getRawResource(String path) {
            return delegate.getRawResource(path);
        }

        @Override
        public void updateInMemoryLayer(IResourceStore resourceStore) {
            delegate.updateInMemoryLayer(resourceStore);
        }

        @Override
        public IResourceStore getInMemoryLayer() {
            return delegate.getInMemoryLayer();
        }

        @Override
        public IResource getResource(String path, boolean returnNullIfNotExists) {
            return delegate.getResource(path, returnNullIfNotExists);
        }

        @Override
        public List<? extends IResource> getChildren(String path) {
            return delegate.getChildren(path);
        }

        @Override
        public boolean supportSave(String path) {
            return delegate.supportSave(path);
        }

        @Override
        public String saveResource(String path, IResource resource,
                                   IStepProgressListener listener,
                                   Map<String, Object> options) {
            return delegate.saveResource(path, resource, listener, options);
        }
    }

    /**
     * 不覆盖 {@code getDeltaLayerIds()} 的委托实现，用于钉死 default 的 null 语义。
     */
    public static class NotOverridingVirtualFileSystem implements IVirtualFileSystem {
        private final IVirtualFileSystem delegate;

        public NotOverridingVirtualFileSystem(IVirtualFileSystem delegate) {
            this.delegate = delegate;
        }

        @Override
        public IResource getRawResource(String path, boolean returnNullIfExists) {
            return delegate.getRawResource(path, returnNullIfExists);
        }

        @Override
        public void registerNamespaceHandler(IResourceNamespaceHandler handler) {
            delegate.registerNamespaceHandler(handler);
        }

        @Override
        public void unregisterNamespaceHandler(IResourceNamespaceHandler handler) {
            delegate.unregisterNamespaceHandler(handler);
        }

        @Override
        public Set<String> getClassPathResources() {
            return delegate.getClassPathResources();
        }

        @Override
        public void updateInMemoryLayer(IResourceStore layer) {
            delegate.updateInMemoryLayer(layer);
        }

        @Override
        public IResourceStore getInMemoryLayer() {
            return delegate.getInMemoryLayer();
        }

        @Override
        public void refresh(boolean refreshDepends) {
            delegate.refresh(refreshDepends);
        }

        @Override
        public IResource getResource(String path, boolean returnNullIfNotExists) {
            return delegate.getResource(path, returnNullIfNotExists);
        }

        @Override
        public List<? extends IResource> getChildren(String path) {
            return delegate.getChildren(path);
        }

        @Override
        public boolean supportSave(String path) {
            return delegate.supportSave(path);
        }

        @Override
        public String saveResource(String path, IResource resource,
                                   IStepProgressListener listener,
                                   Map<String, Object> options) {
            return delegate.saveResource(path, resource, listener, options);
        }

        @Override
        public void destroy() {
            delegate.destroy();
        }
    }

    /**
     * 注入“不支持层信息”store 的 public no-arg builder（{@code ClassHelper.safeNewInstance} 要求）。
     */
    public static class NotSupportingLayerInfoBuilder implements IDeltaResourceStoreBuilder {
        public NotSupportingLayerInfoBuilder() {
        }

        @Override
        public IDeltaResourceStore build(VfsConfig config) {
            return new NotOverridingDeltaResourceStore();
        }

        @Override
        public List<ZipFile> getZipFiles() {
            return Collections.emptyList();
        }
    }

    /**
     * 快路径 builder：用 {@link InMemoryResourceStore} 作 base store，层列表照抄配置，避免每例全 classpath 扫描。
     */
    public static class LocalDeltaStoreBuilder implements IDeltaResourceStoreBuilder {
        public LocalDeltaStoreBuilder() {
        }

        @Override
        public IDeltaResourceStore build(VfsConfig config) {
            DeltaResourceStore store = new DeltaResourceStore();
            store.setStore(new InMemoryResourceStore());
            store.setDeltaLayerIds(config.getDeltaLayerIds());
            return store;
        }

        @Override
        public List<ZipFile> getZipFiles() {
            return Collections.emptyList();
        }
    }
}
