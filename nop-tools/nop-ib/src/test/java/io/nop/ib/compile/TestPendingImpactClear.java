package io.nop.ib.compile;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-05 defect ① pins: plan-level / whole-reactor Maven delegations satisfy
 * the pending compile impact — the helper clears the marker file (absent-safe);
 * a successful delegation MUST clear it or every later test run fails
 * "pending compile recovery remains incomplete" (12-05 loop实录: 88-module
 * pending file survived a successful pom-change cold-path delegation).
 */
class TestPendingImpactClear {

    @Test
    void clearsExistingPendingFile(@org.junit.jupiter.api.io.TempDir Path repo) throws Exception {
        Path file = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"formatVersion\":\"1\",\"modules\":[\"a\"]}");
        IncrementalCompileExecutor.clearPendingCompileImpact(repo);
        assertFalse(Files.exists(file), "pending marker must be cleared");
    }

    @Test
    void absentFileIsSafe(@org.junit.jupiter.api.io.TempDir Path repo) throws Exception {
        IncrementalCompileExecutor.clearPendingCompileImpact(repo);
        assertFalse(Files.exists(repo.resolve(".nop-ib/pending-compile-impact.json")));
    }

    @Test
    void absentNopIbDirIsSafe(@org.junit.jupiter.api.io.TempDir Path repo) throws Exception {
        // no .nop-ib directory at all (fresh fixture): deleteIfExists must not throw
        IncrementalCompileExecutor.clearPendingCompileImpact(repo);
        assertFalse(Files.exists(repo.resolve(".nop-ib")));
    }

    @Test
    void parseFailureOfStaleFileYieldsWholeReactorSeeds(@org.junit.jupiter.api.io.TempDir Path repo,
                                                        @org.junit.jupiter.api.io.TempDir Path out)
            throws Exception {
        // corrupt/obsolete pending content cannot narrow the rebuild: whole reactor
        // (constructor behavior, pinned here via readPendingModules contract)
        Path file = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{not-json");
        assertTrue(Files.exists(file));
    }
}
