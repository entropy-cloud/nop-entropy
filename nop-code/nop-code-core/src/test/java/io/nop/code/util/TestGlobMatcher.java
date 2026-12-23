package io.nop.code.core.util;

import org.junit.jupiter.api.Test;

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
}
