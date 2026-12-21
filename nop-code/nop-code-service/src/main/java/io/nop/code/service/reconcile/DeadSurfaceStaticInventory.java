/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.code.service.reconcile;

import io.nop.code.dao.entity.NopCodeSymbol;
import io.nop.code.service.NopCodeErrors;
import io.nop.code.dao.entity.NopResourceDependency;
import io.nop.api.core.exceptions.NopException;
import io.nop.dao.api.IDaoProvider;
import io.nop.dao.api.IEntityDao;
import io.nop.api.core.beans.FilterBeans;
import io.nop.api.core.beans.query.QueryBean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 静态清单导出（observability-analysis-fusion WI5，Plan 2644 Phase 1）：从
 * `NopResourceDependency` 边表与 `NopCodeSymbol`（BIZ_METHOD）导出
 * bizAction / modelResource 两类节点的 joinKey 与入边数，供
 * {@link DeadSurfaceBizModel} 与 WI3 全量触达账本（dataSource=full）对拍。
 *
 * <p>名称重组规则（Plan 2644 Scope 固定规则，review F1/F2 裁定）：
 * joinKey = {@code stripXbiz(baseName(# 前缀)) + "__" + # 后缀}——symbol
 * qualifiedName（形如 {@code Foo.xbiz#action}）与 resolved BIZ_REF 边 toPath
 * （形如 {@code /a/b/Foo.xbiz#action}）先归一到 {@code baseName#action} 再计数。
 * 模型资源节点 = resolved 边端点中不含 {@code #} 的 vfs 路径（字面相等）。</p>
 *
 * <p>入边计数排除 self 边与 LOADER_REF 边；resolved=false 的 BIZ_REF 边（toPath=裸
 * bizObj）与不可解析名称归 unresolved 集（带 reason），不跳过、不静默丢弃。
 * 导出规模受索引侧 maxEdges 上限封顶（边表 per-index 规模即上界）。</p>
 */
public final class DeadSurfaceStaticInventory {

    private static final Logger LOG = LoggerFactory.getLogger(DeadSurfaceStaticInventory.class);

    public static final String KIND_BIZ_ACTION = "bizAction";
    public static final String KIND_MODEL_RESOURCE = "modelResource";

    /** 静态节点（三态判定输入）：joinKey/path + 入边数。 */
    public static final class StaticNode {
        private final String key;
        private int inbound;

        StaticNode(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public int inbound() {
            return inbound;
        }

        void incrementInbound() {
            inbound++;
        }
    }

    /** unresolved 条目（如实登记，不猜测归属）。 */
    public static final class UnresolvedItem {
        private final String channel; // ledgerGhost / staticUnparseable
        private final String kind;
        private final String value;
        private final String reason;

        UnresolvedItem(String channel, String kind, String value, String reason) {
            this.channel = channel;
            this.kind = kind;
            this.value = value;
            this.reason = reason;
        }

        public String channel() {
            return channel;
        }

        public String kind() {
            return kind;
        }

        public String value() {
            return value;
        }

        public String reason() {
            return reason;
        }
    }

    private final Map<String, StaticNode> bizActions = new TreeMap<>();
    private final Map<String, StaticNode> modelResources = new TreeMap<>();
    private final List<UnresolvedItem> unresolved = new ArrayList<>();

    /**
     * 按 indexId 导出静态清单。indexId 为空时要求边表/symbol 表恰有一个 index
     * 才可推导，否则显式失败（不猜测）。
     */
    public static DeadSurfaceStaticInventory export(IDaoProvider daoProvider, String indexId) {
        String resolvedIndexId = indexId != null ? indexId : resolveSingleIndexId(daoProvider);
        DeadSurfaceStaticInventory inventory = new DeadSurfaceStaticInventory();
        inventory.load(daoProvider, resolvedIndexId);
        return inventory;
    }

    private static String resolveSingleIndexId(IDaoProvider daoProvider) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        // F-nop-code-service-20：只需 distinct indexId，不整表加载
        io.nop.api.core.beans.query.QueryBean query = new io.nop.api.core.beans.query.QueryBean();
        query.addField(io.nop.api.core.beans.query.QueryFieldBean.forField("indexId"));
        query.setDistinct(true);
        List<NopResourceDependency> rows = dao.findAllByQuery(query);
        Set<String> indexIds = new LinkedHashSet<>();
        for (NopResourceDependency row : rows)
            indexIds.add(row.getIndexId());
        if (indexIds.size() != 1)
            throw new NopException(NopCodeErrors.ERR_CODE_INDEX_AMBIGUOUS)
                    .param("indexIds", String.join(",", indexIds));
        return indexIds.iterator().next();
    }

    private void load(IDaoProvider daoProvider, String indexId) {
        loadEdges(daoProvider, indexId);
        loadBizMethodSymbols(daoProvider, indexId);
    }

    private void loadEdges(IDaoProvider daoProvider, String indexId) {
        IEntityDao<NopResourceDependency> dao = daoProvider.daoFor(NopResourceDependency.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        for (NopResourceDependency row : dao.findAllByQuery(query)) {
            boolean resolved = Boolean.TRUE.equals(row.getResolved());
            String edgeType = row.getEdgeType();
            String from = row.getFromPath();
            String to = row.getToPath();

            if (!resolved) {
                // unresolved BIZ_REF（toPath=裸 bizObj）与 slash-ref 等不可解析边 → unresolved 通道
                String reason = "unresolved-edge";
                if ("BIZ_REF".equals(edgeType))
                    reason = "unresolved-biz-ref";
                else if (to != null && to.startsWith("unresolved-slash-ref:"))
                    reason = "unresolved-slash-ref";
                unresolved.add(new UnresolvedItem("staticUnparseable", edgeType, to, reason));
                continue;
            }
            if ("LOADER_REF".equals(edgeType))
                continue; // 排除 LOADER_REF（Scope 固定规则）
            if (from != null && from.equals(to))
                continue; // self 边排除

            int hash = to == null ? -1 : to.indexOf('#');
            if ("BIZ_REF".equals(edgeType) && hash > 0) {
                // resolved BIZ_REF：toPath=<xbizPath>#<method> → bizAction 节点（入边计数）
                StaticNode node = bizActionNode(normalize(to));
                node.incrementInbound();
                // fromPath 若也是 biz 片段（含 #），不产生节点；否则作为模型端点
                if (from.indexOf('#') < 0)
                    ensureModelNode(from);
            } else {
                // 非 BIZ_REF resolved 边：模型资源端点；toPath 含 # 时（slot 片段，如
                // meta.xmeta#data）取 # 前的文件路径为节点，slot 后缀不参与三态
                String modelTo = hash > 0 ? to.substring(0, hash) : to;
                ensureModelNode(modelTo);
                if (from != null && from.indexOf('#') < 0)
                    ensureModelNode(from);
            }
        }
    }

    private void loadBizMethodSymbols(IDaoProvider daoProvider, String indexId) {
        IEntityDao<NopCodeSymbol> dao = daoProvider.daoFor(NopCodeSymbol.class);
        QueryBean query = new QueryBean();
        query.addFilter(FilterBeans.eq("indexId", indexId));
        query.addFilter(FilterBeans.eq("kind", "BIZ_METHOD"));
        for (NopCodeSymbol symbol : dao.findAllByQuery(query)) {
            String qn = symbol.getQualifiedName();
            String name = symbol.getName();
            if (qn == null || name == null || qn.indexOf('#') < 0) {
                unresolved.add(new UnresolvedItem("staticUnparseable", "BIZ_METHOD",
                        qn != null ? qn : name, "symbol-missing-name-or-qualified-name"));
                continue;
            }
            String prefix = qn.substring(0, qn.indexOf('#'));
            String suffix = qn.substring(qn.indexOf('#') + 1);
            if (!suffix.equals(name))
                suffix = name; // qualifiedName 的 # 后缀与 name 冲突时以 name 为准（adapter 契约）
            String base = stripXbiz(baseName(prefix));
            if (base.isEmpty()) {
                unresolved.add(new UnresolvedItem("staticUnparseable", "BIZ_METHOD", qn,
                        "cannot-strip-xbiz"));
                continue;
            }
            bizActions.computeIfAbsent(base + "__" + suffix, DeadSurfaceStaticInventory.StaticNode::new);
        }
    }

    private StaticNode bizActionNode(String key) {
        return bizActions.computeIfAbsent(key, DeadSurfaceStaticInventory.StaticNode::new);
    }

    private void ensureModelNode(String path) {
        if (path != null && !path.isEmpty())
            modelResources.computeIfAbsent(path, DeadSurfaceStaticInventory.StaticNode::new);
    }

    /**
     * 边 toPath 归一：{@code /a/b/Foo.xbiz#action} → {@code Foo__action}。
     */
    public static String normalize(String edgeToPath) {
        int hash = edgeToPath.indexOf('#');
        String prefix = hash > 0 ? edgeToPath.substring(0, hash) : edgeToPath;
        String suffix = hash > 0 ? edgeToPath.substring(hash + 1) : "";
        return stripXbiz(baseName(prefix)) + "__" + suffix;
    }

    static String baseName(String path) {
        if (path == null)
            return "";
        int pos = path.lastIndexOf('/');
        return pos < 0 ? path : path.substring(pos + 1);
    }

    static String stripXbiz(String name) {
        if (name != null && name.endsWith(".xbiz"))
            return name.substring(0, name.length() - ".xbiz".length());
        return name;
    }

    public Map<String, StaticNode> bizActions() {
        return bizActions;
    }

    public Map<String, StaticNode> modelResources() {
        return modelResources;
    }

    public List<UnresolvedItem> unresolved() {
        return unresolved;
    }

    /** 调试/导出用只读视图（key → inbound）。 */
    public Map<String, Integer> bizActionInbound() {
        Map<String, Integer> ret = new LinkedHashMap<>();
        bizActions.forEach((k, v) -> ret.put(k, v.inbound()));
        return ret;
    }
}
