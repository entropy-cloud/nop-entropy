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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 清除 XDSL 上 xdef 未允许的属性和未知子节点，并恢复少量可由 XDef 唯一判定的结构错位。
 *
 * <p>结构恢复只在目标唯一且不覆盖已有数据时进行：把错位的子节点放入父级唯一声明的容器，
 * 拆掉没有属性、没有非空文本的透明 wrapper，把大小写/连字符/下划线的名称变体恢复成
 * 显式声明，并在一个属性唯一对应可接收文本的显式子节点时把值搬成子节点。它保留文本和来源位置，
 * 不补默认值，也不自动去重或做类型转换。xdef 已经允许的 child、unknown-attr、body 内容以及
 * validator 忽略的名字空间扩展先于名称猜测保留。需要唯一性、必填和值类型判断的结果仍由
 * {@link XDslValidator} 校验。</p>
 */
public class XDslCleaner {
    public static XDslCleaner INSTANCE = new XDslCleaner();

    private static final class NameMatch {
        final String attrName;
        final String childTag;
        final IXDefNode childDef;

        NameMatch(String attrName, String childTag, IXDefNode childDef) {
            this.attrName = attrName;
            this.childTag = childTag;
            this.childDef = childDef;
        }

        String targetKey() {
            return attrName != null ? "attr:" + attrName : "child:" + childTag;
        }
    }

    private static final class ContainerMatch {
        final String containerTag;
        final String childTag;
        final IXDefNode childDef;

        ContainerMatch(String containerTag, String childTag, IXDefNode childDef) {
            this.containerTag = containerTag;
            this.childTag = childTag;
            this.childDef = childDef;
        }
    }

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

            IXDefNode childDef = defNode.getChildren().get(tagName);
            if (childDef != null) {
                clean(child, childDef, checkNs);
                i++;
                continue;
            }

            childDef = defNode.getXdefUnknownTag();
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

            // accepted-first：只有 wildcard/body 都没有接受，才按名称变体找显式声明。
            NameMatch match = findNameMatch(defNode, tagName);
            if (match != null) {
                if (match.childDef != null) {
                    child.setTagName(match.childTag);
                    clean(child, match.childDef, checkNs);
                    i++;
                    continue;
                }
                if (match.attrName != null && !child.hasChild() && child.hasContent()) {
                    if (!node.hasAttr(match.attrName))
                        node.setAttr(match.attrName, child.content());
                    node.removeChildByIndex(i);
                    continue;
                }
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

    private String namingKey(String name) {
        if (name == null || name.indexOf(':') >= 0)
            return null;

        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c != '-' && c != '_')
                sb.append(Character.toLowerCase(c));
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private NameMatch findNameMatch(IXDefNode defNode, String name) {
        String key = namingKey(name);
        if (key == null)
            return null;

        String attrName = null;
        int attrCount = 0;
        for (String attr : defNode.getAttributes().keySet()) {
            if (key.equals(namingKey(attr))) {
                attrName = attr;
                attrCount++;
            }
        }

        String childTag = null;
        IXDefNode childDef = null;
        int childCount = 0;
        for (Map.Entry<String, ? extends IXDefNode> entry : defNode.getChildren().entrySet()) {
            if (entry.getValue().isUnknownTag())
                continue;
            if (key.equals(namingKey(entry.getKey()))) {
                childTag = entry.getKey();
                childDef = entry.getValue();
                childCount++;
            }
        }

        if (attrCount + childCount != 1)
            return null;
        return new NameMatch(attrName, childTag, childDef);
    }

    private boolean hasChildWithNamingKey(XNode node, String tagName) {
        String key = namingKey(tagName);
        if (key == null)
            return false;
        for (XNode child : node.getChildren()) {
            if (child.isElementNode() && key.equals(namingKey(child.getTagName())))
                return true;
        }
        return false;
    }

    private boolean isDeclaredChildTag(IXDefNode defNode, String tagName) {
        if (defNode.getChildren().get(tagName) != null)
            return true;
        NameMatch match = findNameMatch(defNode, tagName);
        return match != null && match.childDef != null;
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
            if (!isDeclaredChildTag(defNode, child.getTagName()))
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

        List<ContainerMatch> candidates = new ArrayList<>();
        for (Map.Entry<String, ? extends IXDefNode> entry : defNode.getChildren().entrySet()) {
            if (entry.getValue().isUnknownTag())
                continue;
            ContainerMatch match = resolveContainerChild(entry.getValue(), entry.getKey(), child.getTagName());
            if (match != null)
                candidates.add(match);
        }
        if (candidates.size() != 1)
            return false;

        ContainerMatch match = candidates.get(0);
        List<XNode> containers = findContainerInstances(node, defNode, match.containerTag);
        if (containers.size() > 1)
            return false;

        child.setTagName(match.childTag);
        if (containers.size() == 1) {
            XNode container = containers.get(0);
            if (!match.containerTag.equals(container.getTagName()))
                container.setTagName(match.containerTag);
            child.detach();
            container.appendChild(child);
            clean(child, match.childDef, checkNs);
            return true;
        }

        XNode container = XNode.make(child.getLocation(), match.containerTag);
        child.detach();
        container.appendChild(child);
        node.insertChild(index, container);
        return true;
    }

    private ContainerMatch resolveContainerChild(IXDefNode containerDef, String containerTag, String tagName) {
        IXDefNode childDef = containerDef.getChildren().get(tagName);
        if (childDef != null)
            return new ContainerMatch(containerTag, tagName, childDef);

        // wildcard/body 先接受实际 tag，不能为了 canonical 再把它解释为显式 child。
        if (containerDef.getXdefUnknownTag() != null || allowsBodyChildren(containerDef))
            return null;

        NameMatch match = findNameMatch(containerDef, tagName);
        if (match == null || match.childDef == null)
            return null;
        return new ContainerMatch(containerTag, match.childTag, match.childDef);
    }

    private List<XNode> findContainerInstances(XNode node, IXDefNode defNode, String containerTag) {
        List<XNode> containers = new ArrayList<>();
        for (XNode sibling : node.getChildren()) {
            if (!sibling.isElementNode())
                continue;

            String tagName = sibling.getTagName();
            if (containerTag.equals(tagName)) {
                containers.add(sibling);
                continue;
            }

            // exact 命中另一个声明的 sibling 永远属于那个声明，不能当作容器的名称变体。
            if (defNode.getChildren().get(tagName) != null)
                continue;
            if (defNode.getXdefUnknownTag() != null || allowsBodyChildren(defNode) || isIgnorableChild(tagName))
                continue;

            NameMatch match = findNameMatch(defNode, tagName);
            if (match != null && match.childDef != null && containerTag.equals(match.childTag))
                containers.add(sibling);
        }
        return containers;
    }

    private void clearAttrs(IXDefNode defNode, XNode node, Set<String> checkNs) {
        if (!node.hasAttr())
            return;

        List<String> names = new ArrayList<>(node.attrValueLocs().keySet());
        Map<String, NameMatch> recoverable = new HashMap<>();
        Map<String, Integer> targetCounts = new HashMap<>();

        // 先对全部来源计数：两个属性归一到同一目标时两个都不转换，不能由迭代顺序决定赢家。
        for (String name : names) {
            if (isCheckNsAttrRejected(defNode, checkNs, name))
                continue;
            if (defNode.getAttribute(name) != null)
                continue;
            if (name.startsWith(XDslKeys.DEFAULT.X_NS_PREFIX))
                continue;
            if (defNode.isAllowUnknownAttr() || isIgnorableAttr(name))
                continue;

            NameMatch match = findNameMatch(defNode, name);
            if (match == null || !isRecoverableAttrTarget(node, match))
                continue;
            recoverable.put(name, match);
            targetCounts.merge(match.targetKey(), 1, Integer::sum);
        }

        for (String name : names) {
            if (!node.hasAttr(name))
                continue;

            if (isCheckNsAttrRejected(defNode, checkNs, name)) {
                node.removeAttr(name);
                continue;
            }

            if (defNode.getAttribute(name) != null)
                continue;

            if (name.startsWith(XDslKeys.DEFAULT.X_NS_PREFIX)) {
                node.removeAttr(name);
                continue;
            }

            if (defNode.isAllowUnknownAttr() || isIgnorableAttr(name))
                continue;

            ValueWithLocation value = node.attrValueLoc(name);
            NameMatch match = recoverable.get(name);
            if (match != null && targetCounts.getOrDefault(match.targetKey(), 0) == 1) {
                if (match.attrName != null) {
                    node.removeAttr(name);
                    node.attrValueLoc(match.attrName, value);
                    continue;
                }
                if (match.childDef != null && canConvertAttrToChild(node, match)) {
                    node.removeAttr(name);
                    XNode child = XNode.make(value.getLocation(), match.childTag);
                    child.content(value.getLocation(), value.getValue());
                    node.appendChild(child);
                    continue;
                }
            }

            node.removeAttr(name);
        }
    }

    private boolean isRecoverableAttrTarget(XNode node, NameMatch match) {
        if (match.attrName != null)
            return !node.hasAttr(match.attrName);
        return match.childDef != null && canConvertAttrToChild(node, match);
    }

    private boolean canConvertAttrToChild(XNode node, NameMatch match) {
        if (match.childDef.getXdefValue() == null)
            return false;
        if ("...".equals(node.contentText()))
            return false;
        return !hasChildWithNamingKey(node, match.childTag);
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
