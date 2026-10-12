package io.nop.ooxml.markdown;

import io.nop.commons.util.FileHelper;
import io.nop.commons.util.IoHelper;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.IResource;
import io.nop.markdown.model.MarkdownDocument;
import io.nop.markdown.model.MarkdownSection;
import io.nop.markdown.table.TableToMarkdownConverter;
import io.nop.markdown.utils.MarkdownHelper;
import io.nop.ooxml.common.model.ImageUrlMapper;
import io.nop.ooxml.common.model.RelsImageUrlMapper;
import io.nop.ooxml.docx.DocxConstants;
import io.nop.ooxml.docx.model.WordNumberingPart;
import io.nop.ooxml.docx.model.WordOfficePackage;
import io.nop.ooxml.docx.model.WordStylesPart;
import io.nop.ooxml.docx.parse.WordMarkdownContext;
import io.nop.ooxml.docx.parse.WordTableParser;
import io.nop.ooxml.docx.parse.WordXmlHelper;
import io.nop.office.doc.model.WordTable;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Stack;

public class DocxToMarkdownConverter {
    private File imagesDir;

    public MarkdownDocument convertFromResource(IResource resource) {
        return convertFromResource(resource, null);
    }

    public MarkdownDocument convertFromResource(IResource resource, String imageBaseUrl) {
        WordOfficePackage pkg = new WordOfficePackage();
        try {
            pkg.loadFromResource(resource);

            if (imagesDir != null)
                pkg.saveImagesToDir(imagesDir);

            XNode doc = pkg.getWordXml();

            // 获取样式信息
            WordStylesPart stylesPart = pkg.getStyles();
            WordNumberingPart numberingPart = pkg.getNumbering();

            ImageUrlMapper urlMapper = new RelsImageUrlMapper(pkg.getRelsForPartPath(DocxConstants.PATH_WORD_DOCUMENT), imageBaseUrl);
            WordMarkdownContext ctx = new WordMarkdownContext(urlMapper,
                    pkg.getRelsForPartPath(DocxConstants.PATH_WORD_DOCUMENT), stylesPart);
            return convertFromNode(doc, urlMapper, stylesPart, numberingPart, ctx);
        } finally {
            IoHelper.safeCloseObject(pkg);
        }
    }

    public DocxToMarkdownConverter imagesDirPath(String path) {
        return imagesDir(FileHelper.resolveFile(path));
    }

    public DocxToMarkdownConverter imagesDir(File imagesDir) {
        this.imagesDir = imagesDir;
        return this;
    }

    public MarkdownDocument convertFromNode(XNode node, ImageUrlMapper urlMapper, WordStylesPart stylesPart) {
        return convertFromNode(node, urlMapper, stylesPart, null, new WordMarkdownContext(urlMapper, null, stylesPart));
    }

    public MarkdownDocument convertFromNode(XNode node, ImageUrlMapper urlMapper, WordStylesPart stylesPart,
                                            WordNumberingPart numberingPart, WordMarkdownContext ctx) {
        MarkdownDocument doc = new MarkdownDocument();
        XNode bodyNode = node.childByTag("w:body");
        if (bodyNode == null)
            return doc;

        Stack<MarkdownSection> sectionStack = new Stack<>();
        MarkdownSection root = new MarkdownSection();
        sectionStack.push(root);
        doc.setRootSection(root);

        StringBuilder currentText = new StringBuilder();
        ListState listState = new ListState();

        for (XNode child : bodyNode.getChildren()) {
            if ("w:p".equals(child.getTagName())) {
                // 先读取段落样式，然后基于样式信息进行处理
                ParagraphStyle paragraphStyle = readParagraphStyle(child, stylesPart, numberingPart);
                handleParagraph(child, ctx, sectionStack, currentText, paragraphStyle, listState);
            } else if ("w:tbl".equals(child.getTagName())) {
                // 处理表格前重置列表状态
                listState.reset();
                handleTable(child, currentText, ctx);
            }
        }

        if (currentText.length() > 0) {
            appendTextToCurrentSection(sectionStack.peek(), currentText);
        }

        return doc;
    }

    /**
     * 读取段落样式信息，正确处理outlineLevel的优先级
     */
    private ParagraphStyle readParagraphStyle(XNode paraNode, WordStylesPart stylesPart, WordNumberingPart numberingPart) {
        XNode pPr = paraNode.childByTag("w:pPr");

        // 1. 优先检查当前段落的直接大纲级别定义
        Integer directOutlineLevel = null;
        XNode pStyle = null;
        if (pPr != null) {
            XNode directOutlineLvl = pPr.childByTag("w:outlineLvl");
            if (directOutlineLvl != null) {
                String val = directOutlineLvl.attrText("w:val");
                if (val != null) {
                    try {
                        directOutlineLevel = Integer.parseInt(val);
                    } catch (NumberFormatException e) {
                        // 忽略
                    }
                }
            }
            pStyle = pPr.childByTag("w:pStyle");
        }

        // 2. 读取样式ID和样式信息
        String styleId = null;
        String styleName = null;
        Integer styleOutlineLevel = null;
        WordStylesPart.StyleInfo styleInfo = null;

        if (pStyle != null) {
            styleId = pStyle.attrText("w:val");

            if (stylesPart != null && styleId != null) {
                styleInfo = stylesPart.getStyleInfo(styleId);
                if (styleInfo != null) {
                    styleName = styleInfo.styleName;
                    styleOutlineLevel = styleInfo.outlineLevel;
                }
            }
        }

        // 3. 确定最终的大纲级别（直接定义优先于样式定义）
        Integer finalOutlineLevel = directOutlineLevel != null ? directOutlineLevel : styleOutlineLevel;
        int headingLevel = 0;
        if (finalOutlineLevel != null && finalOutlineLevel >= 0 && finalOutlineLevel < 9) {
            headingLevel = Math.min(finalOutlineLevel + 1, 6);
        }
        // outlineLvl=9 是 Word 的正文级别（body text），不产生标题

        // 4. 检查列表信息：段落直接 numPr 优先，其次样式级 numPr，最后 numbering.xml 的 pStyle 反查
        String numId = null;
        int listLevel = 0;
        if (pPr != null) {
            XNode numPr = pPr.childByTag("w:numPr");
            if (numPr != null) {
                XNode numIdNode = numPr.childByTag("w:numId");
                if (numIdNode != null)
                    numId = numIdNode.attrText("w:val");
                listLevel = parseIlvl(numPr);
            }
        }
        if (numId == null && styleInfo != null && styleInfo.numberingId != null) {
            numId = styleInfo.numberingId;
            if (styleInfo.numberingLevel != null)
                listLevel = styleInfo.numberingLevel;
        }
        if (numId == null && styleId != null && numberingPart != null) {
            numId = numberingPart.findNumIdByParagraphStyle(styleId);
        }

        boolean isListItem = numId != null && !"0".equals(numId);
        boolean isOrdered = false;
        int start = 1;
        if (isListItem && numberingPart != null) {
            WordNumberingPart.LevelInfo levelInfo = numberingPart.findLevel(numId, listLevel);
            if (levelInfo != null) {
                isOrdered = levelInfo.isOrdered();
                start = levelInfo.start;
            }
        }

        return new ParagraphStyle(styleId, styleName, headingLevel, isListItem, isOrdered, listLevel, numId, start);
    }

    private static int parseIlvl(XNode numPr) {
        XNode ilvl = numPr.childByTag("w:ilvl");
        if (ilvl != null) {
            String val = ilvl.attrText("w:val");
            if (val != null) {
                try {
                    return Integer.parseInt(val);
                } catch (NumberFormatException e) {
                    // 忽略格式错误
                }
            }
        }
        return 0; // 默认为0级
    }

    private void handleParagraph(XNode paraNode, WordMarkdownContext ctx, Stack<MarkdownSection> sectionStack,
                                 StringBuilder currentText, ParagraphStyle paragraphStyle,
                                 ListState listState) {
        if (paragraphStyle.headingLevel > 0) {
            // 遇到标题时重置列表状态
            listState.reset();
            if (currentText.length() > 0) {
                appendTextToCurrentSection(sectionStack.peek(), currentText);
            }
            createNewSection(paraNode, ctx, sectionStack, paragraphStyle.headingLevel);
        } else if (paragraphStyle.isListItem) {
            // 列表项处理
            handleListItem(paraNode, ctx, currentText, paragraphStyle, listState);
        } else {
            // 普通段落：重置列表状态
            listState.reset();
            String text = extractParagraphText(paraNode, ctx);
            if (!text.isEmpty()) {
                if (currentText.length() > 0) {
                    currentText.append("\n\n");
                }
                currentText.append(text);
            }
        }
    }

    private void handleListItem(XNode paraNode, WordMarkdownContext ctx,
                                StringBuilder currentText, ParagraphStyle paragraphStyle, ListState listState) {
        int listLevel = paragraphStyle.listLevel;
        // 只在列表层级下降时添加空行（从子列表回到父列表时）
        if (listState.inList() && listLevel < listState.currentLevel()) {
            currentText.append("\n");
        }

        // 在任何列表项开始前加空行（确保换行）
        if (currentText.length() > 0) {
            currentText.append("\n");
        }

        // 生成缩进（每级2空格）
        String indent = "  ".repeat(listLevel);
        String listItemText = extractParagraphText(paraNode, ctx);

        String marker;
        if (paragraphStyle.isOrdered) {
            int count = listState.nextOrderedCount(paragraphStyle.numId, listLevel, paragraphStyle.start);
            marker = count + ". ";
        } else {
            marker = "- ";
        }

        currentText.append(indent).append(marker).append(listItemText);
        listState.enterList(listLevel);
    }

    /**
     * 列表上下文：当前层级 + 有序编号计数器（按 numId:ilvl 计数，脱离列表上下文时清零）
     */
    private static class ListState {
        private int currentLevel = -1; // -1表示不在列表中
        private final Map<String, Integer> orderedCounters = new HashMap<>();

        boolean inList() {
            return currentLevel != -1;
        }

        int currentLevel() {
            return currentLevel;
        }

        void enterList(int level) {
            currentLevel = level;
        }

        void reset() {
            currentLevel = -1;
            orderedCounters.clear();
        }

        int nextOrderedCount(String numId, int ilvl, int start) {
            String key = numId + ":" + ilvl;
            int count = orderedCounters.getOrDefault(key, start - 1) + 1;
            orderedCounters.put(key, count);
            return count;
        }
    }

    /**
     * 段落样式信息封装类，包含完整的优先级信息
     */
    private static class ParagraphStyle {
        final String styleId;
        final String styleName;
        final int headingLevel;            // 计算后的标题级别(1-6)，0=非标题
        final boolean isListItem;
        final boolean isOrdered;
        final int listLevel;
        final String numId;
        final int start;

        ParagraphStyle(String styleId, String styleName, int headingLevel,
                       boolean isListItem, boolean isOrdered, int listLevel, String numId, int start) {
            this.styleId = styleId;
            this.styleName = styleName;
            this.headingLevel = headingLevel;
            this.isListItem = isListItem;
            this.isOrdered = isOrdered;
            this.listLevel = listLevel;
            this.numId = numId;
            this.start = start;
        }

        @Override
        public String toString() {
            return String.format("ParagraphStyle{styleId='%s', headingLevel=%d, listItem=%b, ordered=%b, level=%d}",
                    styleId, headingLevel, isListItem, isOrdered, listLevel);
        }
    }

    private void createNewSection(XNode headingNode, WordMarkdownContext ctx, Stack<MarkdownSection> sectionStack, int level) {
        String title = extractParagraphText(headingNode, ctx);

        // 空标题段（仅书签等不可见内容）：不产生空章节
        if (title.trim().isEmpty()) {
            return;
        }

        // Pop stack until we reach appropriate parent level
        while (sectionStack.size() > 1 && sectionStack.peek().getLevel() >= level) {
            sectionStack.pop();
        }

        title = MarkdownHelper.removeStyle(title);
        MarkdownSection newSection = new MarkdownSection();
        newSection.setLevel(level);
        newSection.setTitle(title);

        sectionStack.peek().addChild(newSection);
        sectionStack.push(newSection);
    }

    private void handleTable(XNode tableNode, StringBuilder currentText, WordMarkdownContext ctx) {
        WordTable table = new WordTableParser().forMarkdown(true).markdownContext(ctx).parseTable(tableNode);
        currentText.append("\n"); // 多插入一个空行，否则有些Markdown渲染器不识别
        new TableToMarkdownConverter().convertToMarkdown(table, currentText);
    }

    private void appendTextToCurrentSection(MarkdownSection section, StringBuilder currentText) {
        if (section.getText() == null || section.getText().isEmpty()) {
            section.setText(currentText.toString());
        } else {
            section.setText(section.getText() + "\n\n" + currentText);
        }
        currentText.setLength(0); // Clear buffer
    }

    private String extractParagraphText(XNode paraNode, WordMarkdownContext ctx) {
        return WordXmlHelper.getText(paraNode, true, ctx.getImageUrlMapper(), ctx);
    }
}
