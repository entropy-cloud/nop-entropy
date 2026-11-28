/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** plan 2598 Phase 1：FS 存档 round-trip / 元数据 / 引用格式守卫。 */
class TestFileSystemArchiveStore {
    @TempDir
    Path tempDir;

    @Test
    void putReadRoundTripWithMetadata() {
        FileSystemArchiveStore store = new FileSystemArchiveStore(tempDir);
        String ref = store.put("hello-archive".getBytes(), Map.of("type", "capture", "mime", "image/webp"));
        assertTrue(ref.startsWith("archive://"));
        assertTrue(store.exists(ref));
        assertArrayEquals("hello-archive".getBytes(), store.read(ref));
        Map<String, Object> meta = store.readMetadata(ref);
        assertNotNull(meta);
        assertEquals("capture", meta.get("type"));
        assertEquals("hello-archive".length(), ((Number) meta.get("size")).intValue());
        assertNotNull(meta.get("storedAt"));
    }

    @Test
    void missingRefReturnsNullAndMalformedRefFailsFast() {
        FileSystemArchiveStore store = new FileSystemArchiveStore(tempDir);
        assertNull(store.read("archive://nope"));
        assertNull(store.readMetadata("archive://nope"));
        assertFalse(store.exists("archive://nope"));
        assertThrows(Exception.class, () -> store.read("not-a-ref"));
        assertThrows(Exception.class, () -> store.read("archive://a/b"));
    }
}
