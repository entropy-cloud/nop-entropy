/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import io.nop.api.core.exceptions.NopException;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PROTOCOL_INVALID;

/**
 * 文件系统存档实现（plan 2598 Phase 1，容器无关默认实现）：布局
 * {@code <root>/blobs/<id>.bin + <root>/meta/<id>.json}；id = sha256 前 12 hex +
 * 单调序号（N3 裁定：与 M0 screenshot-result.hash 的前端增量复用键语义独立，
 * 不做跨面去重）。对象存储/DB 适配器归宿主 successor（plan Deferred）。
 */
public class FileSystemArchiveStore implements DevToolsArchiveStore {
    public static final String REF_PREFIX = "archive://";

    private final Path root;
    private final AtomicLong sequence = new AtomicLong();

    public FileSystemArchiveStore(Path root) {
        this.root = root;
        try {
            Files.createDirectories(root.resolve("blobs"));
            Files.createDirectories(root.resolve("meta"));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot initialize archive root: " + root, e);
        }
    }

    @Override
    public String put(byte[] bytes, Map<String, Object> metadata) {
        String id = newId(bytes);
        try {
            Files.write(root.resolve("blobs").resolve(id + ".bin"), bytes);
            Map<String, Object> meta = new LinkedHashMap<>(metadata);
            meta.put("id", id);
            meta.put("size", bytes.length);
            meta.put("storedAt", System.currentTimeMillis());
            Files.write(root.resolve("meta").resolve(id + ".json"),
                    io.nop.core.lang.json.JsonTool.stringify(meta).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("archive write failed: " + id, e);
        }
        return REF_PREFIX + id;
    }

    @Override
    public byte[] read(String ref) {
        Path file = blobPath(ref);
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public boolean exists(String ref) {
        return Files.exists(blobPath(ref));
    }

    @Override
    public Map<String, Object> readMetadata(String ref) {
        Path file = metaPath(ref);
        try {
            if (!Files.exists(file))
                return null;
            return io.nop.core.lang.json.JsonTool.parseMap(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }

    private Path blobPath(String ref) {
        return root.resolve("blobs").resolve(requireId(ref) + ".bin");
    }

    private Path metaPath(String ref) {
        return root.resolve("meta").resolve(requireId(ref) + ".json");
    }

    private String requireId(String ref) {
        if (ref == null || !ref.startsWith(REF_PREFIX) || ref.length() <= REF_PREFIX.length()
                || ref.substring(REF_PREFIX.length()).contains("/"))
            throw new NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("detail", "malformed archive ref: " + ref);
        return ref.substring(REF_PREFIX.length());
    }

    private String newId(byte[] bytes) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder prefix = new StringBuilder();
            for (int i = 0; i < 6; i++)
                prefix.append(String.format("%02x", hash[i]));
            return prefix + "-" + sequence.incrementAndGet();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
