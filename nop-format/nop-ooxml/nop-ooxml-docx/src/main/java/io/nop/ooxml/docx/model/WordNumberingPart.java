package io.nop.ooxml.docx.model;

import io.nop.core.lang.xml.XNode;
import io.nop.ooxml.common.impl.XmlOfficePackagePart;

import java.util.HashMap;
import java.util.Map;

/**
 * 解析 word/numbering.xml，提供 numId+ilvl 到编号级别信息的查询。
 * 依据 ECMA-376：w:num 关联 w:abstractNum，每个 w:lvl 携带 numFmt/pStyle/start。
 */
public class WordNumberingPart extends XmlOfficePackagePart {
    private final Map<String, String> numToAbstract = new HashMap<>();
    private final Map<String, Map<Integer, LevelInfo>> abstractLevels = new HashMap<>();

    public WordNumberingPart(String path, XNode node) {
        super(path, node);
        parse();
    }

    protected void parse() {
        XNode root = getNode();
        if (root == null)
            return;

        for (XNode child : root.getChildren()) {
            if ("w:abstractNum".equals(child.getTagName())) {
                String id = child.attrText("w:abstractNumId");
                if (id != null)
                    abstractLevels.put(id, parseLevels(child));
            } else if ("w:num".equals(child.getTagName())) {
                String id = child.attrText("w:numId");
                XNode ref = child.childByTag("w:abstractNumId");
                if (id != null && ref != null) {
                    numToAbstract.put(id, ref.attrText("w:val"));
                }
            }
        }
    }

    private Map<Integer, LevelInfo> parseLevels(XNode abstractNum) {
        Map<Integer, LevelInfo> levels = new HashMap<>();
        for (XNode lvl : abstractNum.getChildren()) {
            if (!"w:lvl".equals(lvl.getTagName()))
                continue;
            String ilvl = lvl.attrText("w:ilvl");
            LevelInfo info = new LevelInfo();
            XNode numFmt = lvl.childByTag("w:numFmt");
            if (numFmt != null)
                info.numFmt = numFmt.attrText("w:val");
            XNode pStyle = lvl.childByTag("w:pStyle");
            if (pStyle != null)
                info.paragraphStyleId = pStyle.attrText("w:val");
            XNode start = lvl.childByTag("w:start");
            if (start != null) {
                try {
                    info.start = Integer.parseInt(start.attrText("w:val"));
                } catch (NumberFormatException e) {
                    // 保持默认值 1
                }
            }
            if (ilvl != null) {
                try {
                    levels.put(Integer.parseInt(ilvl), info);
                } catch (NumberFormatException e) {
                    levels.put(0, info);
                }
            } else {
                levels.put(0, info);
            }
        }
        return levels;
    }

    public LevelInfo findLevel(String numId, int ilvl) {
        if (numId == null)
            return null;
        String abstractId = numToAbstract.get(numId);
        if (abstractId == null)
            return null;
        Map<Integer, LevelInfo> levels = abstractLevels.get(abstractId);
        if (levels == null)
            return null;
        return levels.get(ilvl);
    }

    /**
     * 依据编号级别上关联的段落样式反查 numId（style-linked numbering 的兜底路径）
     */
    public String findNumIdByParagraphStyle(String styleId) {
        if (styleId == null)
            return null;
        for (Map.Entry<String, String> numEntry : numToAbstract.entrySet()) {
            Map<Integer, LevelInfo> levels = abstractLevels.get(numEntry.getValue());
            if (levels == null)
                continue;
            for (LevelInfo info : levels.values()) {
                if (styleId.equals(info.paragraphStyleId))
                    return numEntry.getKey();
            }
        }
        return null;
    }

    public static class LevelInfo {
        public String numFmt;
        public String paragraphStyleId;
        public int start = 1;

        public boolean isOrdered() {
            // 与 mammoth 一致：非 bullet 即有序（decimal/lowerLetter/upperRoman 等）
            return !"bullet".equals(numFmt);
        }
    }
}
