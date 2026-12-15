package io.nop.ib.compile;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * plan 35: 惰性源 freshness 语义的漂移探针回归——
 * 期望产物必须在「源根剥离后的包路径」上，而不是输出根目录。
 */
class TestExpectedProductForSource {

    private static final Path SRC_ROOT = Paths.get("/repo/mod/src/main/java");
    private static final Path OUT = Paths.get("/repo/mod/target/classes");

    @Test
    void packagePathDerivedFromRelSourcePath() {
        Path expected = IncrementalCompileExecutor.expectedProductForSource(
                "io/nop/x/Foo.java", SRC_ROOT, OUT);
        assertEquals(OUT.resolve("io/nop/x/Foo.class"), expected);
    }

    @Test
    void inertSourceHasNoPackagePathProduct() {
        // 全注释源：输出目录中不存在该包路径的 .class → expected 路径上的探测为"不存在" → 惰性豁免
        Path expected = IncrementalCompileExecutor.expectedProductForSource(
                "io/nop/x/Dead.java", SRC_ROOT, OUT);
        assertEquals(OUT.resolve("io/nop/x/Dead.class"), expected);
    }

    @Test
    void relOutsideSourceRootYieldsNull() {
        assertNull(IncrementalCompileExecutor.expectedProductForSource(
                "../other/dir/io/nop/x/Foo.java", SRC_ROOT, OUT));
        assertNull(IncrementalCompileExecutor.expectedProductForSource(
                "src/main/java", SRC_ROOT, OUT));
    }
}
