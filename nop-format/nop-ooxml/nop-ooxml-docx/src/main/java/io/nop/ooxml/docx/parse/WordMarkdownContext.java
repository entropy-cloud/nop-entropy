package io.nop.ooxml.docx.parse;

import io.nop.ooxml.common.model.OfficeRelsPart;
import io.nop.ooxml.common.model.ImageUrlMapper;
import io.nop.ooxml.docx.model.WordStylesPart;

/**
 * docx→Markdown 文本提取的上下文：图片 URL 映射 + 超链接关系 + 字符样式表。
 * 三者均可为 null（保持旧的纯文本行为）。
 */
public class WordMarkdownContext {
    private final ImageUrlMapper imageUrlMapper;
    private final OfficeRelsPart hyperlinkRels;
    private final WordStylesPart styles;

    public WordMarkdownContext(ImageUrlMapper imageUrlMapper, OfficeRelsPart hyperlinkRels, WordStylesPart styles) {
        this.imageUrlMapper = imageUrlMapper;
        this.hyperlinkRels = hyperlinkRels;
        this.styles = styles;
    }

    public ImageUrlMapper getImageUrlMapper() {
        return imageUrlMapper;
    }

    /**
     * 解析 w:hyperlink 的 r:id 到目标 URL；rels 缺失或无该关系时返回 null
     */
    public String getHyperlinkUrl(String rId) {
        if (hyperlinkRels == null || rId == null)
            return null;
        return hyperlinkRels.getTarget(rId);
    }

    public WordStylesPart getStyles() {
        return styles;
    }
}
