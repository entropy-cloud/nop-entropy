/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.ooxml.docx.parse;

import io.nop.api.core.convert.ConvertHelper;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.xml.XNode;
import io.nop.ooxml.common.model.ImageUrlMapper;
import io.nop.ooxml.docx.DocxConstants;
import io.nop.office.doc.model.WordTable;
import io.nop.office.doc.model.WordTableCell;
import io.nop.office.doc.model.WordTableRow;
import io.nop.office.model.WordBorderStyle;
import io.nop.office.model.WordCellStyle;
import io.nop.office.model.constants.OfficeLineStyle;
import io.nop.office.model.constants.OfficeVerticalAlignment;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/*
 <w:tbl>
 <w:tblPr><w:tblW w:w="9638" w:type="dxa"/><w:jc w:val="left"/><w:tblInd w:w="50" w:type="dxa"/>
    <w:tblBorders>
       <w:top w:val="single" w:sz="2" w:space="0" w:color="000001"/>
      <w:left w:val="single" w:sz="2"  w:space="0" w:color="000001"/>
    <w:bottom w:val="single" w:sz="2" w:space="0"  w:color="000001"/>
 <w:insideH w:val="single" w:sz="2" w:space="0" w:color="000001"/>
 </w:tblBorders>
 <w:tblCellMar>
    <w:top w:w="55" w:type="dxa"/>
    <w:left w:w="48" w:type="dxa"/>
    <w:bottom w:w="55" w:type="dxa"/>
    <w:right w:w="55" w:type="dxa"/>
 </w:tblCellMar>
 </w:tblPr>
 <w:tblGrid><w:gridCol w:w="3212"/><w:gridCol w:w="3212"/><w:gridCol w:w="3213"/></w:tblGrid>
 <w:tr><w:trPr/>
 <w:tc>
 <w:tcPr><w:tcW w:w="3212" w:type="dxa"/><w:vMerge w:val="restart"/>
 <w:tcBorders>
    <w:top w:val="single" w:sz="2" w:space="0" w:color="000001"/>
    <w:left w:val="single" w:sz="2" w:space="0" w:color="000001"/>
    <w:bottom w:val="single" w:sz="2" w:space="0" w:color="000001"/>
    <w:insideH w:val="single" w:sz="2" w:space="0" w:color="000001"/>
 </w:tcBorders>
 <w:shd w:fill="auto" w:val="clear"/>
 <w:tcMar>
 <w:left w:w="48" w:type="dxa"/>
 </w:tcMar>
 </w:tcPr>
 <w:p><w:pPr><w:pStyle w:val="Style19"/><w:rPr/></w:pPr>
 <w:r><w:rPr/></w:r></w:p>
 </w:tc>
 </w:tr>
 </w:tbl>
 */
public class WordTableParser {
    public static final double DEFAULT_WIDTH = 72.0;

    private ImageUrlMapper urlMapper;
    private boolean forMarkdown;
    private WordMarkdownContext markdownContext;

    /**
     * WI3: optional sink that receives inline cell styles (tcPr borders/shading/
     * vAlign) generated as WordCellStyle entries. When null (legacy callers), cell
     * style parsing is skipped entirely and behavior is unchanged.
     */
    private Consumer<WordCellStyle> cellStyleSink;
    private String styleIdPrefix = "";

    /**
     * WI4: optional comment resolver (comment id -> comment text). When null (legacy
     * callers), xpt:table annotation detection is skipped entirely and behavior is
     * unchanged (a package without a comments part degrades silently).
     */
    private Function<String, String> commentResolver;

    /**
     * WI4: optional sink that receives degradation skip details (e.g. a dangling
     * commentReference that resolves to no comment). Mirrors {@link #cellStyleSink}.
     */
    private Consumer<String> skipSink;

    public WordTableParser imageUrlMapper(ImageUrlMapper urlMapper) {
        this.urlMapper = urlMapper;
        return this;
    }

    public WordTableParser markdownContext(WordMarkdownContext ctx) {
        this.markdownContext = ctx;
        return this;
    }

    public WordTableParser forMarkdown(boolean forMarkdown) {
        this.forMarkdown = forMarkdown;
        return this;
    }

    public WordTableParser cellStyleSink(Consumer<WordCellStyle> cellStyleSink) {
        this.cellStyleSink = cellStyleSink;
        return this;
    }

    public WordTableParser styleIdPrefix(String styleIdPrefix) {
        this.styleIdPrefix = styleIdPrefix == null ? "" : styleIdPrefix;
        return this;
    }

    public WordTableParser commentResolver(Function<String, String> commentResolver) {
        this.commentResolver = commentResolver;
        return this;
    }

    public WordTableParser skipSink(Consumer<String> skipSink) {
        this.skipSink = skipSink;
        return this;
    }

    public WordTable parseTable(XNode tblNode) {
        WordTable tbl = new WordTable();
        XNode tblPr = tblNode.childByTag("w:tblPr");
        XNode tblBorders = tblPr == null ? null : tblPr.childByTag("w:tblBorders");

        int i, n = tblNode.getChildCount();
        int rowIndex = 0;
        for (i = 0; i < n; i++) {
            XNode child = tblNode.child(i);
            String name = child.getTagName();
            if (name.equals("w:tr")) {
                parseRow(rowIndex, child, tbl, tblBorders);
                rowIndex++;
            }
        }

        parseCols(tblNode, tbl);
        applyTableAnnotation(tblNode, tbl);
        return tbl;
    }

    /**
     * WI4/T2: the first row's first cell carrying a w:commentReference whose comment
     * text contains the xpt:table marker flags this top-level table as an XPT
     * template table (table.model.renderType = "xpt"). Comment markers nested inside
     * a nested w:tbl of that cell do not count (nested tables have no model object
     * to carry a marker). Without a comment resolver (no comments part) this degrades
     * silently; only a present commentReference whose id resolves to no comment is
     * reported via the skip sink.
     */
    protected void applyTableAnnotation(XNode tblNode, WordTable tbl) {
        if (commentResolver == null) {
            return;
        }
        XNode firstRow = tblNode.childByTag("w:tr");
        XNode firstCell = firstRow == null ? null : firstRow.childByTag("w:tc");
        if (firstCell == null) {
            return;
        }
        String commentId = findAnchoredCommentId(firstCell);
        if (commentId == null) {
            return;
        }
        String comment = commentResolver.apply(commentId);
        if (StringHelper.isEmpty(comment)) {
            if (skipSink != null) {
                skipSink.accept("table comment reference dangling (no matching comment): id=" + commentId);
            }
            return;
        }
        if (comment.contains(DocxConstants.VAR_XPT_TABLE)) {
            tbl.makeModel().setRenderType("xpt");
        }
    }

    /**
     * Finds the w:commentReference id anchored in the first cell, ignoring markers
     * that live inside a nested w:tbl of that cell.
     */
    protected String findAnchoredCommentId(XNode cellNode) {
        XNode marker = cellNode.find(node -> {
            if (!"w:commentReference".equals(node.getTagName())) {
                return false;
            }
            // exclude markers anchored inside nested tables
            for (XNode parent = node.getParent(); parent != null && parent != cellNode;
                 parent = parent.getParent()) {
                if ("w:tbl".equals(parent.getTagName())) {
                    return false;
                }
            }
            return true;
        });
        return marker == null ? null : marker.attrText("w:id");
    }

    protected WordTableRow parseRow(int rowIndex, XNode node, WordTable tbl, XNode tblBorders) {
        int i, n = node.getChildCount();
        int colIndex = 0;
        for (i = 0; i < n; i++) {
            XNode child = node.child(i);
            String name = child.getTagName();
            if (name.equals("w:tc")) {
                WordTableCell cell = new WordTableCell();
                if (parseCell(rowIndex, colIndex, child, cell, tblBorders)) {
                    tbl.setCell(rowIndex, colIndex, cell);
                }
                colIndex += cell.getMergeAcross() + 1;
            }
        }

        WordTableRow row = tbl.makeRow(rowIndex);

        Double height = getRowHeight(node);
        if (height != null)
            row.setHeight(height);
        return row;
    }

    protected Double getRowHeight(XNode node) {
        // 解析行高
        XNode trPrN = node.childByTag("w:trPr");
        if (trPrN != null) {
            XNode trHeight = trPrN.childByTag("w:trHeight");
            if (trHeight != null) {
                Integer height = trHeight.attrInt("w:val");
                String heightRule = trHeight.attrText("w:hRule");
                // 如果高度规则是"exact"或"atLeast"，则设置行高
                if ("exact".equals(heightRule) || "atLeast".equals(heightRule)) {
                    return twipsToPoints(height);
                }
            }
        }
        return null;
    }

    protected String parseData(XNode node) {
        return WordXmlHelper.getText(node, forMarkdown, urlMapper, markdownContext);
    }

    protected boolean parseCell(int rowIndex, int colIndex, XNode node, WordTableCell cell, XNode tblBorders) {
        XNode tcPrN = node.childByTag("w:tcPr");
        if (cellStyleSink != null && tcPrN != null) {
            parseCellStyle(rowIndex, colIndex, tcPrN, tblBorders, cell);
        }
        if (tcPrN != null) {

            // 处理水平合并
            Integer span = ConvertHelper.toInt(tcPrN.childAttr("w:gridSpan", "w:val"));
            if (span == null)
                span = 1;

            if (span > 1) {
                cell.setMergeAcross(span - 1);
            }

            // 处理垂直合并
            String merge = getVMerge(tcPrN);
            if ("continue".equals(merge)) {
                return false; // 当前单元格是合并的延续部分，不需要处理
            }

            // 处理垂直合并的起始单元格
            if ("restart".equals(merge)) {
                XNode row = node.getParent();
                XNode tblNode = row.getParent();
                int mergeDown = 0;

                // 从下一行开始检查。后续行必须按【网格列号】定位单元格：
                // XML 子节点索引在前置 gridSpan 存在时不等于网格列，会导致合并范围错位
                // （plan 2443 grid-col vMerge 算法，整合进 master 2522 parseCell 签名；
                //   colIndex 即网格列号——由调用方按 mergeAcross 跨度推进）
                int nextRowIndex = indexOfTr(tblNode, row) + 1;
                while (nextRowIndex < tblNode.getChildCount()) {
                    XNode nextRow = tblNode.child(nextRowIndex);
                    if (!"w:tr".equals(nextRow.getTagName())) {
                        nextRowIndex++;
                        continue;
                    }

                    XNode nextCell = findCellAtGridCol(nextRow, colIndex);
                    if (nextCell == null) {
                        break;
                    }
                    XNode nextTcPrN = nextCell.childByTag("w:tcPr");

                    // 检查是否是垂直合并的延续
                    if (nextTcPrN != null) {
                        String nextMerge = getVMerge(nextTcPrN);
                        if (!"continue".equals(nextMerge)) {
                            break; // 不是延续，结束合并
                        }

                        // 确保水平合并范围一致
                        Integer nextSpan = ConvertHelper.toInt(nextTcPrN.childAttr("w:gridSpan", "w:val"));
                        if (nextSpan == null)
                            nextSpan = 1;

                        if (nextSpan.intValue() != span.intValue()) {
                            break;
                        }
                    } else {
                        break; // 没有tcPr节点，结束合并
                    }

                    mergeDown++;
                    nextRowIndex++;
                }

                cell.setMergeDown(mergeDown);
            }
        }

        String data = this.parseData(node);
        cell.setValue(data);
        return true;
    }

    protected void parseCols(XNode tblNode, WordTable table) {
        XNode tblGrid = tblNode.childByTag("w:tblGrid");
        if (tblGrid == null) {
            return;
        }

        for (XNode colNode : tblGrid.getChildren()) {
            if (!"w:gridCol".equals(colNode.getTagName())) {
                continue;
            }

            String widthTwips = colNode.attrText("w:w");
            io.nop.office.doc.model.WordTableColumnConfig config = new io.nop.office.doc.model.WordTableColumnConfig();
            if (widthTwips != null) {
                config.setWidth(twipsToPoints(Integer.parseInt(widthTwips)));
            } else {
                config.setWidth(DEFAULT_WIDTH);
            }
            config.setHidden("true".equalsIgnoreCase(colNode.attrText("data-hidden")));
            table.getCols().add(config);
        }
    }

    protected double twipsToPoints(int twips) {
        return twips / 20.0;
    }

    /**
     * WI3: inline tcPr cell formatting (tcBorders fallback tblBorders, shd fill,
     * vAlign) is materialized as a WordCellStyle registered via cellStyleSink and
     * referenced from cell.styleId. Note: w:jc horizontal alignment inside tcPr has
     * no WordCellStyle field and is skipped (registered as follow-up).
     */
    protected void parseCellStyle(int rowIndex, int colIndex, XNode tcPrN, XNode tblBorders,
                                  WordTableCell cell) {
        XNode tcBorders = tcPrN.childByTag("w:tcBorders");
        XNode borders = tcBorders != null ? tcBorders : tblBorders;

        WordCellStyle style = new WordCellStyle();
        style.setId("__cell_" + styleIdPrefix + "_" + rowIndex + "_" + colIndex);
        style.setType("cellStyle");

        boolean hasBorder = false;
        if (borders != null) {
            WordBorderStyle top = parseBorder(borders.childByTag("w:top"));
            WordBorderStyle left = parseBorder(borders.childByTag("w:left"));
            WordBorderStyle bottom = parseBorder(borders.childByTag("w:bottom"));
            WordBorderStyle right = parseBorder(borders.childByTag("w:right"));
            if (top != null) {
                style.setTopBorder(top);
                hasBorder = true;
            }
            if (left != null) {
                style.setLeftBorder(left);
                hasBorder = true;
            }
            if (bottom != null) {
                style.setBottomBorder(bottom);
                hasBorder = true;
            }
            if (right != null) {
                style.setRightBorder(right);
                hasBorder = true;
            }
        }

        XNode shd = tcPrN.childByTag("w:shd");
        boolean hasShading = false;
        if (shd != null) {
            String fill = shd.attrText("w:fill");
            if (!StringHelper.isEmpty(fill) && !"auto".equalsIgnoreCase(fill)) {
                style.setBackgroundColor(fill);
                hasShading = true;
            }
        }

        boolean hasVAlign = false;
        XNode vAlign = tcPrN.childByTag("w:vAlign");
        if (vAlign != null) {
            OfficeVerticalAlignment align = OfficeVerticalAlignment.fromWmlText(vAlign.attrText("w:val"));
            if (align != null) {
                style.setVerticalAlign(align);
                hasVAlign = true;
            }
        }

        if (!hasBorder && !hasShading && !hasVAlign) {
            return;
        }

        cell.setStyleId(style.getId());
        cellStyleSink.accept(style);
    }

    protected WordBorderStyle parseBorder(XNode borderNode) {
        if (borderNode == null) {
            return null;
        }
        String val = borderNode.attrText("w:val");
        if (StringHelper.isEmpty(val) || "none".equalsIgnoreCase(val) || "nil".equalsIgnoreCase(val)) {
            return null;
        }
        OfficeLineStyle lineStyle = OfficeLineStyle.fromWmlText(val);
        if (lineStyle == null) {
            return null;
        }
        WordBorderStyle border = new WordBorderStyle();
        border.setLocation(borderNode.getLocation());
        border.setType(lineStyle);
        Integer sz = borderNode.attrInt("w:sz");
        if (sz != null) {
            // OOXML border sz is in eighths of a point
            border.setWeight(Math.max(1, (int) Math.round(sz / 8.0)));
        }
        String color = borderNode.attrText("w:color");
        if (!StringHelper.isEmpty(color) && !"auto".equalsIgnoreCase(color)) {
            border.setColor(color);
        }
        return border;
    }

    private String getVMerge(XNode tcPr) {
        String merge = (String) tcPr.childAttr("w:vMerge", "w:val");
        if (merge == null && tcPr.hasChild("w:vMerge")) {
            merge = "continue";
        }
        return merge;
    }

    /**
     * tr 节点在表格子节点中的位置（跳过 tblPr/tblGrid 等非行节点）
     */
    private static int indexOfTr(XNode tblNode, XNode row) {
        for (int i = 0, n = tblNode.getChildCount(); i < n; i++) {
            if (tblNode.child(i) == row)
                return i;
        }
        return -1;
    }

    /**
     * 按网格列号（考虑前置 gridSpan 的跨度推进）定位行内的 tc 单元格
     */
    private static XNode findCellAtGridCol(XNode rowNode, int gridCol) {
        int col = 0;
        for (int i = 0, n = rowNode.getChildCount(); i < n; i++) {
            XNode child = rowNode.child(i);
            if (!"w:tc".equals(child.getTagName()))
                continue;
            XNode tcPr = child.childByTag("w:tcPr");
            Integer span = tcPr == null ? null : ConvertHelper.toInt(tcPr.childAttr("w:gridSpan", "w:val"));
            int width = span == null ? 1 : span;
            if (gridCol >= col && gridCol < col + width)
                return child;
            col += width;
        }
        return null;
    }

    public String getFirstCellData(XNode node) {
        XNode tr = node.childByTag("w:tr");
        if (tr == null)
            return null;
        XNode tc = tr.childByTag("w:tc");
        if (tc == null)
            return null;
        return parseData(tc);
    }

    public boolean isMatchHeader(XNode node, String value) {
        String header = getFirstCellData(node);
        header = StringHelper.strip(header);
        return Objects.equals(header, value);
    }
}
