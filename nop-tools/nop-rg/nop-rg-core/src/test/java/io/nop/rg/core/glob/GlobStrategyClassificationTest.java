package io.nop.rg.core.glob;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 5 item 20（plan 2574 Phase D）+ globset-parity Wave G1–G3（plan 2589）：
 * GlobSet 策略分类——分类正确性 + 快路径与全 SLOW 冻结参考实现（SlowReferenceGlob）逐路径对拍。
 */
public class GlobStrategyClassificationTest {

    // ---- 分类正确性：每族至少一例 ----

    @Test
    public void testClassificationKinds() {
        assertEquals(GlobMatcher.Kind.EXTENSION, GlobMatcher.classify("*.java").kind());
        assertEquals(GlobMatcher.Kind.EXTENSION, GlobMatcher.classify("*.tar.gz").kind());
        assertEquals(GlobMatcher.Kind.EXTENSION, GlobMatcher.classify("*.").kind());
        assertEquals(GlobMatcher.Kind.LITERAL_BASENAME, GlobMatcher.classify("Makefile").kind());
        assertEquals(GlobMatcher.Kind.LITERAL_BASENAME, GlobMatcher.classify(".gitignore").kind());
        assertEquals(GlobMatcher.Kind.LITERAL_PATH, GlobMatcher.classify("src/Main.java").kind());
        assertEquals(GlobMatcher.Kind.LITERAL_PATH, GlobMatcher.classify("a/b/c").kind());
        // Wave G2：前导 **/ 分解（REST 不含 '/'、非空、非 **）
        assertEquals(GlobMatcher.Kind.RECURSIVE_EXTENSION, GlobMatcher.classify("**/*.java").kind());
        assertEquals(GlobMatcher.Kind.RECURSIVE_EXTENSION, GlobMatcher.classify("**/*.tar.gz").kind());
        assertEquals(GlobMatcher.Kind.RECURSIVE_LITERAL_BASENAME, GlobMatcher.classify("**/Makefile").kind());
        assertEquals(GlobMatcher.Kind.RECURSIVE_SEGMENT, GlobMatcher.classify("**/File7*").kind());
        assertEquals(GlobMatcher.Kind.RECURSIVE_SEGMENT, GlobMatcher.classify("**/a?c").kind());
        assertEquals(GlobMatcher.Kind.RECURSIVE_SEGMENT, GlobMatcher.classify("**/*").kind());
        // 前导 **/ 分解的 guard：REST 为 ** / 空 / 含 '/' 时不分解
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("**/**").kind());
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("**/").kind());
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("**/a/b").kind());
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("a/**/z").kind());
        // 通配/转义/brace 形态落 SLOW
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("a?c").kind());
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("*Makefile").kind()); // 后缀不以 '.' 开头
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("a\\*b").kind());
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("*.{java,kt}").kind());
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("[abc]x").kind());
        // 带斜杠的 *.java（路径形态）不走扩展名快路径（扩展名集语义是 basename）
        assertEquals(GlobMatcher.Kind.SLOW, GlobMatcher.classify("a/*.java").kind());
    }

    // ---- 快路径与全慢路径（冻结参考实现）语义一致（含 exclude 语义与优先级）----

    private static boolean slowReference(List<String> globs, String path) {
        List<SlowReferenceGlob> includes = new ArrayList<>();
        List<SlowReferenceGlob> excludes = new ArrayList<>();
        for (String glob : globs) {
            if (glob.isEmpty()) {
                continue;
            }
            if (glob.startsWith("!")) {
                excludes.add(SlowReferenceGlob.compile(glob.substring(1)));
            } else {
                includes.add(SlowReferenceGlob.compile(glob));
            }
        }
        for (SlowReferenceGlob e : excludes) {
            if (e.matches(path)) {
                return false;
            }
        }
        if (includes.isEmpty()) {
            return true;
        }
        for (SlowReferenceGlob i : includes) {
            if (i.matches(path)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testFastPathMatchesSlowReference() {
        // 扩展名（含 basename 恰为后缀：'*' 匹配空串语义）、字面量 basename/path、混合、
        // Wave G2 递归分解形态（**/*.ext、**/literal、**/含通配末段）
        List<List<String>> cases = List.of(
                List.of("*.java"),
                List.of("*.tar.gz", "!*.bak"),
                List.of("**/*.tar.gz", "!**/*.bak"), // 多点扩展名（递归/普通两族）
                List.of("Makefile"),
                List.of("src/Main.java"),
                List.of("**/*.java"),
                List.of("**/Makefile"),
                List.of("**/File7*"),
                List.of("**/*Test.java", "!**/*.md"),
                List.of("*.java", "!*Test.java"), // exclude SLOW + include EXT
                List.of("!*.java"), // 仅负则
                List.of("Makefile", "*.md", "docs/*.md"),
                List.of("!Makefile", "*.md"),
                List.of("!**/*.java")); // 仅负则递归扩展名
        String[] paths = {"Main.java", "a/b/Main.java", ".java", "x.tar.gz", "x.tar.gz.bak",
                "Makefile", "a/Makefile", "src/Main.java", "notes.md", "docs/notes.md",
                "Main.java.bak", "README", "", "File7x", "a/b/File7abc", "a/File7/",
                "a/Test.java", "b/c/Test.md", "a/b/", "/", "//", "a//b"};
        for (List<String> globs : cases) {
            GlobMatcher fast = GlobMatcher.of(globs);
            for (String path : paths) {
                assertEquals(slowReference(globs, path), fast.accept(path),
                        () -> "globs=" + globs + " path=" + path);
            }
        }
    }

    @Test
    public void testFuzzFastVsSlowEquivalence() {
        Random random = new Random(99);
        String[] segments = {"a", "ab", "Main.java", "notes.md", "Makefile", "x.tar.gz", "b.c", "*Test.java"};
        String[] patternForms = {"*.java", "*.md", "Makefile", "src/Main.java", "**/*.java",
                "a?c", "*Test.java", "*.tar.gz", "!*.java", "*.b.c", "src/*.java", "a/**/z",
                "x[ab]y", "*.java",
                // Wave G2 形态
                "**/Makefile", "**/File7*", "**/*", "**/a?c", "**/x.tar.gz", "**/*.md", "**/"};
        for (int iter = 0; iter < 800; iter++) {
            List<String> globs = new ArrayList<>();
            int n = 1 + random.nextInt(3);
            for (int i = 0; i < n; i++) {
                String form = patternForms[random.nextInt(patternForms.length)];
                globs.add(random.nextBoolean() ? form : "!" + form);
            }
            GlobMatcher fast = GlobMatcher.of(globs);
            for (int k = 0; k < 8; k++) {
                StringBuilder sb = new StringBuilder();
                int depth = random.nextInt(3);
                for (int d = 0; d <= depth; d++) {
                    if (d > 0) {
                        sb.append('/');
                    }
                    if (d > 0 && random.nextInt(6) == 0) {
                        continue; // 偶发空段（连续 '/'），钉死空段跳过语义
                    }
                    sb.append(segments[random.nextInt(segments.length)]);
                }
                if (random.nextInt(8) == 0) {
                    sb.append('/'); // 偶发尾随 '/'（末段语义）
                }
                String path = sb.toString();
                assertEquals(slowReference(globs, path), fast.accept(path),
                        () -> "globs=" + globs + " path=" + path);
            }
        }
    }

    @Test
    public void testEmptyGlobListAcceptsAll() {
        assertTrue(GlobMatcher.of(List.of()).accept("anything/x.java"));
        assertFalse(GlobMatcher.of(List.of("!*.java")).accept("X.java"));
        assertTrue(GlobMatcher.of(List.of("!*.java")).accept("X.md"));
    }

    // ---- Wave G2 语义钉子（设计文档决策 2 的约束）----

    @Test
    public void testRecursivePrefixSemantics() {
        // **/foo 命中裸 foo（** 消耗零段）
        assertTrue(GlobMatcher.of(List.of("**/foo")).accept("foo"));
        assertTrue(GlobMatcher.of(List.of("**/foo")).accept("a/b/foo"));
        // **/*.java 命中根级 .java（'*' 匹配空串：basename 恰为 ".java"）
        assertTrue(GlobMatcher.of(List.of("**/*.java")).accept(".java"));
        // 尾随 '/' 路径：末段语义（空段跳过）
        assertTrue(GlobMatcher.of(List.of("**/foo")).accept("a/b/foo/"));
        assertTrue(GlobMatcher.of(List.of("**/*.java")).accept("a/x.java/"));
        // 空末段（全斜杠路径）不命中
        assertFalse(GlobMatcher.of(List.of("**/foo")).accept("///"));
        // 尾部 a/** 仍要求至少一段
        assertFalse(GlobMatcher.of(List.of("a/**")).accept("a"));
        assertTrue(GlobMatcher.of(List.of("a/**")).accept("a/b"));
    }

    // ---- Wave G1 后缀快路径语义钉子（决策 1/5 的单模式入口）----

    @Test
    public void testStarSuffixSingleGlobEquivalence() {
        String[] patterns = {"*.java", "*.tar.gz", "*.", "*", "*Makefile", "a*b", "*x[a,b]"}; // 后两个非快路径形态，走通用区间匹配
        String[] paths = {"Main.java", ".java", "x.tar.gz", "Makefile", "a/Makefile", "",
                "a/", "abc", "*Test.java", "x[a,b]", "axb"};
        for (String pattern : patterns) {
            SlowReferenceGlob ref = SlowReferenceGlob.compile(pattern);
            CompiledGlob fast = CompiledGlob.compile(pattern);
            for (String path : paths) {
                assertEquals(ref.matches(path), fast.matches(path),
                        () -> "pattern=" + pattern + " path=" + path);
            }
        }
        // 快路径形态确实命中/排除
        assertTrue(CompiledGlob.compile("*.java").matches("a/b/C.java"));
        assertFalse(CompiledGlob.compile("*.java").matches("a/b/C.class"));
        assertTrue(CompiledGlob.compile("*").matches("anything"));
    }

    // ---- Wave G3 长度位掩码预滤：等价性（命中/不命中结果不变）----

    @Test
    public void testLiteralLengthMaskEquivalence() {
        GlobMatcher m = GlobMatcher.of(List.of("Makefile", "a/very/long/literal/path.yaml", "x"));
        assertTrue(m.accept("Makefile"));
        assertTrue(m.accept("x"));
        assertFalse(m.accept("Makefil"));
        assertFalse(m.accept("a/very/long/literal/path.YAML"));
        assertTrue(m.accept("a/very/long/literal/path.yaml"));
        // 位掩码碰撞域（len & 63）内的长度不匹配路径仍被正确拒绝
        assertFalse(m.accept("y"));
    }
}
