/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/entropy-cloud
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.xlang.xdef.domain;

import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.xlang.api.XLangCompileTool;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归测试：xjson/xjson-map 域对纯文本 JSON 的兼容性识别。
 *
 * 背景：AI 生成 xdsl 时经常把 xjson-map 写成 JSON 字符串文本（`<meta>{"a":1}</meta>`），
 * 而 decodeJsonValue 仅识别 `#{` 前缀表达式，纯 JSON 文本会以 String 逸出导致
 * bean 属性 Map 转换失败（nop.err.api.convert-to-type-fail）。
 * 兼容行为：无属性、无子元素、文本以 { 或 [ 开头 → 按 JSON 解析；否则保持 toXJson（XML 形式）不变。
 */
public class TestXJsonDomainJsonText {

    private Object parseMeta(String body) {
        // 模拟 DslXNodeToJsonTransformer.parseBodyValue 对值子元素的调用路径
        XNode node = XNodeParser_instance().parseFromText(null, "<meta>" + body + "</meta>");
        XJsonMapDomainHandler handler = new XJsonMapDomainHandler();
        return handler.parseXmlChild(null, node, null);
    }

    private io.nop.core.lang.xml.parse.IXNodeParser XNodeParser_instance() {
        return io.nop.core.lang.xml.parse.XNodeParser.instance();
    }

    @Test
    public void testJsonStringMapAccepted() {
        Object v = parseMeta("{\"regulatory\": \"CBIRC-2023-5\", \"reportRequired\": true}");
        Assertions.assertTrue(v instanceof java.util.Map);
        assertEquals("CBIRC-2023-5", ((java.util.Map<?, ?>) v).get("regulatory"));
        assertEquals(Boolean.TRUE, ((java.util.Map<?, ?>) v).get("reportRequired"));
    }

    @Test
    public void testJsonStringListAccepted() {
        XNode node = XNodeParser_instance().parseFromText(null, "<meta>[1,2,3]</meta>");
        Object v = new XJsonListDomainHandler().parseXmlChild(null, node, null);
        Assertions.assertTrue(v instanceof java.util.List);
        assertEquals(3, ((java.util.List<?>) v).size());
    }

    @Test
    public void testXmlFormStillSupported() {
        Object v = parseMeta("<regulatory>CBIRC-2023-5</regulatory><reportRequired>true</reportRequired>");
        Assertions.assertTrue(v instanceof java.util.Map);
        assertEquals("CBIRC-2023-5", ((java.util.Map<?, ?>) v).get("regulatory"));
    }

    @Test
    public void testPlainTextFallsBackToXJson() {
        // 非 JSON 文本不改动既有行为
        XNode node = XNodeParser_instance().parseFromText(null, "<meta>hello</meta>");
        Object v = new XJsonMapDomainHandler().parseXmlChild(null, node, null);
        // toXJson 对纯文本节点的既有结果保持不变（不做 JSON 解析，也不抛错）
        assertTrue(v != null);
    }
}
