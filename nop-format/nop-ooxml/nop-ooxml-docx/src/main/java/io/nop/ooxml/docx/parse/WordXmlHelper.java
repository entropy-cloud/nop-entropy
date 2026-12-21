package io.nop.ooxml.docx.parse;

import io.nop.commons.util.IoHelper;
import io.nop.commons.util.MathHelper;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.IResource;
import io.nop.ooxml.common.model.ImageUrlMapper;
import io.nop.ooxml.docx.model.WordOfficePackage;
import io.nop.ooxml.docx.model.WordStylesPart;

import java.util.List;


public class WordXmlHelper {

    // 修改、优化后的RunStyle，重写equals
    private static class RunStyle {
        public boolean bold = false;
        public boolean italic = false;
        public boolean underline = false;
        public boolean strike = false;

        public RunStyle fromRun(XNode run, WordStylesPart styles) {
            if (run == null || !run.hasChild("w:rPr")) return this;
            XNode rPr = run.childByTag("w:rPr");
            if (rPr.hasChild("w:b")) bold = true;
            if (rPr.hasChild("w:i")) italic = true;
            if (rPr.hasChild("w:u")) underline = true;
            if (rPr.hasChild("w:strike")) strike = true;

            // 字符样式（w:rStyle）补充：直接 rPr 优先，样式未设置的属性回退到样式表定义
            if (styles != null) {
                XNode rStyle = rPr.childByTag("w:rStyle");
                if (rStyle != null) {
                    WordStylesPart.StyleInfo info = styles.getStyleInfo(rStyle.attrText("w:val"));
                    if (info != null) {
                        if (!bold && Boolean.TRUE.equals(info.bold)) bold = true;
                        if (!italic && Boolean.TRUE.equals(info.italic)) italic = true;
                    }
                }
            }
            return this;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (obj == null || getClass() != obj.getClass()) return false;
            RunStyle other = (RunStyle) obj;
            return bold == other.bold && italic == other.italic
                    && underline == other.underline && strike == other.strike;
        }

        @Override
        public int hashCode() {
            return (bold ? 1 : 0) | ((italic ? 1 : 0) << 1) | ((underline ? 1 : 0) << 2) | ((strike ? 1 : 0) << 3);
        }
    }

    public static void processNode(XNode node, StringBuilder sb, boolean forMarkdown, ImageUrlMapper imageUrlMapper) {
        processNode(node, sb, forMarkdown, imageUrlMapper, null);
    }

    public static void processNode(XNode node, StringBuilder sb, boolean forMarkdown, ImageUrlMapper imageUrlMapper,
                                   WordMarkdownContext ctx) {
        String tag = node.getTagName();
        if (tag.equals("w:t")) {
            if (!node.hasContent()) return;
            if (forMarkdown) {
                sb.append(StringHelper.escapeMarkdown(node.contentText()));
            } else {
                sb.append(node.contentText());
            }
        } else if (tag.equals("w:p")) {
            if (sb.length() > 0) sb.append('\n');

            if (forMarkdown) {
                // forMarkdown下：合并样式后的实现
                RunStyle lastStyle = null;
                StringBuilder runText = new StringBuilder();

                List<XNode> children = node.getChildren();
                for (int i = 0; i <= children.size(); i++) { // 多循环一轮，最后flush
                    XNode child = (i < children.size()) ? children.get(i) : null;
                    boolean isWr = (child != null && child.getTagName().equals("w:r"));
                    boolean isHyperlink = (child != null && child.getTagName().equals("w:hyperlink"));
                    RunStyle currStyle = null;
                    String text = null;

                    if (isWr) {
                        currStyle = new RunStyle().fromRun(child, ctx != null ? ctx.getStyles() : null);
                        StringBuilder rt = new StringBuilder();
                        for (XNode t : child.getChildren()) {
                            processNode(t, rt, forMarkdown, imageUrlMapper, ctx);
                        }
                        text = rt.toString();
                    }

                    boolean shouldFlush = false;
                    if (i == children.size()) {
                        shouldFlush = true;
                    } else if (isHyperlink) {
                        shouldFlush = runText.length() > 0;
                    } else if (!isWr) {
                        shouldFlush = runText.length() > 0;
                    } else if (runText.length() > 0 && lastStyle != null && !lastStyle.equals(currStyle)) {
                        shouldFlush = true;
                    }

                    if (shouldFlush && runText.length() > 0) {
                        flushRun(sb, runText, lastStyle);
                        lastStyle = null;
                    }

                    if (isWr && text != null && text.length() > 0) {
                        runText.append(text);
                        lastStyle = currStyle;
                    } else if (isHyperlink) {
                        appendHyperlink(child, sb, forMarkdown, imageUrlMapper, ctx);
                    } else if (child != null && !isWr) {
                        // 递归处理非w:r
                        processNode(child, sb, forMarkdown, imageUrlMapper, ctx);
                    }
                }
            } else {
                // 非forMarkdown，直接遍历所有子节点，顺序输出文本
                for (XNode child : node.getChildren()) {
                    processNode(child, sb, forMarkdown, imageUrlMapper, ctx);
                }
            }
        } else if (tag.equals("w:br")) {
            sb.append('\n');
        } else if (tag.equals("w:tab")) {
            if(!node.getParent().getTagName().equals("w:tabs")) {
                sb.append('\t');
            }
        } else if (tag.equals("w:drawing")) {
            if (forMarkdown && imageUrlMapper != null) {
                String imgUrl = extractImageUrl(node, imageUrlMapper);
                if (imgUrl != null && !imgUrl.isEmpty()) {
                    sb.append("![").append(extractImageAlt(node)).append("](").append(imgUrl).append(")");
                }
            }
        } else {
            for (XNode child : node.getChildren()) {
                processNode(child, sb, forMarkdown, imageUrlMapper, ctx);
            }
        }
    }

    /**
     * flush 一段同风格文本：边界空格保留在风格标记之外，避免 `Hello **world** foo` 变成 `Hello**world**foo`
     */
    private static void flushRun(StringBuilder sb, StringBuilder runText, RunStyle style) {
        String txt = runText.toString();
        runText.setLength(0);
        if (style == null) {
            sb.append(txt);
            return;
        }

        int start = 0, end = txt.length();
        while (start < end && isBoundarySpace(txt.charAt(start))) start++;
        while (end > start && isBoundarySpace(txt.charAt(end - 1))) end--;
        String core = txt.substring(start, end);

        sb.append(txt, 0, start);
        if (!core.isEmpty()) {
            sb.append(applyStyle(core, style));
        }
        sb.append(txt, end, txt.length());
    }

    private static boolean isBoundarySpace(char c) {
        return c == ' ' || c == '\t';
    }

    private static String applyStyle(String txt, RunStyle style) {
        if (style.underline) txt = "<u>" + txt + "</u>";
        if (style.strike) txt = "~~" + txt + "~~";
        if (style.bold && style.italic) {
            txt = "___" + txt + "___";
        } else if (style.bold) {
            txt = "**" + txt + "**";
        } else if (style.italic) {
            txt = "*" + txt + "*";
        }
        return txt;
    }

    private static void appendHyperlink(XNode hyperlinkNode, StringBuilder sb, boolean forMarkdown,
                                        ImageUrlMapper imageUrlMapper, WordMarkdownContext ctx) {
        String url = ctx != null ? ctx.getHyperlinkUrl(hyperlinkNode.attrText("r:id")) : null;
        StringBuilder text = new StringBuilder();
        for (XNode child : hyperlinkNode.getChildren()) {
            processNode(child, text, forMarkdown, imageUrlMapper, ctx);
        }
        String linkText = text.toString();
        if (url == null || url.isEmpty()) {
            // 无法解析目标时保留文字，不产出残缺链接
            sb.append(linkText);
            return;
        }
        sb.append('[').append(escapeLinkText(linkText)).append("](").append(escapeLinkUrl(url)).append(')');
    }

    static String escapeLinkUrl(String url) {
        // F-format-misc-11：rels 目标本就是百分号编码 URL，再替换 % → %25 会双重编码。
        // 仅对未编码的裸空格/括号补码（已编码串中的 % 保持原样）。
        return url.replace(" ", "%20")
                .replace("(", "%28").replace(")", "%29");
    }

    /**
     * 链接文本中的 [ ] \ 会破坏 Markdown 链接语法（] 截断链接），转义后拼接。
     */
    static String escapeLinkText(String text) {
        return text.replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
    }

    public static boolean isHyperlink(XNode node) {
        return node.getTagName().equals("w:hyperlink");
    }

    public static boolean isTable(XNode node) {
        return node.getTagName().equals("w:tbl");
    }

    public static boolean isDrawing(XNode node) {
        return node.getTagName().equals("w:drawing");
    }

    // 支持图片映射接口
    public static String getText(XNode node, boolean forMarkdown, ImageUrlMapper imageUrlMapper) {
        StringBuilder sb = new StringBuilder();
        getText(node, sb, forMarkdown, imageUrlMapper);
        return sb.toString();
    }

    public static void getText(XNode node, StringBuilder sb, boolean forMarkdown, ImageUrlMapper imageUrlMapper) {
        processNode(node, sb, forMarkdown, imageUrlMapper);
    }

    public static String getText(XNode node, boolean forMarkdown, ImageUrlMapper imageUrlMapper, WordMarkdownContext ctx) {
        StringBuilder sb = new StringBuilder();
        processNode(node, sb, forMarkdown, imageUrlMapper, ctx);
        return sb.toString();
    }

    // 保持兼容旧版
    public static String getText(XNode node) {
        return getText(node, false, null);
    }

    public static void getText(XNode node, StringBuilder sb) {
        getText(node, sb, false, null);
    }

    /**
     * 从w:drawing节点中提取rId, 用ImageUrlMapper获取url
     */
    public static String extractImageUrl(XNode drawingNode, ImageUrlMapper imageUrlMapper) {
        XNode blipNode = drawingNode.find(node -> "a:blip".equals(node.getTagName()));
        if (blipNode != null) {
            String rId = blipNode.attrText("r:embed");
            if (rId != null) {
                return imageUrlMapper.getImageUrl(rId);
            }
        }
        return null;
    }

    /**
     * 从w:drawing中提取图片alt文本：优先 wp:docPr 的 descr，缺省回退 name；均无则返回空串
     */
    public static String extractImageAlt(XNode drawingNode) {
        XNode docPr = drawingNode.find(node -> "wp:docPr".equals(node.getTagName()));
        if (docPr != null) {
            String descr = docPr.attrText("descr");
            if (descr == null || descr.isEmpty())
                descr = docPr.attrText("name");
            if (descr != null && !descr.isEmpty())
                return StringHelper.escapeMarkdown(descr);
        }
        return "";
    }

    public static XNode loadDocxXml(IResource resource) {
        WordOfficePackage pkg = new WordOfficePackage();
        try {
            pkg.loadFromResource(resource);

            XNode doc = pkg.getWordXml();

            return doc;
        } finally {
            IoHelper.safeCloseObject(pkg);
        }
    }

    public static String generateParaId() {
        // 32位十六进制 (8字节)，兼容Word Online
        return StringHelper.intToHex(MathHelper.random().nextInt());
    }
}
