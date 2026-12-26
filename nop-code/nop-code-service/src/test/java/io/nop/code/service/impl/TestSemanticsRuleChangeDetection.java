package io.nop.code.service.impl;

import io.nop.code.core.incremental.FileFingerprint;
import io.nop.code.core.incremental.IFingerprintStore;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N10.1 (plan 37) 增量通道 focused test：code-semantics 规则文件变更检测
 * （生产通道，{@link CodeIndexService#detectSemanticsRuleChange}）。
 * 规则文件新增 → true（触发整体重投影）；未变更 → false；修改后 → true。
 */
public class TestSemanticsRuleChangeDetection {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    private static IFingerprintStore newStore() {
        return new IFingerprintStore() {
            final java.util.Map<String, List<FileFingerprint>> data = new java.util.HashMap<>();

            @Override
            public List<FileFingerprint> loadFingerprints(String indexId) throws IOException {
                return new ArrayList<>(data.getOrDefault(indexId, List.of()));
            }

            @Override
            public void saveFingerprints(String indexId, List<FileFingerprint> fingerprints) throws IOException {
                data.put(indexId, new ArrayList<>(fingerprints));
            }

            @Override
            public void deleteByPaths(String indexId, List<String> filePaths) throws IOException {
                // not exercised by this test
            }

            @Override
            public void deleteByIndex(String indexId) throws IOException {
                data.remove(indexId);
            }
        };
    }

    @Test
    void testFirstRunDetectsRuleFileThenStable() throws IOException {
        Path rule = tempDir.resolve("facet.code-semantics.xml");
        Files.writeString(rule, "<code-semantics name=\"t\"/>");
        IFingerprintStore store = newStore();

        assertTrue(CodeIndexService.detectSemanticsRuleChange("idx1", tempDir.toUri().toString(), store),
                "first run with a rule file must report change (full semantic re-projection)");
        assertFalse(CodeIndexService.detectSemanticsRuleChange("idx1", tempDir.toUri().toString(), store),
                "unchanged rule file must not re-trigger re-projection");
    }

    @Test
    void testModifiedRuleFileReTriggers() throws IOException {
        Path rule = tempDir.resolve("facet.code-semantics.xml");
        Files.writeString(rule, "<code-semantics name=\"v1\"/>");
        IFingerprintStore store = newStore();
        CodeIndexService.detectSemanticsRuleChange("idx1", tempDir.toUri().toString(), store);

        Files.writeString(rule, "<code-semantics name=\"v2\"/>");
        assertTrue(CodeIndexService.detectSemanticsRuleChange("idx1", tempDir.toUri().toString(), store),
                "modified rule file must re-trigger full semantic re-projection");
    }

    @Test
    void testNoRuleFilesIsStableNoop() {
        IFingerprintStore store = newStore();
        assertFalse(CodeIndexService.detectSemanticsRuleChange("idx1", tempDir.toUri().toString(), store),
                "no rule files → no change");
        assertFalse(CodeIndexService.detectSemanticsRuleChange("idx1", tempDir.toUri().toString(), store));
    }

    @Test
    void testFingerprintMapComparison() {
        List<FileFingerprint> a = List.of(new FileFingerprint("/a.xml", "h1", 1, 10));
        List<FileFingerprint> b = List.of(new FileFingerprint("/a.xml", "h1", 999, 20));
        // contentHash 相同即视为未变更（mtime/size 不参与）
        assertEquals(CodeIndexService.fingerprintMap(a), CodeIndexService.fingerprintMap(b));
    }
}
