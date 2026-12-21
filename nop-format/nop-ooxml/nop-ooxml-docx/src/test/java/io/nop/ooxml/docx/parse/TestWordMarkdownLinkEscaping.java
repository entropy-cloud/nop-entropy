package io.nop.ooxml.docx.parse;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * F-format-misc-11 回归：Markdown 链接输出的 URL 与链接文本转义。
 * 修复前缺陷：①rel 目标（已是百分号编码）被再次 % → %25 双重编码；
 * ②链接文本含 ] 时截断链接。
 */
public class TestWordMarkdownLinkEscaping {

    @Test
    public void testAlreadyEncodedUrlNotDoubleEncoded() {
        // rels 中的已编码目标保持原样（修复前 a%20b.pdf → a%2520b.pdf）
        assertEquals("a%20b.pdf", WordXmlHelper.escapeLinkUrl("a%20b.pdf"));
        assertEquals("docs/%E4%B8%AD%E6%96%87.pdf", WordXmlHelper.escapeLinkUrl("docs/%E4%B8%AD%E6%96%87.pdf"));
    }

    @Test
    public void testBareSpaceAndParensAreEscaped() {
        assertEquals("a%20b.pdf", WordXmlHelper.escapeLinkUrl("a b.pdf"));
        assertEquals("f%281%29.pdf", WordXmlHelper.escapeLinkUrl("f(1).pdf"));
    }

    @Test
    public void testLinkTextBracketsEscaped() {
        assertEquals("a\\[b\\]c", WordXmlHelper.escapeLinkText("a[b]c"));
        assertEquals("back\\\\slash", WordXmlHelper.escapeLinkText("back\\slash"));
        assertEquals("plain", WordXmlHelper.escapeLinkText("plain"));
    }
}
