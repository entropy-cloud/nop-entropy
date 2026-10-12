package io.nop.ooxml.markdown;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.impl.ClassPathResource;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docx→Markdown 特性回归：fixture 由 test-resources 下 gen_docx_fixture.py 生成，
 * 覆盖有序/无序/样式驱动列表、行内格式边界空格、超链接、表格合并单元格、图片 alt、
 * outlineLvl=9 正文特判、空标题段跳过。
 */
public class TestDocxToMarkdownConverter extends BaseTestCase {
    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private String convert() {
        IResource resource = new ClassPathResource("classpath:docx/features.docx");
        return new DocxToMarkdownConverter().convertFromResource(resource).toText();
    }

    @Test
    public void testOrderedList() {
        String md = convert();
        assertTrue(md.contains("1. Ordered item 1"), md);
        assertTrue(md.contains("2. Ordered item 2"), md);
        assertTrue(md.contains("3. Ordered item 3"), md);
    }

    @Test
    public void testStyleDrivenBulletList() {
        String md = convert();
        // List Bullet 2 / List Bullet 均为样式级 numPr，缩进层级不同
        assertTrue(md.contains("- Bullet item A"), md);
        assertTrue(md.contains("- Bullet item B"), md);
        assertTrue(md.contains("- Bullet plain 1"), md);
        assertTrue(md.contains("- Bullet plain 2"), md);
    }

    @Test
    public void testInlineStyleBoundarySpaces() {
        String md = convert();
        // run 边界空格保留在风格标记之外
        assertTrue(md.contains("Hello **world** foo"), md);
        assertTrue(md.contains("*italic*"), md);
        assertTrue(md.contains("___both___"), md);
        assertTrue(md.contains("~~strike~~"), md);
        assertFalse(md.contains("Hello**world**"), md);
    }

    @Test
    public void testHyperlink() {
        String md = convert();
        assertTrue(md.contains("[the Nop project](https://github.com/nop-platform/nop-entropy)"), md);
        assertFalse(md.contains("Visitthe"), md);
    }

    @Test
    public void testTableWithMergedCells() {
        String md = convert();
        // 表头 3 列；垂直合并（H3 跨 3 行）与水平合并（a+b）在 python-docx 语义下
        // 保留合并前的全部文本（多段落换行转空格），表头不再借位、数据行不再缺列
        assertTrue(md.contains("|H1|H2|H3 c f|"), md);
        assertTrue(md.contains("|a b| | |"), md);
        assertTrue(md.contains("|d|e| |"), md);
        // vMerge 延续格按网格列定位（此前用 XML 子节点索引，前置 gridSpan 会错位缺列）
        long tableRows = md.lines().filter(l -> l.startsWith("|")).count();
        assertTrue(tableRows >= 4, md); // 表头 + 分隔线 + 2 数据行，全部 3 列
    }

    @Test
    public void testImageAltText() {
        String md = convert();
        assertTrue(md.contains("![A red test rectangle](media/image1.png)"), md);
    }

    @Test
    public void testOutlineLevel9IsBodyText() {
        String md = convert();
        // outlineLvl=9 是 Word 正文级别，不产生标题
        assertFalse(md.contains("#######"));
        assertTrue(md.contains("Body level paragraph with outlineLvl 9"), md);
        int idx = md.indexOf("Body level paragraph");
        String before = md.substring(0, idx);
        assertFalse(before.endsWith("#"), md);
    }

    @Test
    public void testEmptyHeadingSkipped() {
        String md = convert();
        // 空标题段不产生 "## " 空行
        assertFalse(md.lines().anyMatch(l -> l.trim().matches("#+")), md);
    }

    @Test
    public void testCharStyleBold() {
        String md = convert();
        // 字符样式 EmphChar（rStyle 引用，样式表定义 bold）
        assertTrue(md.contains("Char style **emphasized** end"), md);
    }
}
