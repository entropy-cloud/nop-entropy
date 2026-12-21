/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.model.DevToolsBaselineModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VFS 存储层测试（plan 2598 WI2）：媒体字节按内容 SHA-256 去重落地、键名转义防目录穿越、
 * 未配置覆盖目录时显式失败（不静默写源码树）。
 */
class TestDevToolsVfsStore {
    @TempDir
    Path tempDir;

    private DevToolsVfsStore store;

    @BeforeEach
    void setUp() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_REGISTER_VFS + 1);
        store = new DevToolsVfsStore(tempDir.toFile());
    }

    @AfterEach
    void tearDown() {
        // tempDir 由 JUnit 清理
    }

    @Test
    void mediaIsStoredUnderContentDigestAndDeduplicated() throws Exception {
        byte[] payload = "fake-png-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String base64 = Base64.getEncoder().encodeToString(payload);

        DevToolsVfsStore.MediaRef first = store.putMedia("screenshot", "image/png", base64);
        DevToolsVfsStore.MediaRef second = store.putMedia("screenshot", "image/png", base64);

        assertEquals(first.getMediaId(), second.getMediaId(), "同内容必须得到同一 mediaId");
        assertEquals(64, first.getMediaId().length(), "mediaId 为 SHA-256 hex");
        assertTrue(first.getPath().startsWith(DevToolsVfsStore.VFS_MEDIA_DIR));
        assertTrue(first.getPath().endsWith(".png"));
        assertEquals(payload.length, first.getByteLength());

        File written = new File(tempDir.toFile(), first.getPath().substring(1));
        assertTrue(written.isFile());
        assertArrayEquals(payload, Files.readAllBytes(written.toPath()));
    }

    @Test
    void differentContentProducesDifferentMediaIds() {
        DevToolsVfsStore.MediaRef a = store.putMedia("screenshot", "image/png",
                Base64.getEncoder().encodeToString("a".getBytes()));
        DevToolsVfsStore.MediaRef b = store.putMedia("screenshot", "image/png",
                Base64.getEncoder().encodeToString("b".getBytes()));
        assertTrue(!a.getMediaId().equals(b.getMediaId()));
    }

    @Test
    void invalidBase64FailsExplicitly() {
        NopException error = assertThrows(NopException.class,
                () -> store.putMedia("screenshot", "image/png", "!!!not-base64!!!"));
        assertEquals("nop.err.devtools.media-invalid-base64", error.getErrorCode());
    }

    @Test
    void baselineKeyIsEscapedToPreventPathTraversal() {
        String path = store.baselinePath("../../etc/passwd");
        assertTrue(path.startsWith(DevToolsVfsStore.VFS_BASELINE_DIR), path);
        assertTrue(!path.contains(".."), "key 不得形成路径穿越: " + path);
        assertTrue(path.endsWith("." + DevToolsVfsStore.BASELINE_FILE_TYPE), path);
        // 分隔符被替换为 _，整段仍是单层文件名
        String name = path.substring(DevToolsVfsStore.VFS_BASELINE_DIR.length());
        assertTrue(!name.contains("/"), "转义后必须是单一文件名: " + name);
    }

    @Test
    void writeRootIsRequiredWhenOverrideDirectoryMissing() {
        // 未配置 nop.core.resource.dir-override-vfs 时必须显式失败（不静默写源码树）
        File root = io.nop.core.resource.ResourceHelper.getOverrideVFsDir();
        if (root == null) {
            NopException error = assertThrows(NopException.class, DevToolsVfsStore::forOverrideDirectory);
            assertEquals("nop.err.devtools.store-disabled", error.getErrorCode());
        } else {
            assertNotNull(DevToolsVfsStore.forOverrideDirectory().writeRoot());
        }
    }

    @Test
    void putContentRejectsPathTraversalFileName() {
        // P2 triage F-12：fileName 可能携带外部输入（ledgerId），含 / 或 .. 显式拒绝
        assertThrows(NopException.class, () -> store.putContent(
                "/nop/devtools/touch-ledger/", "../evil.json", "x".getBytes()));
        assertThrows(NopException.class, () -> store.putContent(
                "/nop/devtools/touch-ledger/", "a/b.json", "x".getBytes()));
    }

    @Test
    void getContentRejectsPathTraversalFileName() {
        assertThrows(NopException.class, () -> store.getContent(
                "/nop/devtools/touch-ledger/", "../../etc/passwd"));
    }

    @Test
    void baselineModelRoundTripsThroughModelBean() {
        DevToolsBaselineModel model = new DevToolsBaselineModel();
        model.setKey("home-1280");
        model.setImageRef("/nop/devtools/media/abc.png");
        model.setCreatedAt(1764800000000d);
        DevToolsBaselineModel.BaselineViewportModel viewport = new DevToolsBaselineModel.BaselineViewportModel();
        viewport.setWidth(1280);
        viewport.setHeight(720);
        model.setViewport(viewport);
        assertEquals(1280, model.getViewport().getWidth());
        assertEquals("home-1280", model.getKey());
    }
}
