/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource.store;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.CoreErrors;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.IFile;
import io.nop.core.resource.IResource;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.ResourceConstants;
import io.nop.core.resource.ResourceHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 生成 {@code dump:} 命名空间产物树的机器可读清单（{@code manifest.json}）。
 * <p>
 * 清单是 dump 产物的派生物：它只读取 dump 树并把索引写回 dump 根目录，不触发、不门控、不删除任何 dump。
 * 源路径由 dump 路径逆映射得到；层归属只从运行时有效路径解析（见 owner design
 * {@code ai-dev/design/nop-debug/dump-manifest-design.md}）。
 * <p>
 * 生成器以调用方传入的 {@link IVirtualFileSystem} 为唯一环境输入，不读取全局单例；生产触发点
 * （{@link DumpManifestInitializer}）负责传入全局实例。
 */
public final class DumpManifestGenerator {
    static final Logger LOG = LoggerFactory.getLogger(DumpManifestGenerator.class);

    public static final String MANIFEST_FILE_NAME = "manifest.json";
    public static final int FORMAT_VERSION = 1;

    static final String TEMP_FILE_PREFIX = ".manifest.json.tmp";

    static final String DUMP_ROOT_PATH = ResourceConstants.RESOURCE_NS_DUMP + ":/";

    public static final String LAYER_KIND_BASE = "base";
    public static final String LAYER_KIND_DELTA = "delta";
    public static final String LAYER_KIND_TENANT = "tenant";
    public static final String LAYER_KIND_NAMESPACE = "namespace";
    public static final String LAYER_KIND_UNRESOLVED = "unresolved";
    public static final String LAYER_KIND_INCONSISTENT = "inconsistent";

    static final String SKIP_SYMBOLIC_LINK = "symbolic-link";
    static final String SKIP_NOT_REGULAR_FILE = "not-regular-file";
    static final String SKIP_NOT_EXISTS = "not-exists";
    static final String SKIP_UNREADABLE = "unreadable";
    static final String SKIP_CHILDREN_UNREADABLE = "children-unreadable";

    static final String FIELD_FORMAT_VERSION = "formatVersion";
    static final String FIELD_ENTRIES = "entries";
    static final String FIELD_SKIPPED = "skipped";

    static final String FIELD_DUMP_PATH = "dumpPath";
    static final String FIELD_SOURCE_PATH = "sourcePath";
    static final String FIELD_EFFECTIVE_PATH = "effectivePath";
    static final String FIELD_LAYER = "layer";
    static final String FIELD_LAYER_KIND = "layerKind";
    static final String FIELD_REASON = "reason";

    private static final Object LOCK = new Object();

    private static final ThreadLocal<Boolean> GENERATING = new ThreadLocal<>();

    private DumpManifestGenerator() {
    }

    /**
     * 从给定 VFS 的 {@code dump:} 根生成清单。不存在 dump 根、空根或不可列举根时不写文件；
     * 环境性失败不抛出，只记日志。编程错误（{@code vfs == null}）立即失败。
     */
    public static void generate(IVirtualFileSystem vfs) {
        Objects.requireNonNull(vfs, "vfs");

        if (Boolean.TRUE.equals(GENERATING.get())) {
            // 生成期间的再次进入（例如自定义资源在列举时回调）直接跳过，避免无限递归
            LOG.warn("nop.dump-manifest.generate-reentrant-skip");
            return;
        }

        synchronized (LOCK) {
            GENERATING.set(Boolean.TRUE);
            try {
                doGenerate(vfs);
            } catch (Exception e) {
                LOG.warn("nop.dump-manifest.generate-fail", e);
            } finally {
                GENERATING.remove();
            }
        }
    }

    private static void doGenerate(IVirtualFileSystem vfs) {
        IResource rootResource = vfs.getResource(DUMP_ROOT_PATH, true);
        if (rootResource == null || !rootResource.exists() || !rootResource.isDirectory())
            return;
        if (!(rootResource instanceof IFile))
            return;

        IFile root = (IFile) rootResource;

        // 层身份在每次生成中只采样一次：同一次观测内口径一致；refresh 之后必须重新生成
        List<String> layerIds = vfs.getDeltaLayerIds();

        List<Map<String, Object>> entries = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        walk(root, "", vfs, layerIds, entries, skipped);

        if (entries.isEmpty() && skipped.isEmpty())
            return;

        sortByPath(entries);
        sortByPath(skipped);

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put(FIELD_FORMAT_VERSION, FORMAT_VERSION);
        manifest.put(FIELD_ENTRIES, entries);
        manifest.put(FIELD_SKIPPED, skipped);

        writeManifest(root, JsonTool.serialize(manifest, true));
    }

    private static void walk(IFile dir, String relativePath, IVirtualFileSystem vfs, List<String> layerIds,
                             List<Map<String, Object>> entries, List<Map<String, Object>> skipped) {
        List<IFile> children;
        try {
            File dirFile = toFileOrNull(dir);
            if (dirFile != null && !Files.isReadable(dirFile.toPath())) {
                addSkipped(skipped, relativePath, SKIP_UNREADABLE);
                return;
            }
            children = dir.getChildren();
        } catch (RuntimeException e) {
            addSkipped(skipped, relativePath, SKIP_CHILDREN_UNREADABLE);
            return;
        }

        if (children == null) {
            addSkipped(skipped, relativePath, SKIP_CHILDREN_UNREADABLE);
            return;
        }

        for (IFile child : children) {
            String childPath = joinPath(relativePath, child.getName());
            if (isManifestArtifact(childPath))
                continue;

            try {
                File file = toFileOrNull(child);
                if (file != null && Files.isSymbolicLink(file.toPath())) {
                    addSkipped(skipped, childPath, SKIP_SYMBOLIC_LINK);
                    continue;
                }

                if (!child.exists()) {
                    addSkipped(skipped, childPath, SKIP_NOT_EXISTS);
                    continue;
                }

                if (child.isDirectory()) {
                    walk(child, childPath, vfs, layerIds, entries, skipped);
                    continue;
                }

                if (file != null) {
                    Path path = file.toPath();
                    if (!Files.isRegularFile(path)) {
                        addSkipped(skipped, childPath, SKIP_NOT_REGULAR_FILE);
                        continue;
                    }
                    if (!Files.isReadable(path)) {
                        addSkipped(skipped, childPath, SKIP_UNREADABLE);
                        continue;
                    }
                }

                entries.add(buildEntry(childPath, vfs, layerIds));
            } catch (RuntimeException e) {
                LOG.debug("nop.dump-manifest.child-fail:path={}", childPath, e);
                addSkipped(skipped, childPath, SKIP_UNREADABLE);
            }
        }
    }

    private static File toFileOrNull(IResource resource) {
        try {
            return resource.toFile();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Map<String, Object> buildEntry(String dumpPath, IVirtualFileSystem vfs, List<String> layerIds) {
        String sourcePath = mapDumpPathToSourcePath(dumpPath, candidate -> isNamespaceRegistered(vfs, candidate));
        LayerAttribution attribution = resolveLayer(sourcePath, path -> vfs.getResource(path, true), layerIds);

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(FIELD_DUMP_PATH, dumpPath);
        entry.put(FIELD_SOURCE_PATH, sourcePath);
        entry.put(FIELD_EFFECTIVE_PATH, attribution.effectivePath);
        entry.put(FIELD_LAYER, attribution.layer);
        entry.put(FIELD_LAYER_KIND, attribution.layerKind);
        return entry;
    }

    /**
     * dump 路径逆映射为源 VFS 路径：只把第一个 {@code __} 还原为 {@code :}，且仅当前缀是已注册名字空间。
     */
    static String mapDumpPathToSourcePath(String dumpPath, Predicate<String> namespaceRegistered) {
        String path = normalizeDumpPath(dumpPath);

        int pos = path.indexOf("__", 1);
        if (pos > 1) {
            String prefix = path.substring(1, pos);
            if (prefix.indexOf('/') < 0) {
                String candidate = prefix + ":" + path.substring(pos + 2);
                if (namespaceRegistered.test(candidate))
                    return candidate;
            }
        }
        return path;
    }

    private static String normalizeDumpPath(String dumpPath) {
        String path = dumpPath.replace('\\', '/');
        if (!path.startsWith("/"))
            path = "/" + path;
        return path;
    }

    private static boolean isNamespaceRegistered(IVirtualFileSystem vfs, String candidatePath) {
        try {
            vfs.getResource(candidatePath, false);
            return true;
        } catch (NopException e) {
            if (CoreErrors.ERR_RESOURCE_UNKNOWN_NAMESPACE.equals(e.getErrorCode())) {
                return false;
            }
            LOG.debug("nop.dump-manifest.namespace-probe-rejected:path={}", candidatePath, e);
            return true;
        } catch (RuntimeException e) {
            LOG.debug("nop.dump-manifest.namespace-probe-error:path={}", candidatePath, e);
            return true;
        }
    }

    /**
     * 层归属解析（owner design 的 D1）：显式差量/租户/名字空间路径先分类，其余经有效路径解析。
     */
    static LayerAttribution resolveLayer(String sourcePath, Function<String, IResource> resourceResolver,
                                         List<String> layerIds) {
        if (sourcePath.startsWith(ResourceConstants.DELTA_PATH_PREFIX))
            return deltaAttribution(sourcePath, sourcePath, layerIds);

        if (sourcePath.startsWith(ResourceConstants.TENANT_PATH_PREFIX))
            return new LayerAttribution(null, sourcePath, LAYER_KIND_TENANT);

        String namespace = ResourceHelper.getPathNamespace(sourcePath);
        if (namespace != null && !ResourceConstants.RESOURCE_NS_DUMP.equals(namespace))
            return new LayerAttribution(null, sourcePath, LAYER_KIND_NAMESPACE);

        IResource effective;
        try {
            effective = resourceResolver.apply(sourcePath);
        } catch (RuntimeException e) {
            LOG.debug("nop.dump-manifest.resolve-fail:path={}", sourcePath, e);
            return new LayerAttribution(null, null, LAYER_KIND_UNRESOLVED);
        }

        if (effective == null)
            return new LayerAttribution(null, null, LAYER_KIND_UNRESOLVED);

        String effectivePath = effective.getPath();
        if (effectivePath.startsWith(ResourceConstants.DELTA_PATH_PREFIX))
            return deltaAttribution(effectivePath, effectivePath, layerIds);

        if (effectivePath.startsWith(ResourceConstants.TENANT_PATH_PREFIX))
            return new LayerAttribution(null, effectivePath, LAYER_KIND_TENANT);

        return new LayerAttribution(null, effectivePath, LAYER_KIND_BASE);
    }

    private static LayerAttribution deltaAttribution(String layerPath, String effectivePath, List<String> layerIds) {
        String layer = ResourceHelper.getDeltaLayerId(layerPath);
        // null 表示 VFS 不支持报告层信息：保留解析出的层，但不做一致性判定
        if (layerIds != null && !layerIds.contains(layer))
            return new LayerAttribution(layer, effectivePath, LAYER_KIND_INCONSISTENT);
        return new LayerAttribution(layer, effectivePath, LAYER_KIND_DELTA);
    }

    private static String joinPath(String parent, String name) {
        if (parent.isEmpty() || "/".equals(parent))
            return "/" + name;
        return parent + "/" + name;
    }

    private static boolean isManifestArtifact(String dumpPath) {
        if (!dumpPath.startsWith("/"))
            return false;
        String relative = dumpPath.substring(1);
        if (relative.indexOf('/') >= 0)
            return false;
        return MANIFEST_FILE_NAME.equals(relative) || relative.startsWith(TEMP_FILE_PREFIX);
    }

    private static void addSkipped(List<Map<String, Object>> skipped, String dumpPath, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put(FIELD_DUMP_PATH, dumpPath);
        item.put(FIELD_REASON, reason);
        skipped.add(item);
    }

    private static void sortByPath(List<Map<String, Object>> items) {
        items.sort((a, b) -> ((String) a.get(FIELD_DUMP_PATH)).compareTo((String) b.get(FIELD_DUMP_PATH)));
    }

    private static void writeManifest(IFile root, String json) {
        String text = json.endsWith("\n") ? json : json + "\n";
        IFile manifest = root.getResource(MANIFEST_FILE_NAME);

        File target = toFileOrNull(manifest);
        if (target == null) {
            manifest.writeText(text, ResourceConstants.ENCODING_UTF8);
            return;
        }

        Path targetPath = target.toPath();
        Path dir = targetPath.getParent();
        Path temp = null;
        try {
            temp = Files.createTempFile(dir, TEMP_FILE_PREFIX, ".json");
            Files.write(temp, text.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temp, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException e) {
            throw NopException.adapt(e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    LOG.warn("nop.dump-manifest.delete-temp-fail:path={}", temp, e);
                }
            }
        }
    }

    /**
     * 单个条目的层归属结论。{@code effectivePath} 与 {@code layer} 可为 null。
     */
    static final class LayerAttribution {
        final String layer;
        final String effectivePath;
        final String layerKind;

        LayerAttribution(String layer, String effectivePath, String layerKind) {
            this.layer = layer;
            this.effectivePath = effectivePath;
            this.layerKind = layerKind;
        }
    }
}
