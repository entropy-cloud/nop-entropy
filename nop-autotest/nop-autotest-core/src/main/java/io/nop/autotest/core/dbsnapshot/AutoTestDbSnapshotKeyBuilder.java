package io.nop.autotest.core.dbsnapshot;

import io.nop.commons.util.StringHelper;
import org.slf4j.Logger;import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * plan 2721 D2: 快照签名键构建。
 *
 * <p>键素材（按 D2 修订：键构建时点 ModuleManager 未就绪，改为按固定资源约定扫描 classpath）：
 * <ul>
 * <li>classpath 全部任意层级的 orm/app.orm.xml 资源（含 _vfs 模块模型与 _delta 覆盖、main 虚拟路径
 * 对应面）：路径 + 内容 hash。启用模块集差异天然反映在扫描面差异上（安全方向）。</li>
 * <li>classpath 全部任意层级的 _init-data 目录下种子文件（DataInitInitializer 在容器 @PostConstruct 期
 * 装载种子数据，落在 schema DDL 之后、导出缝之前 → 会进快照，键必须纳入，见 D3）。</li>
 * <li>nop 平台版本标记（nop-orm jar 的 code-source 路径含版本号）+ dialect 固定标识（h2）。</li>
 * </ul>
 *
 * <p>残余风险显式登记（D2）：非约定路径的 orm 资源不进键——执行时抽查比对扫描面 vs 初始化器建表集合。
 */
public final class AutoTestDbSnapshotKeyBuilder {
    static final Logger LOG = LoggerFactory.getLogger(AutoTestDbSnapshotKeyBuilder.class);

    static final String ORM_MODEL_SUFFIX = "/orm/app.orm.xml";
    static final String INIT_DATA_DIR_MARKER = "/_init-data/";
    private static final String DIALECT = "h2";

    private AutoTestDbSnapshotKeyBuilder() {
    }

    /**
     * 构建当前 classpath 的签名键（64 位 hex sha-256）。
     */
    public static String buildKey() {
        List<String> materials = new ArrayList<>();
        scanClasspath(materials);
        materials.add("nop-version=" + platformVersionMarker());
        materials.add("dialect=" + DIALECT);
        materials.sort(String::compareTo);

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String material : materials) {
                digest.update(material.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /**
     * 平台版本标记：取 nop-orm 的 code-source 位置（本地仓 jar 路径含版本号）。
     */
    static String platformVersionMarker() {
        try {
            java.security.ProtectionDomain pd = io.nop.orm.IOrmSessionFactory.class.getProtectionDomain();
            if (pd != null && pd.getCodeSource() != null && pd.getCodeSource().getLocation() != null) {
                return pd.getCodeSource().getLocation().toString();
            }
        } catch (Throwable e) {
            LOG.debug("nop.autotest.snapshot.version-marker-fail", e);
        }
        return "unknown";
    }

    static void scanClasspath(List<String> materials) {
        try {
            Enumeration<URL> roots = Thread.currentThread().getContextClassLoader().getResources("");
            while (roots.hasMoreElements()) {
                URL root = roots.nextElement();
                scanRoot(root, materials);
            }
        } catch (IOException e) {
            LOG.warn("nop.autotest.snapshot.key-scan-fail", e);
        }
    }

    private static void scanRoot(URL root, List<String> materials) {
        URI uri;
        try {
            uri = root.toURI();
        } catch (Exception e) {
            return;
        }
        if ("jar".equals(uri.getScheme())) {
            String sfs = uri.toString();
            String path = sfs.startsWith("jar:file:") ? sfs.substring("jar:file:".length()) : sfs;
            int sep = path.indexOf("!/");
            if (sep >= 0)
                path = path.substring(0, sep);
            scanJar(new File(URI.create("file:" + path)), materials);
        } else if ("file".equals(uri.getScheme())) {
            scanDir(Path.of(uri), materials);
        }
    }

    private static void scanJar(File jarFile, List<String> materials) {
        if (!jarFile.isFile())
            return;
        // 注意：必须按条目内容 hash，而非仅路径——本地 install 会以同版本号覆盖 jar（如 2.0.0-SNAPSHOT），
        // 模型内容变更而路径不变时仅按路径会复用过期快照（键失配漏检）
        try (JarFile jar = new JarFile(jarFile)) {
            jar.entries().asIterator().forEachRemaining(entry -> {
                if (entry.isDirectory())
                    return;
                String relPath = entry.getName();
                if (isExcluded(relPath))
                    return;
                String norm = '/' + relPath;
                if (!norm.endsWith(ORM_MODEL_SUFFIX) && !norm.contains(INIT_DATA_DIR_MARKER))
                    return;
                try {
                    byte[] bytes = jar.getInputStream(entry).readAllBytes();
                    materials.add((norm.endsWith(ORM_MODEL_SUFFIX) ? "orm:" : "initdata:") + norm + ":"
                            + sha256Hex(bytes));
                } catch (IOException e) {
                    LOG.debug("nop.autotest.snapshot.key-jar-entry-fail:jar={},entry={}", jarFile, relPath, e);
                }
            });
        } catch (IOException e) {
            LOG.debug("nop.autotest.snapshot.key-jar-scan-fail:jar={}", jarFile, e);
        }
    }

    private static void scanDir(Path root, List<String> materials) {
        if (!Files.isDirectory(root))
            return;
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (!isExcluded(rel))
                    addDirMaterial(materials, rel, p);
            });
        } catch (IOException | UncheckedIOException e) {
            LOG.debug("nop.autotest.snapshot.key-dir-scan-fail:dir={}", root, e);
        }
    }

    private static void addDirMaterial(List<String> materials, String relPath, Path file) {
        String norm = '/' + relPath;
        if (norm.endsWith(ORM_MODEL_SUFFIX)) {
            materials.add("orm:" + norm + ":" + contentHash(file));
        } else if (norm.contains(INIT_DATA_DIR_MARKER)) {
            materials.add("initdata:" + norm + ":" + contentHash(file));
        }
    }

    static boolean isExcluded(String relPath) {
        return relPath.contains("/target/")
                || relPath.startsWith("target/")
                || relPath.contains("/_dump/")
                || relPath.contains("/_gen/")
                || relPath.contains("/test-results/")
                || relPath.endsWith("/orm/app.orm.xml.bak");
    }

    static String contentHash(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            return sha256Hex(bytes);
        } catch (IOException e) {
            return "unreadable";
        }
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
