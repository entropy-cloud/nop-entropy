package io.nop.code.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N12.1 (plan 42)：GlobMatcher 单点实现直接单测（R1 M2——提取前无直接覆盖，
 * 行为回归只由引擎间接测试承载）。语义：`**` 跨任意段、`*` 段内（可多星）、
 * 其余字符字面。
 */
public class TestGlobMatcher {

    @Test
    void testCrossSegmentDoubleStar() {
        assertTrue(GlobMatcher.matches("**/*.xmeta", "a/b/c.xmeta"));
        assertTrue(GlobMatcher.matches("**/*.xmeta", "c.xmeta"));
        assertTrue(GlobMatcher.matches("**/xmeta/**", "a/xmeta/b.f"));
        assertTrue(GlobMatcher.matches("**/xmeta/**", "xmeta/b.f"));
        assertFalse(GlobMatcher.matches("**/xmeta/**", "a/meta/b.f"));
    }

    @Test
    void testIntraSegmentSingleAndMultiStar() {
        assertTrue(GlobMatcher.matches("*.java", "A.java"));
        assertFalse(GlobMatcher.matches("*.java", "a/b.java"));
        assertTrue(GlobMatcher.matches("*Nop*BizModel.java", "NopUserBizModel.java"),
                "multi-star segment: * matches zero or more chars");
        assertTrue(GlobMatcher.matches("a*c*e", "abcde"));
        assertTrue(GlobMatcher.matches("a*c*e", "ace"),
                "single star may match zero chars (standard glob semantics)");
        assertFalse(GlobMatcher.matches("a*c*e", "abde"), "missing e must not match");
    }

    @Test
    void testLiteralSegmentsExact() {
        assertTrue(GlobMatcher.matches("docs/guide.md", "docs/guide.md"));
        assertFalse(GlobMatcher.matches("docs/guide.md", "docs/sub/guide.md"));
        assertFalse(GlobMatcher.matches("docs/guide.md", "docs/guide.md.bak"));
    }

    @Test
    void testLiteralSegmentExactness() {
        // {base} 模板记号属 DSL 语义（引擎 matchesToken），GlobMatcher 只认字面
        assertTrue(GlobMatcher.matches("gen/UserBase.java", "gen/UserBase.java"));
        assertFalse(GlobMatcher.matches("gen/UserBase.java", "gen/UserBaseEx.java"));
    }

    @Test
    void testCompiledMatchesSingleShotSemantics() {
        String[] globs = {"**/*.xmeta", "**/xmeta/**", "*.java", "*Nop*BizModel.java",
                "a*c*e", "docs/guide.md", "gen/UserBase.java", "**/*", "docs/**/a*.xml"};
        String[] paths = {"a/b/c.xmeta", "c.xmeta", "a/xmeta/b.f", "xmeta/b.f",
                "A.java", "a/b.java", "NopUserBizModel.java", "abcde", "ace",
                "abde", "docs/guide.md", "docs/sub/guide.md", "docs/guide.md.bak",
                "docs/a.xml", "docs/x/y/a1.xml", "docs/x/y/b1.xml",
                "gen/UserBase.java", "gen/UserBaseEx.java", ""};
        for (String glob : globs) {
            GlobMatcher.Compiled compiled = GlobMatcher.compile(glob);
            for (String path : paths) {
                boolean expected = GlobMatcher.globSegs(glob.split("/"), 0, path.split("/"), 0);
                assertEquals(expected, compiled.matches(path),
                        "compiled glob must be equivalent: glob=" + glob + ", path=" + path);
            }
        }
    }
}
