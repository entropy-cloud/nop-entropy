package io.nop.ib.model;

import io.nop.ib.NopIbException;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class TestModelRefresherChunkIsolation {
    @Test
    void failingMemberDoesNotPoisonHealthyMembers() {
        Map<String, List<String>> resolved = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        ModelRefresher.resolveChunk(List.of("healthy-a", "broken", "healthy-b"), resolved, failures,
                ids -> {
                    if (ids.contains("broken"))
                        throw new NopIbException("dependency resolution failed");
                    Map<String, List<String>> result = new LinkedHashMap<>();
                    ids.forEach(id -> result.put(id, List.of("g:dep:jar:1:compile")));
                    return result;
                });
        assertEquals(List.of("broken"), failures);
        assertEquals(List.of("g:dep:jar:1:compile"), resolved.get("healthy-a"));
        assertEquals(List.of("g:dep:jar:1:compile"), resolved.get("healthy-b"));
    }

    @Test
    void missingModuleOutputIsNotReportedAsResolved() {
        Map<String, List<String>> resolved = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        ModelRefresher.resolveChunk(List.of("missing"), resolved, failures, ids -> Map.of());
        assertEquals(List.of("missing"), failures);
        assertFalse(resolved.containsKey("missing"));
    }

    @Test
    void resolveChunkPropertyClampsAndOverrides() {
        String prev = System.getProperty("nop.ib.refreshResolveChunk");
        try {
            System.clearProperty("nop.ib.refreshResolveChunk");
            assertEquals(ModelRefresher.RESOLVE_CHUNK, ModelRefresher.resolveChunk());
            System.setProperty("nop.ib.refreshResolveChunk", "32");
            assertEquals(32, ModelRefresher.resolveChunk());
            System.setProperty("nop.ib.refreshResolveChunk", "0");
            assertEquals(1, ModelRefresher.resolveChunk());
        } finally {
            if (prev == null)
                System.clearProperty("nop.ib.refreshResolveChunk");
            else
                System.setProperty("nop.ib.refreshResolveChunk", prev);
        }
    }
}
