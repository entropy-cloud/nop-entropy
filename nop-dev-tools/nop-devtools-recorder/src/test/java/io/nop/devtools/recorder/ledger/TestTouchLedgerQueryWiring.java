/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.core.lang.xml.XNode;
import io.nop.core.resource.impl.ClassPathResource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * observability-analysis-fusion WI4（Plan 2637）装配面验证（review F1 裁定的两层机制
 * 之 XML 层）：`DevTouchLedger` bean 已注册进 recorder-defaults.beans.xml 且
 * biz-defaults 的 by-annotation collect 表达式在案——收集归属机械可核。运行期语义连通
 * 由 {@link TestTouchLedgerQueryEndToEnd} 的真实 BizObjectManager 装配覆盖；by-annotation
 * collect 机制本身由 nop-biz 既有装配在案（recorder 无容器测试先例，WI3 deviation-3）。
 */
public class TestTouchLedgerQueryWiring {

    @Test
    public void testQueryBizModelRegisteredAndCollectFacePresent() {
        XNode beans = XNode.parseFromResource(new ClassPathResource(
                "classpath:_vfs/nop/devtools/recorder/beans/recorder-defaults.beans.xml"));
        assertNotNull(beans, "recorder-defaults.beans.xml must be parseable");

        XNode bean = findBean(beans, "nopTouchLedgerQueryBizModel");
        assertNotNull(bean, "nopTouchLedgerQueryBizModel bean must be registered");
        assertEquals("io.nop.devtools.recorder.ledger.TouchLedgerQueryBizModel", bean.attrText("class"));

        XNode bizDefaults = XNode.parseFromResource(new ClassPathResource(
                "classpath:_vfs/nop/biz/beans/biz-defaults.beans.xml"));
        assertNotNull(bizDefaults);
        XNode manager = findBean(bizDefaults, "nopBizObjectManager");
        assertNotNull(manager);
        XNode prop = manager.element("property");
        XNode collect = findCollectByAnnotation(manager);
        assertNotNull(collect, "bizModelBeans must be collected by @BizModel annotation");
        assertEquals("io.nop.api.core.annotations.biz.BizModel", collect.attrText("by-annotation"));
    }

    private static XNode findCollectByAnnotation(XNode manager) {
        for (XNode prop : manager.elements("property")) {
            if (!"bizModelBeans".equals(prop.attrText("name")))
                continue;
            for (XNode child : prop.elements()) {
                if (child.getTagNameWithoutNs().equals("collect-beans")
                        && "io.nop.api.core.annotations.biz.BizModel".equals(child.attrText("by-annotation")))
                    return child;
            }
        }
        return null;
    }

    private static XNode findBean(XNode beans, String beanId) {
        for (XNode bean : beans.elements("bean")) {
            if (beanId.equals(bean.attrText("id")))
                return bean;
        }
        return null;
    }
}
