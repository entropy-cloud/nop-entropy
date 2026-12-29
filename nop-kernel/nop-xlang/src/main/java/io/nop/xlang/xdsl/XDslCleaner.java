package io.nop.xlang.xdsl;

import io.nop.commons.util.StringHelper;
import io.nop.commons.util.objects.ValueWithLocation;
import io.nop.core.lang.xml.XNode;
import io.nop.xlang.XLangConstants;
import io.nop.xlang.xdef.IXDefNode;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.xlang.xdef.domain.StdDomainRegistry;
import io.nop.xlang.xmeta.SchemaLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 清除 XDSL 上 xdef 未允许的属性和未知子节点，并恢复少量可由 XDef 唯一判定的结构错位。
 *
 * <p>结构恢复只重挂或拆掉已有节点：把错位的子节点放入父级唯一声明的容器，或拆掉没有属性、
 * 没有非空文本的透明 wrapper。它不改变节点值、不补默认值，也不自动去重或做类型转换。
 * xdef 明确允许的 child、unknown-attr、体内容以及 validator 忽略的名字空间扩展会保留。
 * 需要唯一性、必填和值类型判断的结果仍由 {@link XDslValidator} 校验。</p>
 */
public class XDslCleaner {
    public static XDslCleaner INSTANCE = new XDslCleaner();

    public void cleanForXDef(String xdefPath, XNode node) {
        IXDefinition xdef = SchemaLoader.loadXDefinition(xdefPath);
        clean(node, xdef.getRootNode());
    }

    public void removeMergeOp(XNode node) {
        node.forEachNode(child -> {
            child.removeAttrsIf((name, value) -> {
                return name.startsWith(XDslKeys.DEFAULT.X_NS_PREFIX) && !name.equals(XDslKeys.DEFAULT.SCHEMA);
            });
        });
    }

    public void clean(XNode node, IXDefNode defNode) {
        if (defNode == null)
            return;

        clean(node, defNode, Collections.emptySet());
    }

    private void clean(XNode node, IXDefNode defNode, Set<String> inheritedCheckNs) {
        Set<String> checkNs = mergeCheckNs(defNode, inheritedCheckNs);
        clearAttrs(defNode, node, checkNs);

        String content = node.contentText();
        if ("...".equals(content)) {
            node.content(null);
            return;
        }

        if (defNode.getChildren().isEmpty() && defNode.getXdefValue() != null)
            return;

        int i = 0;
        while (i < node.getChildCount()) {
            XNode child = node.child(i);
            String tagName = child.getTagName();

            // 与 validator 一致：受检名字空间内没有显式声明的子节点不能由 wildcard/body 兜底。
            if (isCheckNsRejected(defNode, checkNs, tagName)) {
                node.removeChildByIndex(i);
                continue;
            }

            IXDefNode childDef = defNode.getChild(tagName);
            if (childDef != null) {
                clean(child, childDef, checkNs);
                i++;
                continue;
            }

            // body 与可忽略的扩展节点不是错位内容，不能拿来做结构猜测。
            if (allowsBodyChildren(defNode) || isIgnorableChild(tagName)) {
                i++;
                continue;
            }

            // 有内容的纯文本叶若同名属性已存在，只保留已有属性并删除子节点，不再搬或拆。
            if (isAttributeLikeLeaf(defNode, child)) {
                if (!node.hasAttr(tagName))
                    node.setAttr(tagName, child.content());
                node.removeChildByIndex(i);
                continue;
            }

            // 固定优先级：先拆透明 wrapper，再搬进唯一声明的容器。
            if (isTransparentWrapper(child, defNode)) {
                unwrap(node, i, child);
                continue;
            }

            if (relocateToContainer(node, i, child, defNode, checkNs)) {
                continue;
            }

            // 既有未知子节点清理回退：能回填同名的纯文本叶已在上面处理，否则删除。
            node.removeChildByIndex(i);
        }
    }

    private Set<String> mergeCheckNs(IXDefNode defNode, Set<String> checkNs) {
        if (defNode instanceof IXDefinition) {
            Set<String> own = ((IXDefinition) defNode).getXdefCheckNs();
            if (own != null && !own.isEmpty()) {
                Set<String> merged = new HashSet<>(checkNs);
                merged.addAll(own);
                return merged;
            }
        }
        return checkNs;
    }

    private boolean isCheckNsRejected(IXDefNode defNode, Set<String> checkNs, String tagName) {
        if (checkNs.isEmpty() || defNode.getChildren().isEmpty() || !StringHelper.hasNamespace(tagName))
            return false;

        String ns = StringHelper.getNamespace(tagName);
        return checkNs.contains(ns) && defNode.getChildren().get(tagName) == null;
    }

    private boolean allowsBodyChildren(IXDefNode defNode) {
        return defNode.getXdefBeanBodyProp() != null
                || (defNode.getXdefValue() != null
                && defNode.getXdefValue().isSupportBody(StdDomainRegistry.instance()));
    }

    private boolean isReservedNamespace(String tagName) {
        if (!StringHelper.hasNamespace(tagName))
            return false;

        String ns = StringHelper.getNamespace(tagName);
        return XLangConstants.X_NS.equals(ns) || XLangConstants.XPL_CORE_NS.equals(ns);
    }

    private boolean isIgnorableChild(String tagName) {
        return StringHelper.hasNamespace(tagName) && !isReservedNamespace(tagName);
    }

    private boolean isAttributeLikeLeaf(IXDefNode defNode, XNode child) {
        String tagName = child.getTagName();
        return defNode.getAttribute(tagName) != null && !child.hasChild() && child.hasContent();
    }

    private boolean isTransparentWrapper(XNode wrapper, IXDefNode defNode) {
        if (wrapper.hasAttr() || !StringHelper.isBlank(wrapper.contentText()))
            return false;
        if (isReservedNamespace(wrapper.getTagName()))
            return false;

        boolean hasElement = false;
        for (XNode child : wrapper.getChildren()) {
            if (!child.isElementNode())
                return false;
            if (defNode.getChildren().get(child.getTagName()) == null)
                return false;
            hasElement = true;
        }
        return hasElement;
    }

    private void unwrap(XNode node, int index, XNode wrapper) {
        List<XNode> children = new ArrayList<>(wrapper.getChildren());
        wrapper.detachChildren();
        wrapper.detach();
        node.insertChildren(index, children);
    }

    private boolean relocateToContainer(XNode node, int index, XNode child, IXDefNode defNode,
                                       Set<String> checkNs) {
        if (isReservedNamespace(child.getTagName()))
            return false;

        List<IXDefNode> candidates = new ArrayList<>();
        for (IXDefNode candidate : defNode.getChildren().values()) {
            if (candidate.getChildren().containsKey(child.getTagName()))
                candidates.add(candidate);
        }
        if (candidates.size() != 1)
            return false;

        IXDefNode containerDef = candidates.get(0);
        String containerTag = containerDef.getTagName();
        List<XNode> containers = node.childrenByTag(containerTag);
        if (containers.size() > 1)
            return false;

        IXDefNode childDef = containerDef.getChildren().get(child.getTagName());
        if (containers.size() == 1) {
            XNode container = containers.get(0);
            child.detach();
            container.appendChild(child);
            clean(child, childDef, checkNs);
            return true;
        }

        XNode container = XNode.make(child.getLocation(), containerTag);
        child.detach();
        container.appendChild(child);
        node.insertChild(index, container);
        return true;
    }

    private void clearAttrs(IXDefNode defNode, XNode node, Set<String> checkNs) {
        if (!node.hasAttr())
            return;

        Iterator<Map.Entry<String, ValueWithLocation>> it = node.attrValueLocs().entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, ValueWithLocation> entry = it.next();
            String name = entry.getKey();

            if (isCheckNsAttrRejected(defNode, checkNs, name)) {
                it.remove();
                continue;
            }

            if (defNode.getAttribute(name) != null)
                continue;

            if (name.startsWith(XDslKeys.DEFAULT.X_NS_PREFIX)) {
                it.remove();
                continue;
            }

            if (defNode.isAllowUnknownAttr() || isIgnorableAttr(name))
                continue;

            it.remove();
        }
    }

    private boolean isCheckNsAttrRejected(IXDefNode defNode, Set<String> checkNs, String name) {
        if (checkNs.isEmpty() || !StringHelper.hasNamespace(name))
            return false;

        String ns = StringHelper.getNamespace(name);
        return checkNs.contains(ns) && defNode.getAttributes().get(name) == null;
    }

    private boolean isIgnorableAttr(String name) {
        return XLangConstants.XMLNS_NAME.equals(name) || name.indexOf(':') > 0;
    }
}
