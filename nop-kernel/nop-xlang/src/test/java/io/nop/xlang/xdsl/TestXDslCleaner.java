package io.nop.xlang.xdsl;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.objects.ValueWithLocation;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.unittest.BaseTestCase;
import io.nop.xlang.XLangErrors;
import io.nop.xlang.xdef.IXDefNode;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.xlang.xdef.domain.StdDomainRegistry;
import io.nop.xlang.xmeta.SchemaLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI3 补强：XDslCleaner（WI0 快照 0% 靶点，45 行）。
 * clean 依据 xdef 元模型剔除 XDSL 节点上的多余属性与未知子节点；removeMergeOp 剥离 x: 名字空间属性。
 */
public class TestXDslCleaner extends BaseTestCase {
    static final String X_NS = "xmlns:x='/nop/schema/xdsl.xdef'";
    static final String SCHEMA_ATTR = "x:schema='/nop/schema/xdef.xdef'";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private XNode parse(String xml) {
        return XNodeParser.instance().parseFromText(null, xml);
    }

    /**
     * clean 清除 xdef 未定义的属性，保留 xdef 定义的属性。
     */
    @Test
    public void testCleanRemovesUnknownAttrs() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " name='a' unknownAttr='x' count='3'/>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean.xdef", node);

        assertEquals("a", node.attrText("name"));
        assertEquals("3", node.attrText("count"));
        assertNull(node.attrText("unknownAttr"), "xdef 未定义的属性必须被清除");
    }

    /**
     * clean 删除 xdef 未定义的子节点；子节点内容与 xdef 属性同名时回填为属性。
     */
    @Test
    public void testCleanRemovesUnknownChildAndPromotesContentToAttr() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<desc>hello</desc>"
                + "<totallyUnknown>ignored</totallyUnknown>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean.xdef", node);

        assertNull(node.childByTag("totallyUnknown"), "xdef 未定义的子节点必须被删除");
        assertNull(node.childByTag("desc"), "误生成为子节点的 desc 应被删除");
        assertEquals("hello", node.attrText("desc"),
                "xdef 同名属性存在时，子节点内容应回填为属性");
    }

    /**
     * 已有同名属性时不应被子节点内容覆盖（回填只在属性缺失时发生）。
     */
    @Test
    public void testCleanDoesNotOverwriteExistingAttr() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " desc='keep'>"
                + "<desc>drop</desc>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean.xdef", node);

        assertEquals("keep", node.attrText("desc"), "已存在属性不得被子节点内容覆盖");
        assertNull(node.childByTag("desc"));
    }

    /**
     * xdef 定义的子节点（item，带 unique-attr）在 clean 后保留。
     */
    @Test
    public void testCleanKeepsDefinedChildren() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<item name='a'/><item name='b'/>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean.xdef", node);

        assertNotNull(node.childByTag("item"), "xdef 定义的子节点必须保留");
        assertEquals(2, node.getChildCount());
        assertEquals("a", node.child(0).attrText("name"));
    }

    /**
     * 内容为省略符 "..." 的节点：内容被清空（表示待填充占位），属性保留。
     */
    @Test
    public void testCleanClearsEllipsisContent() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " name='a'>...</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean.xdef", node);

        assertNull(node.contentText(), "占位内容 ... 必须被清除");
        assertEquals("a", node.attrText("name"));
    }

    /**
     * defNode 为 null 时 clean 直接返回，不做任何修改。
     */
    @Test
    public void testCleanWithNullDefNodeIsNoop() {
        XNode node = parse("<root anything='1'><x/></root>");
        XDslCleaner.INSTANCE.clean(node, null);

        assertEquals("1", node.attrText("anything"), "无 defNode 时不得修改节点");
        assertNotNull(node.childByTag("x"));
    }

    /**
     * removeMergeOp 递归剥离 x: 前缀属性（保留 x:schema）。
     */
    @Test
    public void testRemoveMergeOpStripsXNamespaceAttrs() {
        XNode node = parse("<root " + X_NS + " x:override='remove' x:schema='/nop/schema/xdef.xdef' name='a'>"
                + "<child " + X_NS + " x:abstract='true' x:extends='base' id='c'/>"
                + "</root>");

        XDslCleaner.INSTANCE.removeMergeOp(node);

        assertNull(node.attrText("x:override"), "根节点上的 x:override 必须被剥离");
        assertEquals("/nop/schema/xdef.xdef", node.attrText("x:schema"), "x:schema 必须保留");
        XNode child = node.childByTag("child");
        assertNull(child.attrText("x:abstract"), "子节点上的 x: 属性必须递归剥离");
        assertNull(child.attrText("x:extends"));
        assertEquals("c", child.attrText("id"), "非 x: 名字空间属性不受影响");
    }

    @Test
    public void testRelocatesMisplacedChildIntoNewContainerAtOriginalPosition() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<item name='before'/>"
                + "<prop name='a' value='1'/>"
                + "<item name='after'/>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(3, node.getChildCount());
        assertEquals("item", node.child(0).getTagName());
        assertEquals("props", node.child(1).getTagName(), "容器必须插在 prop 原来的槽位");
        assertEquals("item", node.child(2).getTagName());

        XNode props = node.child(1);
        assertEquals(1, props.getChildCount());
        XNode prop = props.child(0);
        assertEquals("prop", prop.getTagName());
        assertEquals("a", prop.attrText("name"));
        assertEquals("1", prop.attrText("value"));
    }

    @Test
    public void testRelocatesMisplacedChildIntoExistingSingleContainer() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<props><prop name='a' value='1'/></props>"
                + "<prop name='b' value='2'/>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(1, node.getChildCount());
        XNode props = node.childByTag("props");
        assertNotNull(props);
        assertEquals(2, props.getChildCount());
        assertEquals("a", props.child(0).attrText("name"));
        assertEquals("b", props.child(1).attrText("name"), "错位节点追加到已有容器末尾");
    }

    @Test
    public void testDoesNotRelocateWhenMultipleContainersExist() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<props><prop name='a' value='1'/></props>"
                + "<prop name='b' value='2'/>"
                + "<props><prop name='c' value='3'/></props>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(2, node.getChildCount());
        assertNull(node.childByTag("prop"), "多个容器实例时不选目标，直接子节点按未知节点删除");
        assertEquals(1, node.childrenByTag("props").get(0).getChildCount());
        assertEquals(1, node.childrenByTag("props").get(1).getChildCount());
        assertEquals("a", node.childrenByTag("props").get(0).child(0).attrText("name"));
        assertEquals("c", node.childrenByTag("props").get(1).child(0).attrText("name"));
    }

    @Test
    public void testDoesNotRelocateWhenContainerDefinitionIsAmbiguous() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<leaf name='a'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(0, node.getChildCount(),
                "leaf 可由 left/right 两种容器定义容纳时，容器定义不唯一，不搬且按未知节点删除");
        assertNull(node.childByTag("left"));
        assertNull(node.childByTag("right"));
    }

    @Test
    public void testDoesNotCreateContainerWithoutMisplacedChild() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " name='r'><item name='a'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(1, node.getChildCount());
        assertEquals("item", node.child(0).getTagName());
        assertNull(node.childByTag("props"), "没有错位节点时不得凭空创建容器");
    }

    @Test
    public void testFlattensTransparentWrapperInPlace() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<item name='before'/>"
                + "<items><item name='wrapped'/></items>"
                + "<item name='after'/>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(3, node.getChildCount());
        assertEquals("item", node.child(0).getTagName());
        assertEquals("before", node.child(0).attrText("name"));
        assertEquals("item", node.child(1).getTagName());
        assertEquals("wrapped", node.child(1).attrText("name"));
        assertEquals("item", node.child(2).getTagName());
        assertEquals("after", node.child(2).attrText("name"));
        assertNull(node.childByTag("items"));
    }

    @Test
    public void testFlattensWrapperBeforeRelocationWhenBothApply() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<items><item name='a'/></items>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(1, node.getChildCount());
        assertEquals("item", node.child(0).getTagName(), "透明 wrapper 优先拆包，不先搬进 groups");
        assertEquals("a", node.child(0).attrText("name"));
        assertNull(node.childByTag("groups"));
        assertNull(node.childByTag("items"));
    }

    @Test
    public void testInvalidWrappersAreNotFlattened() {
        XNode withAttr = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<wrapper count='1'><item name='a'/></wrapper></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", withAttr);
        assertEquals(0, withAttr.getChildCount(), "带属性的 wrapper 不拆，按未知节点整体删除");

        XNode withText = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<wrapper>not blank<item name='a'/></wrapper></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", withText);
        assertEquals(0, withText.getChildCount(), "带非空文本的 wrapper 不拆");

        XNode withUnknown = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<wrapper><item name='a'/><other/></wrapper></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", withUnknown);
        assertEquals(0, withUnknown.getChildCount(), "含未知子节点的 wrapper 不拆");

        XNode empty = parse("<root " + SCHEMA_ATTR + " " + X_NS + "><wrapper/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", empty);
        assertEquals(0, empty.getChildCount(), "空 wrapper 不满足至少一个元素子节点的条件");

        XNode nested = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + "><wrapper><wrapper><item name='a'/></wrapper></wrapper></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", nested);
        assertEquals(0, nested.getChildCount(), "只有外层满足条件时也不递归拆多层 wrapper");
    }

    @Test
    public void testControlNamespaceWrapperIsNotFlattened() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<x:items><item name='a'/></x:items></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(0, node.getChildCount(), "x: 控制节点不是结构数据，不能拆包成合法子节点");
        assertNull(node.childByTag("item"));
    }

    @Test
    public void testExistingAttrBlocksLeafPromotionAndStructureRepair() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " prop='keep'>"
                + "<prop>drop</prop></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals("keep", node.attrText("prop"));
        assertEquals(0, node.getChildCount(), "已有同名属性时纯文本叶不覆盖、不搬、不拆");
        assertNull(node.childByTag("props"));
    }

    @Test
    public void testNonLeafSameNameChildStillRelocates() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " prop='keep'>"
                + "<prop name='a' value='1'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals("keep", node.attrText("prop"));
        XNode props = node.childByTag("props");
        assertNotNull(props, "有子结构的同名子节点不能因属性冲突被删掉");
        assertEquals("a", props.child(0).attrText("name"));
    }

    @Test
    public void testBodyChildIsNotRelocated() {
        IXDefinition xdef = SchemaLoader.loadXDefinition("/test/wi3-clean-body.xdef");
        IXDefNode bodyDef = xdef.getRootNode().getChild("body");
        assertNotNull(bodyDef.getXdefBeanBodyProp());
        assertTrue(bodyDef.getChildren().containsKey("props"));

        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<body><prop name='a' value='1'/></body></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-body.xdef", node);

        XNode body = node.childByTag("body");
        assertNotNull(body);
        assertEquals(1, body.getChildCount());
        assertEquals("prop", body.child(0).getTagName(), "body 接管的未知子节点不得搬进 props");
        assertNull(body.childByTag("props"));
    }

    @Test
    public void testValueSupportBodyChildIsNotRelocated() {
        IXDefinition xdef = SchemaLoader.loadXDefinition("/test/wi3-clean-value.xdef");
        IXDefNode exprDef = xdef.getRootNode().getChild("expr");
        assertNotNull(exprDef.getXdefValue());
        assertTrue(exprDef.getXdefValue().isSupportBody(StdDomainRegistry.instance()));
        assertFalse(exprDef.getChildren().isEmpty());

        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<expr><prop name='a' value='1'/></expr></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-value.xdef", node);

        XNode expr = node.childByTag("expr");
        assertNotNull(expr);
        assertEquals(1, expr.getChildCount());
        assertEquals("prop", expr.child(0).getTagName(), "支持 body 的 value 子树不得被搬走");
        assertNull(expr.childByTag("props"));
    }

    @Test
    public void testWildcardChildIsNotRelocated() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<prop name='a' value='1'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-wildcard.xdef", node);

        assertEquals(1, node.getChildCount());
        assertEquals("prop", node.child(0).getTagName(), "unknown-tag 已接管的子节点不参与容器猜测");
        assertNull(node.childByTag("props"));
    }

    @Test
    public void testUnknownAttrAllowanceSurvivesClean() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " xmlns:ext='urn:ext'"
                + " name='a' extra='x' ext:flag='y' x:override='remove'>"
                + "<item name='i'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-unknown-attr.xdef", node);

        assertEquals("a", node.attrText("name"));
        assertEquals("x", node.attrText("extra"), "xdef:unknown-attr 允许的普通属性不得删除");
        assertEquals("y", node.attrText("ext:flag"), "允许未知属性时名字空间属性也保留");
        assertNull(node.attrText("x:override"), "x: 控制属性仍按 cleaner 原策略剥离");
        assertNotNull(node.childByTag("item"));
    }

    @Test
    public void testCheckNsControlsNamespacedPreservation() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " xmlns:ext='urn:ext' xmlns:util='urn:util'"
                + " ext:checked='drop' util:keep='yes' plain='drop' name='r'>"
                + "<ext:bad/><util:ok/><unknown/><item name='a'/>"
                + "<group><ext:bad/><util:ok/><unknown/><item name='b'/></group></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-ns.xdef", node);

        assertNull(node.attrText("ext:checked"), "check-ns 请求校验的名字空间属性不得当成 ignorable");
        assertEquals("yes", node.attrText("util:keep"), "不在 check-ns 内的前缀属性保留");
        assertEquals("urn:ext", node.attrText("xmlns:ext"), "xmlns 声明不参与业务属性清理");
        assertEquals("urn:util", node.attrText("xmlns:util"));
        assertNull(node.attrText("plain"));
        assertNull(node.childByTag("ext:bad"), "check-ns 内未声明的子节点必须删除");
        assertNotNull(node.childByTag("util:ok"), "不在 check-ns 内的扩展子节点保留");
        assertNull(node.childByTag("unknown"));
        assertNotNull(node.childByTag("item"));

        XNode group = node.childByTag("group");
        assertNotNull(group);
        assertNull(group.childByTag("ext:bad"), "根上的 check-ns 要传播到嵌套节点");
        assertNotNull(group.childByTag("util:ok"));
        assertNull(group.childByTag("unknown"));
        assertNotNull(group.childByTag("item"));
    }

    @Test
    public void testCheckNsOverridesUnknownAttrAllowance() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " xmlns:ext='urn:ext' xmlns:util='urn:util'"
                + " ext:checked='drop' util:keep='yes' plain='keep' name='r'>"
                + "<ext:bad/><item name='a'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-ns-unknown-attr.xdef", node);

        assertNull(node.attrText("ext:checked"), "check-ns 拒绝优先于 unknown-attr 放行");
        assertEquals("yes", node.attrText("util:keep"));
        assertEquals("keep", node.attrText("plain"), "非受检名字空间的未知属性仍按 unknown-attr 保留");
        assertEquals("urn:ext", node.attrText("xmlns:ext"));
        assertNull(node.childByTag("ext:bad"));
        assertNotNull(node.childByTag("item"));
    }

    @Test
    public void testMixedContentIsNotPromotedToAttr() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<desc>hello<item name='a'/></desc></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean.xdef", node);

        assertNull(node.attrText("desc"), "混合文本+元素子节点不能截断成属性");
        assertEquals(0, node.getChildCount());
    }

    @Test
    public void testFlattenedDuplicateUniqueAttrIsRejectedByValidator() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<item name='before'/><items><item name='dup'/><item name='dup'/></items><item name='after'/>"
                + "</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(4, node.getChildCount());
        assertEquals("before", node.child(0).attrText("name"));
        assertEquals("dup", node.child(1).attrText("name"));
        assertEquals("dup", node.child(2).attrText("name"));
        assertEquals("after", node.child(3).attrText("name"));
        NopException e = assertThrows(NopException.class,
                () -> new XDslValidator().validateForXDef("/test/wi3-clean-struct.xdef", node));
        assertEquals(XLangErrors.ERR_XDSL_MULTIPLE_NODE_HAS_SAME_UNIQUE_ATTR_VALUE.getErrorCode(),
                e.getErrorCode(), "cleaner 拆包后仍由 validator 判断 unique-attr 唯一性");
    }

    @Test
    public void testCanonicalAttrRenamePreservesValueAndLocation() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " longName='hello'/>");
        ValueWithLocation before = node.attrValueLoc("longName");
        assertNotNull(before.getLocation());

        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", node);

        assertNull(node.attrText("longName"));
        assertEquals("hello", node.attrText("long-name"));
        assertSame(before.getLocation(), node.attrValueLoc("long-name").getLocation());
    }

    @Test
    public void testCanonicalAttrToChildPreservesValueAndLocation() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + " label='hello'/>");
        ValueWithLocation before = node.attrValueLoc("label");
        assertNotNull(before.getLocation());

        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", node);

        assertNull(node.attrText("label"));
        XNode label = node.childByTag("label");
        assertNotNull(label);
        assertEquals("hello", label.contentText());
        assertSame(before.getLocation(), label.content().getLocation());
    }

    @Test
    public void testCanonicalChildAndChildToAttrNames() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<ITEM_NAME>hi</ITEM_NAME><longName>v</longName></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", node);

        assertEquals("hi", node.childByTag("item-name").contentText());
        assertEquals("v", node.attrText("long-name"));
        assertNull(node.childByTag("longName"));
    }

    @Test
    public void testExactNamesWinOverCanonicalSiblings() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " dupAttr='a' both-name='b'>"
                + "<dupChild>c</dupChild><bothName>d</bothName></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", node);

        assertEquals("a", node.attrText("dupAttr"));
        assertEquals("b", node.attrText("both-name"));
        assertEquals("c", node.childByTag("dupChild").contentText());
        assertEquals("d", node.childByTag("bothName").contentText());
        assertNull(node.childByTag("dup-child"));
    }

    @Test
    public void testCanonicalAmbiguousDeclarationsAreNotGuessed() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " DUP_ATTR='a' both_name='b'><dup_child>c</dup_child></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", node);

        assertNull(node.attrText("DUP_ATTR"));
        assertNull(node.attrText("dupAttr"));
        assertNull(node.attrText("both_name"));
        assertNull(node.childByTag("dup-child"));
        assertNull(node.childByTag("dupChild"));
        assertNull(node.childByTag("bothName"));
    }

    @Test
    public void testDuplicateSourcesDoNotWinByIterationOrder() {
        XNode attrNode = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " longName='a' long_name='b'/>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", attrNode);
        assertNull(attrNode.attrText("long-name"));
        assertNull(attrNode.attrText("longName"));
        assertNull(attrNode.attrText("long_name"));

        XNode childNode = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " Label='a' LABEL='b'/>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", childNode);
        assertNull(childNode.attrText("Label"));
        assertNull(childNode.attrText("LABEL"));
        assertNull(childNode.childByTag("label"));
    }

    @Test
    public void testCanonicalVariantsDoNotOverwriteExistingTargets() {
        XNode attrNode = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " long-name='keep' longName='drop'/>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", attrNode);
        assertEquals("keep", attrNode.attrText("long-name"));
        assertNull(attrNode.attrText("longName"));

        XNode childNode = parse("<root " + SCHEMA_ATTR + " " + X_NS + " label='drop'>"
                + "<label>keep</label></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", childNode);
        assertNull(childNode.attrText("label"));
        assertEquals(1, childNode.getChildCount());
        assertEquals("keep", childNode.childByTag("label").contentText());

        XNode equivalentNode = parse("<root " + SCHEMA_ATTR + " " + X_NS + " label='drop'>"
                + "<Label>keep</Label></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", equivalentNode);
        assertNull(equivalentNode.attrText("label"));
        assertEquals(1, equivalentNode.getChildCount());
        assertEquals("label", equivalentNode.child(0).getTagName());
        assertEquals("keep", equivalentNode.child(0).contentText());
    }

    @Test
    public void testComplexAndPlaceholderTargetsAreNotConverted() {
        XNode complex = parse("<root " + SCHEMA_ATTR + " " + X_NS + " complexBox='x'/>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", complex);
        assertNull(complex.attrText("complexBox"));
        assertNull(complex.childByTag("complex-box"));

        XNode placeholder = parse("<root " + SCHEMA_ATTR + " " + X_NS + " label='x'>...</root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", placeholder);
        assertNull(placeholder.attrText("label"));
        assertNull(placeholder.childByTag("label"));
        assertNull(placeholder.contentText());
    }

    @Test
    public void testBodyDoesNotBlockAttrToChildButKeepsAcceptedChildren() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + "><expr when='a &amp;&amp; b'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover-body.xdef", node);

        XNode expr = node.childByTag("expr");
        assertNull(expr.attrText("when"));
        assertEquals("a && b", expr.childByTag("when").contentText());

        XNode accepted = parse("<root " + SCHEMA_ATTR + " " + X_NS + "><expr>"
                + "<When>keep</When><unknown>body</unknown></expr></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover-body.xdef", accepted);

        expr = accepted.childByTag("expr");
        assertEquals("keep", expr.childByTag("When").contentText());
        assertEquals("body", expr.childByTag("unknown").contentText());
        assertNull(expr.childByTag("when"));
    }

    @Test
    public void testAcceptedGenericBranchesAreNotCanonicalized() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " name='orig' Name='variant' when='attr' extra='e'>"
                + "<When>child</When><other>body</other></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover-generic.xdef", node);

        assertEquals("orig", node.attrText("name"));
        assertEquals("variant", node.attrText("Name"));
        assertEquals("attr", node.attrText("when"));
        assertEquals("e", node.attrText("extra"));
        assertNull(node.childByTag("when"));
        assertEquals("child", node.childByTag("When").contentText());
        assertNotNull(node.childByTag("other"));
    }

    @Test
    public void testValueBodyKeepsCanonicalLookingTag() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<expr><Props><foo/></Props></expr></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-value.xdef", node);

        XNode expr = node.childByTag("expr");
        assertNotNull(expr.childByTag("Props"));
        assertNotNull(expr.childByTag("Props").childByTag("foo"));
        assertNull(expr.childByTag("props"));
    }

    @Test
    public void testWildcardKeepsCanonicalLookingTag() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<Props><prop name='a' value='1'/></Props></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-wildcard.xdef", node);

        XNode props = node.childByTag("Props");
        assertNotNull(props);
        assertNotNull(props.childByTag("prop"));
        assertEquals("a", props.childByTag("prop").attrText("name"));
        assertNull(node.childByTag("props"));
    }

    @Test
    public void testCanonicalContainerAndContainerChildNames() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<Props><Prop name='a' value='1'/></Props></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        XNode props = node.childByTag("props");
        assertNotNull(props);
        assertNull(node.childByTag("Props"));
        assertEquals(1, props.getChildCount());
        XNode prop = props.child(0);
        assertEquals("prop", prop.getTagName());
        assertEquals("a", prop.attrText("name"));
        assertEquals("1", prop.attrText("value"));
    }

    @Test
    public void testCanonicalWrapperChildIsRecognized() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<wrapper><Item name='a'/></wrapper></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(1, node.getChildCount());
        assertEquals("item", node.child(0).getTagName());
        assertEquals("a", node.child(0).attrText("name"));
        assertNull(node.childByTag("wrapper"));
    }

    @Test
    public void testCanonicalContainerChildRelocates() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<Prop name='a' value='1'/></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        XNode props = node.childByTag("props");
        assertNotNull(props);
        assertEquals(1, props.getChildCount());
        assertEquals("prop", props.child(0).getTagName());
        assertEquals("a", props.child(0).attrText("name"));
    }

    @Test
    public void testCanonicalContainerInstanceCanBeReused() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<prop name='a' value='1'/><Props><Prop name='b' value='2'/></Props></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-struct.xdef", node);

        assertEquals(1, node.getChildCount());
        XNode props = node.childByTag("props");
        assertNotNull(props);
        assertEquals(2, props.getChildCount());
        assertEquals("prop", props.child(0).getTagName());
        assertEquals("b", props.child(0).attrText("name"));
        assertEquals("prop", props.child(1).getTagName());
        assertEquals("a", props.child(1).attrText("name"));
    }

    @Test
    public void testExactContainerSiblingIsNotConsumedAsVariant() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<prop name='a' value='1'/><PROPS><other name='x'/></PROPS></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover-container.xdef", node);

        assertEquals(2, node.getChildCount());
        XNode props = node.childByTag("props");
        assertNotNull(props);
        assertEquals(1, props.getChildCount());
        assertEquals("a", props.child(0).attrText("name"));
        XNode exactUpper = node.childByTag("PROPS");
        assertNotNull(exactUpper);
        assertEquals("other", exactUpper.child(0).getTagName());
        assertEquals("x", exactUpper.child(0).attrText("name"));
    }

    @Test
    public void testAmbiguousContainerInstanceIsNotConsumed() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS + ">"
                + "<prop name='a' value='1'/><Props><prop name='b' value='2'/></Props></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover-container.xdef", node);

        assertEquals(1, node.getChildCount());
        XNode props = node.childByTag("props");
        assertNotNull(props);
        assertEquals(1, props.getChildCount());
        assertEquals("a", props.child(0).attrText("name"));
        assertNull(node.childByTag("Props"));
    }

    @Test
    public void testNamespaceAndNonEquivalentNamesAreNotRecovered() {
        XNode node = parse("<root " + SCHEMA_ATTR + " " + X_NS
                + " xmlns:ext='urn:ext' ext:itemName='v'>"
                + "<itemNames>plural</itemNames><labelAlias>alias</labelAlias></root>");
        XDslCleaner.INSTANCE.cleanForXDef("/test/wi3-clean-recover.xdef", node);

        assertEquals("v", node.attrText("ext:itemName"));
        assertNull(node.attrText("item-name"));
        assertNull(node.childByTag("itemNames"));
        assertNull(node.childByTag("labelAlias"));
    }
}
