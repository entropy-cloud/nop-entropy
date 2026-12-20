/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource.store;

import io.nop.commons.util.FileHelper;
import io.nop.commons.util.MavenDirHelper;
import io.nop.core.CoreConfigs;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.initialize.ICoreInitializer;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.impl.FileResource;
import io.nop.core.resource.impl.InMemoryTextResource;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@code _dump} 清单（manifest）契约测试。矩阵：
 * <ul>
 *     <li>A 源路径逆映射：普通路径、名字空间、含 {@code __} 的普通路径、前导 {@code /} 规范化。</li>
 *     <li>B 层归属：base / 多层 / 无层 / tenant / namespace / unresolved / inconsistent / 不支持报告层。</li>
 *     <li>C 排序、确定性、自排除。</li>
 *     <li>D 幂等与覆盖。</li>
 *     <li>E 门控与无副作用。</li>
 *     <li>F 并发、原子性与错误降级。</li>
 * </ul>
 * 每例使用 target 下的隔离 dump 根与本地 VFS 夹具（{@link InMemoryResourceStore} +
 * {@link DeltaResourceStore}），不写共享 {@code _dump/}、不依赖全局 VFS。
 */
public class TestDumpManifest extends BaseTestCase {
    private File savedDir;
    private Map<String, Object> savedConfigs;
    private File dumpRoot;
    private final List<DefaultVirtualFileSystem> createdVfs = new ArrayList<>();

    @BeforeEach
    public void setUp() {
        VfsConfigLoader.reset();
        savedDir = FileHelper.currentDir();
        File projectDir = MavenDirHelper.projectDir(TestDumpManifest.class);
        FileHelper.setCurrentDir(projectDir);
        savedConfigs = new HashMap<>(getTestConfigs());
        dumpRoot = new File(projectDir, "target/dump-manifest-test/" + UUID.randomUUID());
        setTestConfig(CoreConfigs.CFG_RESOURCE_DUMP_ROOT_DIR, dumpRoot.getAbsolutePath());
    }

    @AfterEach
    public void tearDown() {
        try {
            for (DefaultVirtualFileSystem vfs : createdVfs) {
                vfs.destroy();
            }
            createdVfs.clear();
            if (dumpRoot != null && dumpRoot.exists()) {
                FileHelper.deleteAll(dumpRoot);
            }
        } finally {
            FileHelper.setCurrentDir(savedDir);
            for (String key : new ArrayList<>(getTestConfigs().keySet())) {
                if (!savedConfigs.containsKey(key)) {
                    clearTestConfig(key);
                }
            }
            for (Map.Entry<String, Object> entry : savedConfigs.entrySet()) {
                setTestConfig(entry.getKey(), entry.getValue());
            }
            VfsConfigLoader.reset();
        }
    }

    // ---------------------------------------------------------------- A 源路径逆映射

    @Test
    public void testA_SourcePathInverseMapping() {
        Predicate<String> classpathRegistered = path -> path.startsWith("classpath:");

        assertEquals("/nop/core/a.xml",
                DumpManifestGenerator.mapDumpPathToSourcePath("/nop/core/a.xml", classpathRegistered),
                "A/plain: no namespace marker -> logical path unchanged");
        assertEquals("classpath:a.txt",
                DumpManifestGenerator.mapDumpPathToSourcePath("/classpath__a.txt", classpathRegistered),
                "A/namespace: registered prefix restores the first __ to :");
        assertEquals("classpath:a__b.txt",
                DumpManifestGenerator.mapDumpPathToSourcePath("/classpath__a__b.txt", classpathRegistered),
                "A/namespace: only the first __ is restored");
        assertEquals("/nop__core/a.xml",
                DumpManifestGenerator.mapDumpPathToSourcePath("/nop__core/a.xml", classpathRegistered),
                "A/not-namespace: unregistered prefix keeps __");
        assertEquals("/nop/foo__bar.xml",
                DumpManifestGenerator.mapDumpPathToSourcePath("/nop/foo__bar.xml", classpathRegistered),
                "A/slash: a prefix containing / is never a namespace");
        assertEquals("/classpath__a.txt",
                DumpManifestGenerator.mapDumpPathToSourcePath("/classpath__a.txt", path -> false),
                "A/unregistered: probe rejection keeps the literal path");
        assertEquals("/x",
                DumpManifestGenerator.mapDumpPathToSourcePath("x", classpathRegistered),
                "A/leading-slash: relative input is normalized");
        assertEquals("/nop/a.xml",
                DumpManifestGenerator.mapDumpPathToSourcePath("\\nop\\a.xml", classpathRegistered),
                "A/separator: backslashes normalize to /");
    }

    @Test
    public void testA_NamespaceProbeThroughRealVfs() {
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());

        writeDump(vfs, "classpath:a.txt", "a");

        DumpManifestGenerator.generate(vfs);

        Map<String, Object> entry = entry("/classpath__a.txt");
        assertEquals("classpath:a.txt", entry.get("sourcePath"),
                "A/VFS probe: classpath is registered by the real namespace handler");
        assertEquals("classpath:a.txt", entry.get("effectivePath"),
                "A/VFS probe: namespace source is its own effective path");
        assertEquals("namespace", entry.get("layerKind"));
        assertNull(entry.get("layer"));
    }

    // ---------------------------------------------------------------- B 层归属

    @Test
    public void testB_LayerAttributionMatrix() {
        List<String> layers = List.of("app", "product");
        Function<String, IResource> missing = path -> null;
        Function<String, IResource> app = path -> new InMemoryTextResource("/_delta/app" + path, "app");
        Function<String, IResource> product = path -> new InMemoryTextResource("/_delta/product" + path, "product");
        Function<String, IResource> ghost = path -> new InMemoryTextResource("/_delta/ghost" + path, "ghost");
        Function<String, IResource> base = path -> new InMemoryTextResource(path, "base");
        Function<String, IResource> mustNotResolve = path -> {
            throw new AssertionError("resolver must not be called for " + path);
        };

        assertAttribution(base, "/nop/a.xml", layers, "base", null, "/nop/a.xml");
        assertAttribution(app, "/nop/a.xml", layers, "delta", "app", "/_delta/app/nop/a.xml");
        assertAttribution(product, "/nop/a.xml", layers, "delta", "product", "/_delta/product/nop/a.xml");
        assertAttribution(app, "/nop/a.xml", Collections.emptyList(), "inconsistent", "app",
                "/_delta/app/nop/a.xml");
        assertAttribution(app, "/nop/a.xml", null, "delta", "app", "/_delta/app/nop/a.xml");
        assertAttribution(missing, "/nop/missing.xml", layers, "unresolved", null, null);
        assertAttribution(ghost, "/nop/a.xml", layers, "inconsistent", "ghost", "/_delta/ghost/nop/a.xml");

        assertAttribution(mustNotResolve, "/_delta/app/a.xml", layers, "delta", "app", "/_delta/app/a.xml");
        assertAttribution(mustNotResolve, "/_delta/ghost/a.xml", layers, "inconsistent", "ghost",
                "/_delta/ghost/a.xml");
        assertAttribution(mustNotResolve, "/_tenant/1/a.xml", layers, "tenant", null, "/_tenant/1/a.xml");
        assertAttribution(mustNotResolve, "classpath:a.txt", layers, "namespace", null, "classpath:a.txt");
    }

    private static void assertAttribution(Function<String, IResource> resolver, String sourcePath,
                                          List<String> layers, String expectedKind, String expectedLayer,
                                          String expectedEffectivePath) {
        DumpManifestGenerator.LayerAttribution attribution =
                DumpManifestGenerator.resolveLayer(sourcePath, resolver, layers);
        assertEquals(expectedKind, attribution.layerKind,
                "B/layerKind: source=" + sourcePath + ", layers=" + layers);
        assertEquals(expectedLayer, attribution.layer,
                "B/layer: source=" + sourcePath + ", layers=" + layers);
        assertEquals(expectedEffectivePath, attribution.effectivePath,
                "B/effectivePath: source=" + sourcePath + ", layers=" + layers);
    }

    // ---------------------------------------------------------------- C 排序 / 确定性 / 自排除

    @Test
    public void testC_OrderingDeterminismAndSelfExclusion() throws Exception {
        DefaultVirtualFileSystem vfs = newVfs(List.of("app"), new InMemoryResourceStore());

        writeDump(vfs, "/nop/z.txt", "z");
        writeDump(vfs, "/nop/a.txt", "a");
        writeDump(vfs, "/nop/sub/m.txt", "m");
        writeDumpFile("/.manifest.json.tmp-fake.json", "leftover");

        DumpManifestGenerator.generate(vfs);
        String first = manifestText();
        Map<String, Object> manifest = readManifest();
        assertEquals(DumpManifestGenerator.FORMAT_VERSION, manifest.get("formatVersion"),
                "C/contract: formatVersion is present");
        assertTrue(manifest.get("skipped") instanceof List, "C/contract: skipped is always present");
        List<String> paths = entryPaths();
        assertEquals(List.of("/nop/a.txt", "/nop/sub/m.txt", "/nop/z.txt"), paths,
                "C/order: entries sort by dumpPath");

        DumpManifestGenerator.generate(vfs);
        assertEquals(first, manifestText(), "C/determinism: two generations are byte-identical");
        assertTrue(first.endsWith("}\n") && !first.endsWith("\n\n"),
                "C/encoding: exactly one trailing LF");
        assertFalse(first.contains(dumpRoot.getAbsolutePath()),
                "C/no-host-info: manifest must not contain absolute paths");
        int dumpPathPos = first.indexOf("\"dumpPath\"");
        int sourcePathPos = first.indexOf("\"sourcePath\"");
        int effectivePathPos = first.indexOf("\"effectivePath\"");
        int layerPos = first.indexOf("\"layer\"");
        int layerKindPos = first.indexOf("\"layerKind\"");
        assertTrue(dumpPathPos >= 0 && dumpPathPos < sourcePathPos && sourcePathPos < effectivePathPos
                        && effectivePathPos < layerPos && layerPos < layerKindPos,
                "C/contract: entry key order is dumpPath, sourcePath, effectivePath, layer, layerKind");
        assertTrue(paths.stream().noneMatch(p -> p.endsWith("manifest.json")),
                "C/self-exclusion: manifest itself is not an entry");
        assertTrue(paths.stream().noneMatch(p -> p.contains(".manifest.json.tmp")),
                "C/self-exclusion: temporary files are not entries");
        assertTrue(new File(dumpRoot, ".manifest.json.tmp-fake.json").delete(), "fixture: remove fake temp file");
        assertNoTempFiles();
    }

    // ---------------------------------------------------------------- D 幂等与覆盖

    @Test
    public void testD_IdempotentAndReflectsTreeChanges() {
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());
        writeDump(vfs, "/nop/one.txt", "1");

        DumpManifestGenerator.generate(vfs);
        assertEquals(List.of("/nop/one.txt"), entryPaths());

        writeDump(vfs, "/nop/two.txt", "2");
        DumpManifestGenerator.generate(vfs);
        assertEquals(List.of("/nop/one.txt", "/nop/two.txt"), entryPaths(),
                "D/coverage: a newly written dump appears on the next generation");

        writeDump(vfs, "/nop/one.txt", "replaced-content");
        DumpManifestGenerator.generate(vfs);
        assertEquals(List.of("/nop/one.txt", "/nop/two.txt"), entryPaths(),
                "D/idempotent: replacing file content does not change the entry set or order");
    }

    // ---------------------------------------------------------------- E 门控与无副作用

    @Test
    public void testE_MissingDumpRootCreatesNothing() {
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());
        assertFalse(dumpRoot.exists(), "fixture precondition: dump root does not exist");

        DumpManifestGenerator.generate(vfs);

        assertFalse(dumpRoot.exists(), "E/no-dump: generator must not create the dump root");
        assertFalse(new File(dumpRoot, "manifest.json").exists(), "E/no-dump: no manifest is written");
    }

    @Test
    public void testE_EmptyDumpRootProducesNoMisleadingEntries() throws Exception {
        assertTrue(dumpRoot.mkdirs(), "fixture: create empty dump root");
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());

        DumpManifestGenerator.generate(vfs);

        assertFalse(manifestFile().exists(), "E/empty-root: no manifest for an empty dump tree");
    }

    @Test
    public void testE_GenerationDoesNotModifyDumpFiles() throws Exception {
        DefaultVirtualFileSystem vfs = newVfs(List.of("app"), new InMemoryResourceStore());
        writeDump(vfs, "/nop/a.txt", "content-a");
        writeDump(vfs, "/nop/b.txt", "content-b");
        Map<String, String> before = dumpFileContents();

        DumpManifestGenerator.generate(vfs);

        Map<String, String> after = dumpFileContents();
        after.remove("manifest.json");
        assertEquals(before, after, "E/no-side-effect: only the manifest itself is added");
    }

    // ---------------------------------------------------------------- F 并发 / 原子性 / 错误

    @Test
    public void testF_ConcurrentGenerationLeavesParseableConsistentManifest() throws Exception {
        DefaultVirtualFileSystem vfs = newVfs(List.of("app"), new InMemoryResourceStore());
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String path = "/nop/f" + (i < 10 ? "0" : "") + i + ".txt";
            expected.add(path);
            writeDump(vfs, path, "v" + i);
        }
        Collections.sort(expected);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(() -> {
                    DumpManifestGenerator.generate(vfs);
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(tasks)) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(expected, entryPaths(), "F/concurrency: final entries are complete and ordered");
        assertNoTempFiles();
    }

    @Test
    public void testF_UnreadableDirectoryIsSkippedWithReason() throws Exception {
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());
        writeDumpFile("/blocked/x.txt", "x");
        File blocked = new File(dumpRoot, "blocked");
        assumeTrue(blocked.setReadable(false, false), "cannot revoke read permission on this platform");
        assumeTrue(!Files.isReadable(blocked.toPath()), "directory is still readable (e.g. privileged user)");
        try {
            DumpManifestGenerator.generate(vfs);
            assertSkipped("/blocked", "unreadable");
        } finally {
            blocked.setReadable(true, true);
        }
    }

    @Test
    public void testF_SymbolicLinkIsSkippedWithReason() throws Exception {
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());
        writeDumpFile("/real.txt", "real");
        Path link = new File(dumpRoot, "link.txt").toPath();
        try {
            Files.createSymbolicLink(link, new File(dumpRoot, "real.txt").toPath());
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            assumeTrue(false, "symbolic links not supported on this platform");
        }

        DumpManifestGenerator.generate(vfs);

        assertSkipped("/link.txt", "symbolic-link");
        assertNotNull(entryOrNull("/real.txt"), "regular sibling is still listed");
    }

    @Test
    public void testF_NonRegularFileIsSkippedWithReason() throws Exception {
        assumeTrue(!isWindows(), "mkfifo is not available on Windows");
        assertTrue(dumpRoot.mkdirs(), "fixture: create dump root");
        Process process = new ProcessBuilder("mkfifo", new File(dumpRoot, "pipe.bin").getAbsolutePath()).start();
        assumeTrue(process.waitFor() == 0, "mkfifo unavailable");

        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());
        DumpManifestGenerator.generate(vfs);

        assertSkipped("/pipe.bin", "not-regular-file");
    }

    @Test
    public void testF_UnwritableDumpRootDoesNotThrow() throws Exception {
        DefaultVirtualFileSystem vfs = newVfs(Collections.emptyList(), new InMemoryResourceStore());
        writeDumpFile("/a.txt", "a");
        assumeTrue(dumpRoot.setWritable(false, false), "cannot revoke write permission");
        assumeTrue(!Files.isWritable(dumpRoot.toPath()), "dump root is still writable (e.g. privileged user)");
        try {
            assertDoesNotThrow(() -> DumpManifestGenerator.generate(vfs),
                    "F/error: manifest write failures must not escape");
            assertFalse(manifestFile().exists(), "F/error: no partial manifest is left behind");
            assertNoTempFiles();
        } finally {
            dumpRoot.setWritable(true, true);
        }
    }

    // ---------------------------------------------------------------- 端到端

    @Test
    public void testEndToEnd_RealDumpWriteThenManifestLayerAttribution() {
        InMemoryResourceStore store = new InMemoryResourceStore();
        store.addResource(new InMemoryTextResource("/nop/e2e/base.txt", "base"));
        store.addResource(new InMemoryTextResource("/_delta/app/nop/e2e/base.txt", "app"));
        store.addResource(new InMemoryTextResource("/_delta/product/nop/e2e/base.txt", "product"));
        DefaultVirtualFileSystem vfs = newVfs(List.of("app", "product"), store);

        writeDump(vfs, "/nop/e2e/base.txt", "dumped-through-real-dump-path");
        new DumpManifestInitializer().initialize(vfs);

        Map<String, Object> entry = entry("/nop/e2e/base.txt");
        assertEquals("/nop/e2e/base.txt", entry.get("sourcePath"));
        assertEquals("/_delta/app/nop/e2e/base.txt", entry.get("effectivePath"),
                "E2E: highest-priority delta layer supplies the source");
        assertEquals("app", entry.get("layer"));
        assertEquals("delta", entry.get("layerKind"));

        store.removeResource(new InMemoryTextResource("/_delta/app/nop/e2e/base.txt", "app"));
        new DumpManifestInitializer().initialize(vfs);

        Map<String, Object> fallback = entry("/nop/e2e/base.txt");
        assertEquals("/_delta/product/nop/e2e/base.txt", fallback.get("effectivePath"),
                "E2E: after removing the app file the next layer supplies the source");
        assertEquals("product", fallback.get("layer"));
        assertEquals("delta", fallback.get("layerKind"));
    }

    @Test
    public void testWiring_InitializerRegisteredAndRunsThroughSpi() {
        DumpManifestInitializer initializer = null;
        for (ICoreInitializer candidate : ServiceLoader.load(ICoreInitializer.class)) {
            if (candidate instanceof DumpManifestInitializer) {
                initializer = (DumpManifestInitializer) candidate;
                break;
            }
        }
        assertNotNull(initializer, "wiring: META-INF/services must register DumpManifestInitializer");
        assertEquals(CoreConstants.INITIALIZER_PRIORITY_POST_PROCESS, initializer.order(),
                "wiring: manifest generation runs at the end of the startup sequence");

        boolean initializedHere = false;
        try {
            if (!VirtualFileSystem.isInitialized()) {
                CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_VFS);
                initializedHere = true;
            }
            IVirtualFileSystem vfs = VirtualFileSystem.instance();
            writeDump(vfs, "/nop/wiring.txt", "wiring");

            initializer.initialize();

            assertTrue(manifestFile().isFile(),
                    "wiring: the SPI-loaded initializer must generate the manifest");
            assertNotNull(entryOrNull("/nop/wiring.txt"),
                    "wiring: the manifest lists the dump written before the trigger point");
        } finally {
            if (initializedHere) {
                CoreInitialization.destroy();
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private DefaultVirtualFileSystem newVfs(List<String> layerIds, InMemoryResourceStore store) {
        DumpTestStoreBuilder.STORE = store;
        VfsConfig config = new VfsConfig();
        config.setStoreBuilderClass(DumpTestStoreBuilder.class.getName());
        config.setDeltaLayerIds(layerIds);
        VfsConfigLoader.registerDefault(config);
        DefaultVirtualFileSystem vfs = new DefaultVirtualFileSystem();
        createdVfs.add(vfs);
        return vfs;
    }

    private static void writeDump(IVirtualFileSystem vfs, String sourcePath, String text) {
        IResource resource = vfs.getResource(ResourceHelper.getDumpPath(sourcePath));
        ResourceHelper.writeText(resource, text);
    }

    private void writeDumpFile(String relativePath, String text) throws IOException {
        File file = new File(dumpRoot, relativePath);
        File parent = file.getParentFile();
        if (parent != null)
            assertTrue(parent.exists() || parent.mkdirs(), "fixture: create dump directory " + parent);
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private File manifestFile() {
        return new File(dumpRoot, DumpManifestGenerator.MANIFEST_FILE_NAME);
    }

    private String manifestText() {
        return ResourceHelper.readText(new FileResource(manifestFile()));
    }

    private Map<String, Object> readManifest() {
        assertTrue(manifestFile().isFile(), "manifest.json should exist at " + manifestFile());
        return JsonTool.parseMap(manifestText());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> entries() {
        return (List<Map<String, Object>>) readManifest().get(DumpManifestGenerator.FIELD_ENTRIES);
    }

    private List<String> entryPaths() {
        return entries().stream().map(e -> (String) e.get(DumpManifestGenerator.FIELD_DUMP_PATH))
                .collect(Collectors.toList());
    }

    private Map<String, Object> entryOrNull(String dumpPath) {
        for (Map<String, Object> entry : entries()) {
            if (dumpPath.equals(entry.get(DumpManifestGenerator.FIELD_DUMP_PATH)))
                return entry;
        }
        return null;
    }

    private Map<String, Object> entry(String dumpPath) {
        Map<String, Object> entry = entryOrNull(dumpPath);
        assertNotNull(entry, "missing manifest entry for " + dumpPath + " in " + entryPaths());
        return entry;
    }

    @SuppressWarnings("unchecked")
    private void assertSkipped(String dumpPath, String reason) {
        List<Map<String, Object>> skipped =
                (List<Map<String, Object>>) readManifest().get(DumpManifestGenerator.FIELD_SKIPPED);
        assertTrue(skipped.stream().anyMatch(s -> dumpPath.equals(s.get(DumpManifestGenerator.FIELD_DUMP_PATH))
                        && reason.equals(s.get(DumpManifestGenerator.FIELD_REASON))),
                "expected skipped " + dumpPath + "/" + reason + " but was " + skipped);
    }

    private Map<String, String> dumpFileContents() throws IOException {
        Map<String, String> contents = new HashMap<>();
        try (Stream<Path> stream = Files.walk(dumpRoot.toPath())) {
            for (Path path : stream.filter(Files::isRegularFile).collect(Collectors.toList())) {
                contents.put(dumpRoot.toPath().relativize(path).toString().replace('\\', '/'),
                        new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
            }
        }
        return contents;
    }

    private void assertNoTempFiles() throws IOException {
        if (!dumpRoot.exists())
            return;
        try (Stream<Path> stream = Files.walk(dumpRoot.toPath())) {
            assertTrue(stream.noneMatch(p -> p.getFileName() != null
                            && p.getFileName().toString().startsWith(DumpManifestGenerator.TEMP_FILE_PREFIX)),
                    "no temporary manifest files may remain");
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /**
     * 快路径 builder：用测试预置的 {@link InMemoryResourceStore} 作 base store，层列表照抄配置。
     */
    public static class DumpTestStoreBuilder implements IDeltaResourceStoreBuilder {
        static InMemoryResourceStore STORE;

        public DumpTestStoreBuilder() {
        }

        @Override
        public IDeltaResourceStore build(VfsConfig config) {
            DeltaResourceStore store = new DeltaResourceStore();
            store.setStore(STORE == null ? new InMemoryResourceStore() : STORE);
            store.setDeltaLayerIds(config.getDeltaLayerIds());
            return store;
        }

        @Override
        public List<ZipFile> getZipFiles() {
            return Collections.emptyList();
        }
    }
}
