package io.nop.code.core.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.nop.code.core.util.SourceRootLocator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SourceRootLocator：项目源码根定位（确定性排序 / 深度受限 / 修剪目录整棵子树不入遍历）。
 */
class TestSourceRootLocator {

    @TempDir
    Path dir;

    private void write(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "class X {\n}\n");
    }

    @Test
    void findsMainAndTestRootsSortedAcrossModules() throws IOException {
        write(dir.resolve("module-b/service-b/src/main/java/app/b/B.java"));
        write(dir.resolve("module-a/service-a/src/main/java/app/a/A.java"));
        write(dir.resolve("module-a/service-a/src/test/java/app/a/ATest.java"));
        write(dir.resolve("app-all/src/main/java/app/all/All.java"));

        List<String> roots = SourceRootLocator.findJavaSourceRoots(dir);

        assertEquals(4, roots.size(), roots.toString());
        assertTrue(roots.stream().allMatch(p -> p.endsWith("src/main/java") || p.endsWith("src/test/java")),
                roots.toString());
        assertEquals(roots.stream().sorted().toList(), roots, "确定性顺序");
    }

    @Test
    void targetSubtreeIsPrunedNotWalked() throws IOException {
        write(dir.resolve("module-a/service-a/src/main/java/app/a/A.java"));
        // target 下的同名形态绝不构成源码根，且不入遍历（不被计入根）
        write(dir.resolve("module-a/service-a/target/classes/app/a/A.class"));
        write(dir.resolve("module-a/service-a/target/src/main/java/x/X.java"));

        List<String> roots = SourceRootLocator.findJavaSourceRoots(dir);

        assertEquals(1, roots.size(), roots.toString());
        assertTrue(roots.get(0).endsWith("service-a/src/main/java"), roots.toString());
        assertTrue(SourceRootLocator.isPrunedDirName("target"));
        assertTrue(SourceRootLocator.isPrunedDirName("_dump"));
    }

    @Test
    void depthIsLimitedBeyondMax() throws IOException {
        // 深于 MAX_DEPTH 的 src/main/java 不产出（防深树/链接环；MAX_DEPTH=8 时该形态为 10 级）
        Path deep = dir;
        for (int i = 0; i < 10; i++) {
            deep = deep.resolve("n" + i);
        }
        write(deep.resolve("src/main/java/d/D.java"));

        assertTrue(SourceRootLocator.findJavaSourceRoots(dir).isEmpty());
    }

    @Test
    void missingRootYieldsEmptyAndShapeChecksHold() throws IOException {
        assertTrue(SourceRootLocator.findJavaSourceRoots(dir.resolve("absent")).isEmpty());
        assertTrue(SourceRootLocator.findJavaSourceRoots(null).isEmpty());
        write(dir.resolve("m/src/other/java/x/X.java")); // src/main|test 之外的 java 目录不算根
        assertTrue(SourceRootLocator.findJavaSourceRoots(dir).isEmpty());
        write(dir.resolve("m/src/main/kotlin/x/X.kt")); // main 下的 kotlin 目录不算根
        assertTrue(SourceRootLocator.findJavaSourceRoots(dir).isEmpty());
        // 形状判定只看目录名结构，不看存在性（m/src/main/kotlin 非法形态 → false）
        assertFalse(SourceRootLocator.isJavaSourceRoot(dir.resolve("m/src/main/kotlin")));
        assertTrue(SourceRootLocator.isJavaSourceRoot(dir.resolve("m/src/main/java")));
    }
}
