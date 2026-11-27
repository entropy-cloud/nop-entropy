package io.nop.xlang.xdsl.json;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.xlang.xdsl.DslModelHelper;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * XDef 驱动的 JSON/YAML ↔ XNode 保真往返：x:* 命名空间属性和扩展属性必须可逆。
 */
public class TestDslJsonLosslessRoundTrip {

    private static final String XDEF_PATH = "/test/test-lossless.xdef";

    @BeforeAll
    static void initCore() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroyCore() {
        CoreInitialization.destroy();
    }

    private XNode sampleNode() {
        String xml = "<test-lossless x:schema='" + XDEF_PATH + "'"
                + " xmlns:x='/nop/schema/xdsl.xdef' xmlns:xui='/test/xui'"
                + " x:override='merge' x:extends='base' xui:label='Page' name='demo'/>";
        return XNodeParser.instance().parseFromText(null, xml);
    }

    @Test
    public void testLosslessSerializationKeepsXNamespace() {
        XNode node = sampleNode();
        IXDefinition xdef = SchemaLoader.loadXDefinition(XDEF_PATH);

        Object bean = DslModelHelper.dslNodeToJsonLossless(xdef.getRootNode(), node);
        String json = JsonTool.serialize(bean, true);

        assertTrue(json.contains("\"x:override\""), json);
        assertTrue(json.contains("\"x:extends\""), json);
        assertTrue(json.contains("\"xui:label\""), json);
    }

    @Test
    public void testLosslessRoundTripRestoresSameXNode() {
        XNode node = sampleNode();
        IXDefinition xdef = SchemaLoader.loadXDefinition(XDEF_PATH);

        Object bean = DslModelHelper.dslNodeToJsonLossless(xdef.getRootNode(), node);
        XNode back = DslModelHelper.dslModelToXNode(XDEF_PATH, bean);

        assertTrue(node.isXmlEquals(back), "expected " + node.xml() + " but got " + back.xml());
        assertEquals("merge", back.attrText("x:override"));
        assertEquals("base", back.attrText("x:extends"));
        assertEquals("Page", back.attrText("xui:label"));
    }

    @Test
    public void testDefaultSerializationStillDropsXAttrs() {
        // 回归边界：默认（编辑器/持久化）链路仍按 XDSL 语义丢弃 x:*
        XNode node = sampleNode();
        IXDefinition xdef = SchemaLoader.loadXDefinition(XDEF_PATH);

        Object bean = DslModelHelper.dslNodeToJson(xdef.getRootNode(), node);
        String json = JsonTool.serialize(bean, true);

        assertTrue(!json.contains("\"x:override\""), json);
    }
}
