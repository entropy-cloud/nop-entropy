/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Static boundary of the entry support: the entry layer only goes through the engine and the
 * single migration file scanner. No second parser and no direct VFS directory listing.
 */
class TestMigrationEntrySourceBoundaries {

    private static final List<String> ENTRY_FILES = List.of(
            "MigrationEntryConfig.java",
            "MigrationContextFactory.java",
            "MigrationLocationModes.java",
            "MigrationStartupStatus.java",
            "MigrationStartupFailPolicy.java");

    @Test
    void testOnlyTheMigrationFileScannerEnumeratesVfsChildren() throws IOException {
        Path root = TestZeroBareJdbcSourceScan.realSourceRoot();
        List<String> filesWithChildren = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .forEach(path -> {
                        try {
                            if (Files.readString(path, StandardCharsets.UTF_8).contains("getChildren(")) {
                                filesWithChildren.add(root.relativize(path).toString().replace('\\', '/'));
                            }
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        }

        assertEquals(List.of("io/nop/db/migration/core/MigrationFileScanner.java"), filesWithChildren,
                "the entry layer must not list the VFS itself: it uses the scanner");
    }

    @Test
    void testEntrySupportHasNoSecondParser() throws IOException {
        Path core = TestZeroBareJdbcSourceScan.realSourceRoot().resolve("io/nop/db/migration/core");
        List<String> forbidden = List.of(
                "DslModelParser", "DslNodeLoader", "JsonTool", "getChildren(");

        for (String entryFile : ENTRY_FILES) {
            String source = Files.readString(core.resolve(entryFile), StandardCharsets.UTF_8);
            for (String token : forbidden) {
                assertFalse(source.contains(token),
                        entryFile + " must not contain [" + token + "]: the scanner owns parsing");
            }
        }
    }

    /**
     * The startup bean and the CLI must share one context factory: all entries build their
     * context through it, and the only other creation site is the context's own copy method.
     * (The Phase 6 container test asserts that both entries receive the same bean instance.)
     */
    @Test
    void testTheEntryFactoryIsTheOnlyPlaceThatCreatesAContext() throws IOException {
        Path root = TestZeroBareJdbcSourceScan.realSourceRoot();
        List<String> creationSites = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .forEach(path -> {
                        try {
                            if (Files.readString(path, StandardCharsets.UTF_8)
                                    .contains("new MigrationContext(")) {
                                creationSites.add(root.relativize(path).toString().replace('\\', '/'));
                            }
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        }

        assertEquals(List.of(
                        "io/nop/db/migration/core/MigrationContext.java",
                        "io/nop/db/migration/core/MigrationContextFactory.java"),
                creationSites,
                "entries share the single context factory; the other site is the context's copy method");
    }
}
