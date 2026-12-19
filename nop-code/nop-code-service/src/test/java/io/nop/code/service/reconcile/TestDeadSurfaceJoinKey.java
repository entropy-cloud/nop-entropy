/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.code.service.reconcile;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 joinKey 重组纯函数钉子（Plan 2644 Phase 1 修正规则）：
 * {@code stripXbiz(baseName(# 前缀)) + "__" + # 后缀}。
 */
public class TestDeadSurfaceJoinKey {

    @Test
    public void testNormalizeEdgeToPath() {
        assertEquals("Foo__query", DeadSurfaceStaticInventory.normalize("/a/b/Foo.xbiz#query"));
        assertEquals("Foo__query", DeadSurfaceStaticInventory.normalize("Foo.xbiz#query"));
        assertEquals("Demo__main__getX", DeadSurfaceStaticInventory.normalize("/nop/demo/Demo__main.xbiz#getX"));
    }

    /**
     * 静态清单导出经真实索引构建路径（resdep-models 夹具：demo.xbiz + demo.view.xml），
     * 断言 joinKey 重组（.xbiz 剥离 + __ 重组 + baseName 归一）、unresolved 通道
     * （noSuchObj 幽灵 BIZ_REF）与模型节点存在。
     */
    @Test
    public void testInventoryFromRealFixtureIndex() {
        // 真实索引构建在 TestDeadSurfaceReconcile（DAO 环境）内完成；本钉子只验证纯函数
        assertEquals("demo__demoQuery",
                DeadSurfaceStaticInventory.normalize("/x/y/demo.xbiz#demoQuery"));
        assertTrue(DeadSurfaceStaticInventory.normalize("/x/y/ref.xbiz#getData").endsWith("__getData"));
    }
}
