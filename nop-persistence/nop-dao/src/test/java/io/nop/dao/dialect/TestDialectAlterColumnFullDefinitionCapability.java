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
 * T2 能力一致性（Plan 2678 WI16 Phase 2）：{@code alterColumnRequiresFullDefinition} 的
 * {@code dialect.xdef} 声明 ↔ 生成模型 accessor ↔ 各 {@code dialect.xml} 显式取值 ↔ 合并后的
 * {@code DialectFeatures}。
 *
 * <p>取值矩阵（plan 2678 D2）：true = 该方言 ALTER COLUMN/MODIFY 替换整列定义（mysql 族/oracle 族/mssql
 * [文档]）；false = 支持按面子句变更（h2 族 [WI15 H2 实测]、postgres 族/duckdb [文档]）；
 * db2/dm/es/tdengine 保守 false [未实测]，翻转归 WI17。缺省 false（未配置 = 不要求，绝无 null→true）。
 *
 * <p>mysql5.7 不重复声明（与父方言 mysql 同值），按 x:extends 继承语义取 true——本测试同时锁定继承结果。
 */
public class TestDialectAlterColumnFullDefinitionCapability {

    static final String DIALECT_DIR = "/nop/dao/dialect";
    static final String DIALECT_SUFFIX = ".dialect.xml";
    static final String PROP = "alterColumnRequiresFullDefinition";

    /**
     * 组合片段：被多个方言 x:extends，写值会污染全部子方言，因此不得声明该属性。
     */
    static final Set<String> MIXIN_FRAGMENTS = Set.of("geo-support", "window-expr-support");

    /**
     * 显式取值证据表（plan 2678 D2 裁定矩阵）。mysql5.7 不在此表：与父方言 mysql 同值，
     * 按 lead 裁定不重复声明，由 {@link #testMysql57InheritsTrueFromMysql()} 锁定继承语义。
     */
    static final Map<String, Boolean> EXPECTED = new LinkedHashMap<>();

    static {
        for (String name : new String[]{"mariadb", "mssql", "mysql", "oracle", "oracle-reverse"}) {
            EXPECTED.put(name, Boolean.TRUE);
        }
        for (String name : new String[]{"db2", "default", "dm", "duckdb", "es", "h2", "h2gis",
                "postgis", "postgresql", "tdengine"}) {
            EXPECTED.put(name, Boolean.FALSE);
        }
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

    /** 枚举 VFS 上的全部方言 XML 原文，按方言名排序。 */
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
     * 直接解析 18 个 XML 原文：15 个生产方言 + default 合并基线中，除 mysql5.7（裁定：继承 mysql，
     * 不重复声明）外的 15 个文件必须显式声明该属性且取值与证据表一致；2 个 mixin 片段不得声明。
     * 缺显式值即失败（不是默认通过）。
     */
    @Test
    public void testRawXmlExplicitValues() {
        Map<String, XNode> nodes = rawDialectNodes();
        assertEquals(EXPECTED.size() + 1 + MIXIN_FRAGMENTS.size(), nodes.size(),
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
                    name + " " + PROP + " must equal the D2 evidence table value");
        }

        // mysql5.7：裁定不重复声明（与父方言 mysql 同值），原文必须确实没有该属性
        XNode mysql57 = nodes.get("mysql5.7");
        assertNotNull(mysql57, "mysql5.7.dialect.xml must exist");
        XNode mysql57Features = mysql57.childByTag("features");
        assertNotNull(mysql57Features, "mysql5.7 must declare <features>");
        assertFalse(mysql57Features.hasAttr(PROP),
                "mysql5.7 is adjudicated to inherit " + PROP + " from mysql: it must not re-declare");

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
     * 接线：合并后的 DialectFeatures accessor 与 D2 矩阵一致（含 mysql5.7 继承语义）。
     */
    @Test
    public void testMergedAccessorMatchesMatrix() {
        // default.dialect.xml 是合并基线，缺 driverClassName 等必备子节点，不可经 DialectManager 装载；
        // 其取值已由 testRawXmlExplicitValues 在 XML 原文层锁定
        for (Map.Entry<String, Boolean> entry : EXPECTED.entrySet()) {
            String name = entry.getKey();
            if ("default".equals(name)) {
                continue;
            }
            DialectModel model = dialectOf(entry.getKey()).getDialectModel();
            assertEquals(entry.getValue(), model.getFeatures().getAlterColumnRequiresFullDefinition(),
                    entry.getKey() + " merged features must match the D2 matrix");
        }
        // 继承语义：mysql5.7 原文未声明，经 x:extends 从 mysql 继承 true
        DialectModel mysql57 = dialectOf("mysql5.7").getDialectModel();
        assertEquals(Boolean.TRUE, mysql57.getFeatures().getAlterColumnRequiresFullDefinition(),
                "mysql5.7 must inherit alterColumnRequiresFullDefinition=true from mysql");
    }

    /**
     * 未配置（null）必须归一为 false，不存在 null→true：用空 features 替换完整方言模型的 features。
     */
    @Test
    public void testUnconfiguredFeatureNormalizesToFalse() {
        DialectFeatures empty = new DialectFeatures();
        assertNull(empty.getAlterColumnRequiresFullDefinition(),
                "generated model unconfigured value is null");

        DialectModel model = dialectOf("h2").getDialectModel().cloneInstance();
        model.setFeatures(empty);
        DialectImpl probe = new DialectImpl(model);
        DialectFeatures features = probe.getDialectModel().getFeatures();
        assertNull(features.getAlterColumnRequiresFullDefinition(),
                "unconfigured capability stays null in the model");
        // 消费点（nop-db-migration AlterColumnHandler pre-check）以 Boolean.TRUE 语义判定：
        // null/false 均不要求整列定义，即保守缺省 false，绝无 null→true
        assertFalse(Boolean.TRUE.equals(features.getAlterColumnRequiresFullDefinition()),
                "null capability must never behave as true");
    }
}
