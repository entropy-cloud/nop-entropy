/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dao.dialect;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.impl.DialectImpl;
import io.nop.dao.dialect.model.DialectFeatures;
import io.nop.dao.dialect.model.DialectModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T2 能力一致性：{@code supportDdlTransaction} 的
 * {@code dialect.xdef} 声明 ↔ 生成模型 ↔ 各 {@code dialect.xml} 显式取值 ↔ {@code IDialect} 访问器。
 *
 * <p>纪律：缺省 false、只有显式 true 才算支持；隐式提交方言（MySQL 族、Oracle 族、H2 族）
 * 永不 true。mssql 经 T3 真库双路径五判据取证翻转为 true（plan 2679 Phase 4，2026-12-25）；
 * postgresql 判据 2 未成立（守卫存在性探针在 unit 事务内 abort pg 事务），维持 false。
 */
public class TestDialectDdlTransactionCapability {

    static final String DIALECT_DIR = "/nop/dao/dialect";
    static final String DIALECT_SUFFIX = ".dialect.xml";
    static final String PROP = "supportDdlTransaction";

    /**
     * 组合片段：被多个方言 x:extends，写值会污染全部子方言，因此不得声明该属性。
     */
    static final Set<String> MIXIN_FRAGMENTS = Set.of("geo-support", "window-expr-support");

    /**
     * 证据表：每个非 mixin 方言文件（含 default 合并基线）的显式取值。
     * 全部 false 是裁定结果：没有任何方言取得真库上的 DDL 回滚证据；
     * H2/MySQL/Oracle 族的 DDL 隐式提交，永不翻 true。
     */
    static final Map<String, Boolean> EXPECTED = new LinkedHashMap<>();

    static {
        for (String name : new String[]{"db2", "default", "dm", "duckdb", "es", "h2", "h2gis",
                "mariadb", "mysql", "mysql5.7", "oracle", "oracle-reverse",
                "postgis", "postgresql", "tdengine"}) {
            EXPECTED.put(name, Boolean.FALSE);
        }
        // Plan 2679 WI17 Phase 4：mssql 五判据全过后翻转为 true（T3 实测 2026-12-25）
        EXPECTED.put("mssql", Boolean.TRUE);
    }

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    static IDialect dialectOf(String name) {
        IDialect dialect = DialectManager.instance().getDialect(name);
        assertTrue(dialect instanceof DialectImpl, () -> name + " must resolve to DialectImpl");
        return dialect;
    }

    /** 枚举 VFS 上的全部方言XML原文，按方言名排序。 */
    static Map<String, XNode> rawDialectNodes() {
        Collection<? extends IResource> resources = VirtualFileSystem.instance()
                .getAllResources(DIALECT_DIR, DIALECT_SUFFIX);
        assertNotNull(resources, "VFS must expose " + DIALECT_DIR + "*" + DIALECT_SUFFIX);
        Map<String, XNode> map = new TreeMap<>();
        for (IResource resource : resources) {
            String path = resource.getPath();
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            String name = fileName.substring(0, fileName.length() - DIALECT_SUFFIX.length());
            map.put(name, XNodeParser.instance().parseFromResource(resource));
        }
        return map;
    }

    /**
     * 直接解析 18 个 XML 原文：16 个非 mixin 文件必须显式声明该属性且取值与证据表一致；
     * 2 个 mixin 片段不得声明。缺显式值即失败（不是默认通过）。
     */
    @Test
    public void testRawXmlExplicitValues() {
        Map<String, XNode> nodes = rawDialectNodes();
        assertEquals(EXPECTED.size() + MIXIN_FRAGMENTS.size(), nodes.size(),
                "dialect resource set changed: " + nodes.keySet());

        for (Map.Entry<String, Boolean> entry : EXPECTED.entrySet()) {
            String name = entry.getKey();
            XNode root = nodes.get(name);
            assertNotNull(root, name + ".dialect.xml must exist");
            XNode features = root.childByTag("features");
            assertNotNull(features, name + " must declare <features>");
            assertTrue(features.hasAttr(PROP),
                    name + " must explicitly declare " + PROP
                            + " (never rely on inherited/null default)");
            assertEquals(entry.getValue().toString(), features.attrText(PROP),
                    name + " " + PROP + " must equal the evidence table value");
        }

        for (String name : MIXIN_FRAGMENTS) {
            XNode root = nodes.get(name);
            assertNotNull(root, name + ".dialect.xml must exist");
            XNode features = root.childByTag("features");
            if (features != null) {
                assertFalse(features.hasAttr(PROP),
                        name + " is a mixin fragment: declaring " + PROP + " would pollute every child dialect");
            }
        }
    }

    /**
     * 接线：XML 原文取值 → 合并后的 DialectFeatures → IDialect 访问器，三者一致；
     * 同时锁定 supportTransaction 的既有取值不变（BC）。
     */
    @Test
    public void testAccessorWiringAndLegacyFlagUnchanged() {
        for (String name : new String[]{"h2", "mysql", "postgresql"}) {
            DialectModel model = dialectOf(name).getDialectModel();
            assertEquals(Boolean.FALSE, model.getFeatures().getSupportDdlTransaction(),
                    name + " merged features must be explicit false");
            assertFalse(dialectOf(name).isSupportDdlTransaction(), name + " accessor must be false");
            // BC：旧位取值不受新位影响（default.dialect.xml 配 true，各方言继承）
            assertEquals(Boolean.TRUE, model.getFeatures().getSupportTransaction(),
                    name + " supportTransaction must stay unchanged");
            assertTrue(dialectOf(name).isSupportTransaction(), name + " legacy accessor must stay true");
        }
    }

    /**
     * 未配置（null）必须归一为 false，不存在 null→true：用完整方言模型克隆后替换为空 features。
     */
    @Test
    public void testUnconfiguredFeatureNormalizesToFalse() {
        DialectFeatures empty = new DialectFeatures();
        assertNull(empty.getSupportDdlTransaction(), "generated model unconfigured value is null");

        DialectModel model = dialectOf("h2").getDialectModel().cloneInstance();
        model.setFeatures(empty);
        DialectImpl probe = new DialectImpl(model);
        assertFalse(probe.isSupportDdlTransaction(),
                "null capability must normalize to false, never true");
    }
}
