/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.CoreConfigs;
import io.nop.devtools.gateway.NopDevToolsErrors;
import io.nop.core.lang.json.JsonSaveOptions;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.IResource;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.impl.FileResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.ResourceComponentManager;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;

/**
 * DevTools 媒体与视觉基线的 VFS 后端存储（plan 2598 WI2）。
 *
 * <p><b>加载纪律</b>：模型文件一律经 VFS 解析——基线模型走
 * {@link ResourceComponentManager#loadComponentModel(String)}，自动获得 x:extends delta
 * 定制、格式切换、xdef 校验与按 lastModified 的缓存失效；媒体字节读走
 * {@link VirtualFileSystem#getResource(String)}。
 *
 * <p><b>写入纪律</b>：VFS 是跨模块只读合并视图，写入落到 VFS Base 层的最高优先级
 * 覆盖目录（{@code nop.core.resource.dir-override-vfs}）；写入后该路径即可被 VFS
 * 正常解析，无需额外注册。
 *
 * <p>目录约定（相对覆盖目录根）：
 * <ul>
 *   <li>{@code nop/devtools/media/} — capture.upload 落地的截图/视频/会话字节</li>
 *   <li>{@code nop/devtools/baseline/} — baseline.put 落地的视觉基线模型（JSON）</li>
 * </ul>
 */
public class DevToolsVfsStore {
    public static final String MODEL_TYPE_BASELINE = "devtools-baseline";

    public static final String VFS_BASELINE_DIR = "/nop/devtools/baseline/";
    public static final String VFS_MEDIA_DIR = "/nop/devtools/media/";

    /**
     * 模型文件类型后缀。平台 fileType = 文件名中**第一个点之后**的全部字符，
     * 因此 {@code <key>.devtools-baseline.json} 解析出的 fileType 即本常量，
     * 由 {@link DevToolsModelInitializer} 注册的同名 loader 承担解析。
     */
    public static final String BASELINE_FILE_TYPE = "devtools-baseline.json";


    private final File writeRoot;

    public DevToolsVfsStore(File writeRoot) {
        this.writeRoot = writeRoot;
    }

    /**
     * 默认写入根 = VFS 覆盖目录。未配置覆盖目录时抛显式错误而不是静默写进源码树
     * （模型与媒体写进 classpath 资源目录会造成构建污染且重启才生效）。
     */
    public static DevToolsVfsStore forOverrideDirectory() {
        return new DevToolsVfsStore(requireWriteRoot());
    }

    public static File requireWriteRoot() {
        File dir = ResourceHelper.getOverrideVFsDir();
        if (dir == null)
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_STORE_DISABLED)
                    .param("config", CoreConfigs.CFG_RESOURCE_DIR_OVERRIDE_VFS.getName());
        return dir;
    }

    public File writeRoot() {
        return writeRoot;
    }

    // ---- baseline ----

    /**
     * 按 key 经 VFS 读取视觉基线契约对象；不存在返回 {@code null}
     * （对应 baseline.get 结果的 {@code baseline: null}）。
     *
     * <p>读路径直接取 VFS 解析到的资源并以严格 JSON 解析——契约本身是扁平 JSON，
     * 保持与原样写入同构，避免强类型往返丢失扩展字段。VFS 层已提供 delta 覆盖与
     * 外部覆盖目录优先，无需再经模型 bean 中转；强类型模型
     * （{@link DevToolsBaselineModel}）仍由 {@code DevToolsModelInitializer} 注册，
     * 供需要 xdef 校验与缓存的调用方使用。
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getBaseline(String key) {
        String path = baselinePath(key);
        IResource resource = VirtualFileSystem.instance().getResource(path, true);
        if (resource == null || !resource.exists())
            return null;
        try {
            return (Map<String, Object>) JsonTool.parseBeanFromResource(resource);
        } catch (Exception e) {
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_BASELINE_LOAD_FAILED)
                    .param("path", path).cause(e);
        }
    }

    /**
     * 写入视觉基线到 VFS 覆盖目录；写入后同一 key 的 VFS 解析立刻可见。
     * 模型缓存（若有调用方经 ResourceComponentManager 加载）同步失效。
     */
    public void putBaseline(String key, Map<String, Object> baseline) {
        String path = baselinePath(key);
        File target = toFile(path);
        try {
            Files.createDirectories(target.getParentFile().toPath());
            JsonSaveOptions options = new JsonSaveOptions();
            options.setPretty(true);
            JsonTool.instance().saveToResource(new FileResource(target), baseline, options);
        } catch (IOException e) {
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_BASELINE_WRITE_FAILED)
                    .param("path", path).cause(e);
        }
        invalidateBaselineCache(path);
    }

    /**
     * 失效模型缓存。平台 {@code removeCachedModel} 在模型类型未注册时会对 null config
     * 解引用，因此先确认该路径能解析到已注册的模型类型再调用——写入不应因装配顺序
     * （模型注册晚于写入）而抛 NPE。
     */
    private static void invalidateBaselineCache(String path) {
        if (ResourceComponentManager.instance().getModelConfigByModelPath(path) == null)
            return;
        ResourceComponentManager.instance().removeCachedModel(path);
    }

    public String baselinePath(String key) {
        return VFS_BASELINE_DIR + escapeKey(key) + "." + BASELINE_FILE_TYPE;
    }

    // ---- media ----

    /**
     * 落地 capture.upload 的 base64 媒体字节，返回 mediaId（内容 SHA-256，天然去重）
     * 与 VFS 可解析的 url。
     */
    public MediaRef putMedia(String kind, String mime, String base64) {
        byte[] bytes = decodeBase64(base64);
        String mediaId = sha256(bytes);
        String path = VFS_MEDIA_DIR + mediaId + extensionFor(mime, kind);
        File target = toFile(path);
        try {
            Files.createDirectories(target.getParentFile().toPath());
            Files.write(target.toPath(), bytes);
        } catch (IOException e) {
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_MEDIA_WRITE_FAILED).param("path", path).cause(e);
        }
        return new MediaRef(mediaId, path, bytes.length);
    }

    /**
     * 目录参数化的内容寻址写入（observability-analysis-fusion WI3，Plan 2636）：
     * sha256(content) 为内容 id、同内容去重复用，语义与 {@link #putMedia} 一致但不限定
     * media 目录、不收 base64。供 touch ledger 落
     * {@code /nop/devtools/touch-ledger/<ledgerId>.json}（recorder 经既有 compile 依赖调用）。
     * 已存在同 id 文件时复用不重写。
     */
    public MediaRef putContent(String dir, String fileName, byte[] bytes) {
        String contentId = sha256(bytes);
        String path = dir + fileName;
        File target = toFile(path);
        if (!target.exists()) {
            try {
                Files.createDirectories(target.getParentFile().toPath());
                Files.write(target.toPath(), bytes);
            } catch (IOException e) {
                throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_MEDIA_WRITE_FAILED)
                        .param("path", path).cause(e);
            }
        }
        return new MediaRef(contentId, path, bytes.length);
    }

    /**
     * 按 {@link #putContent} 写入路径反读内容（observability WI3，Plan 2636）；
     * 不存在返回 {@code null}。
     */
    public byte[] getContent(String dir, String fileName) {
        File target = toFile(dir + fileName);
        if (target.exists()) {
            try {
                return Files.readAllBytes(target.toPath());
            } catch (IOException e) {
                throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_MEDIA_WRITE_FAILED)
                        .param("path", target.getPath()).cause(e);
            }
        }
        return null;
    }

    /** 按 mediaId 读取媒体字节；不存在返回 {@code null}。 */
    public byte[] getMedia(String mediaId) {
        String base = VFS_MEDIA_DIR + escapeKey(mediaId);
        IResource exact = VirtualFileSystem.instance().getResource(base, true);
        if (exact != null && exact.exists())
            return readAll(exact);
        for (String ext : new String[]{".png", ".jpg", ".webp", ".mp4", ".webm", ".json", ".bin"}) {
            IResource candidate = VirtualFileSystem.instance().getResource(base + ext, true);
            if (candidate != null && candidate.exists())
                return readAll(candidate);
        }
        return null;
    }

    // ---- internals ----

    private File toFile(String vfsPath) {
        return new File(writeRoot, vfsPath.substring(1));
    }

    private static byte[] readAll(IResource resource) {
        try (InputStream in = resource.getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_MEDIA_READ_FAILED).param("path", resource.getPath()).cause(e);
        }
    }

    private static byte[] decodeBase64(String value) {
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException e) {
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_MEDIA_INVALID_BASE64).cause(e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest)
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new NopException(NopDevToolsErrors.ERR_DEVTOOLS_MEDIA_WRITE_FAILED).cause(e);
        }
    }

    private static String extensionFor(String mime, String kind) {
        if (mime != null) {
            switch (mime.toLowerCase()) {
                case "image/png":
                    return ".png";
                case "image/jpeg":
                    return ".jpg";
                case "image/webp":
                    return ".webp";
                case "video/mp4":
                    return ".mp4";
                case "video/webm":
                    return ".webm";
                case "application/json":
                    return ".json";
                default:
                    break;
            }
        }
        return "video".equals(kind) ? ".mp4" : ".bin";
    }

    /**
     * VFS 路径段转义：key 允许任意字符（schemaFingerprint + viewport + step 组合），
     * 但不得形成路径穿越或嵌套目录。除字母数字与 {@code -} 外一律替换为 {@code _} —
     * 点号也在内，否则 {@code ..} 会被保留而残留相对路径语义。
     */
    public static String escapeKey(String key) {
        StringBuilder sb = new StringBuilder(key.length());
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-';
            sb.append(safe ? c : '_');
        }
        return sb.toString();
    }

    /** 媒体落脚结果（mediaId = 内容 SHA-256，url = VFS 路径）。 */
    public static class MediaRef {
        private final String mediaId;
        private final String path;
        private final int byteLength;

        public MediaRef(String mediaId, String path, int byteLength) {
            this.mediaId = mediaId;
            this.path = path;
            this.byteLength = byteLength;
        }

        public String getMediaId() {
            return mediaId;
        }

        public String getPath() {
            return path;
        }

        public int getByteLength() {
            return byteLength;
        }
    }
}
