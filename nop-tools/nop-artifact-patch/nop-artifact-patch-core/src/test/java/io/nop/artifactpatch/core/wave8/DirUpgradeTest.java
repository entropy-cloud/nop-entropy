package io.nop.artifactpatch.core.wave8;

import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.dir.DirSplicer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Wave 8 directory-level upgrade tests (roadmap WI52–54). */
class DirUpgradeTest {
    @TempDir
    Path tmp;

    private static void put(Path dir, String rel, String content) throws Exception {
        Path p = dir.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    private static String get(Path dir, String rel) throws Exception {
        return Files.readString(dir.resolve(rel), StandardCharsets.UTF_8);
    }

    @Test
    void dirScanIdentityStable() throws Exception {
        Path app = tmp.resolve("app");
        put(app, "bin/run.bat", "@echo off");
        put(app, "lib/core.jar", "jar-bytes");
        put(app, "conf/app.yaml", "key: value");

        var scanner = new DirScanner();
        var v1 = scanner.scan(app);
        assertEquals(3, v1.entries().size());
        // rescan → same digests (deterministic identity)
        var v2 = scanner.scan(app);
        for (int i = 0; i < v1.entries().size(); i++) {
            assertEquals(v1.entries().get(i).relativePath(), v2.entries().get(i).relativePath());
            assertEquals(v1.entries().get(i).sha256(), v2.entries().get(i).sha256());
        }
    }

    @Test
    void dirDiffPutAndDelete() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        put(base, "keep.txt", "same");
        put(base, "old.txt", "remove-me");
        put(target, "keep.txt", "same");
        put(target, "new.txt", "added");
        put(target, "old.txt", "changed");

        var splicer = new DirSplicer();
        var ops = splicer.diff(base, target);
        // 2 puts (new + changed) + 0 deletes
        assertEquals(2, ops.size());

        // apply to a copy of base
        Path output = tmp.resolve("output");
        splicer.splice(base, ops, output);
        assertEquals("added", get(output, "new.txt"));
        assertEquals("changed", get(output, "old.txt"));
        assertEquals("same", get(output, "keep.txt"));
    }

    @Test
    void dirSpliceDeletesFile() throws Exception {
        Path base = tmp.resolve("b2");
        put(base, "a.txt", "one");
        put(base, "b.txt", "two");

        var splicer = new DirSplicer();
        List<DirSplicer.DirOp> ops = List.of(
                new DirSplicer.Delete("b.txt"),
                new DirSplicer.Put("c.txt", "three".getBytes(StandardCharsets.UTF_8)));
        Path output = tmp.resolve("o2");
        splicer.splice(base, ops, output);
        assertFalse(Files.exists(output.resolve("b.txt")));
        assertEquals("three", get(output, "c.txt"));
        assertEquals("one", get(output, "a.txt"));
    }

    @Test
    void dirSpliceRejectsPathEscape() throws Exception {
        Path base = tmp.resolve("b3");
        put(base, "a.txt", "x");
        var splicer = new DirSplicer();
        List<DirSplicer.DirOp> ops = List.of(
                new DirSplicer.Put("../escape.txt", "evil".getBytes(StandardCharsets.UTF_8)));
        Path output = tmp.resolve("o3");
        assertThrows(Exception.class, () -> splicer.splice(base, ops, output));
    }

    @Test
    void dirSpliceDoesNotModifyBase() throws Exception {
        Path base = tmp.resolve("b4");
        put(base, "a.txt", "original");
        var splicer = new DirSplicer();
        List<DirSplicer.DirOp> ops = List.of(
                new DirSplicer.Put("a.txt", "modified".getBytes(StandardCharsets.UTF_8)));
        Path output = tmp.resolve("o4");
        splicer.splice(base, ops, output);
        assertEquals("original", get(base, "a.txt"), "base must be untouched");
        assertEquals("modified", get(output, "a.txt"));
    }
}
