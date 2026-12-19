/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.decorator;

import io.nop.biz.model.BizActionModel;
import io.nop.biz.model.BizLoaderModel;
import io.nop.core.context.action.IServiceActionDecorator;
import io.nop.core.reflect.IFunctionModel;
import io.nop.observability.trace.TraceBizActionDecorator;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI2（Plan 2634）collector 单测：开关 on/off、
 * bizObjName 重载路径、null 防御、BizLoaderModel default 不产出。
 */
public class TestTraceBizActionDecoratorCollector {

    private static BizActionModel newActionModel(String name) {
        BizActionModel model = new BizActionModel();
        model.setName(name);
        return model;
    }

    /**
     * 以 JDK 动态代理构造最小 IFunctionModel（接口面大，匿名实现不现实）。
     */
    private static IFunctionModel funcModelNamed(String name) {
        return (IFunctionModel) Proxy.newProxyInstance(IFunctionModel.class.getClassLoader(),
                new Class<?>[]{IFunctionModel.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName()))
                        return name;
                    if ("getValue".equals(method.getName()))
                        return null;
                    if (method.getReturnType() == boolean.class)
                        return false;
                    return null;
                });
    }

    /**
     * 开关缺省（true）：BizActionModel 重载产出 TraceBizActionDecorator。
     */
    @Test
    public void testDefaultEnabledProducesDecorator() {
        TraceBizActionDecoratorCollector collector = new TraceBizActionDecoratorCollector();
        assertTrue(collector.isEnabled(), "switch default must be true");

        List<IServiceActionDecorator> decorators = new ArrayList<>();
        collector.collectDecorator("MyObject", newActionModel("get"), decorators);

        assertEquals(1, decorators.size());
        assertTrue(decorators.get(0) instanceof TraceBizActionDecorator);
    }

    /**
     * 开关关闭：不产出任何装饰器（显式配置语义，非静默吞没——开关判定在本收集器）。
     */
    @Test
    public void testDisabledProducesNothing() {
        TraceBizActionDecoratorCollector collector = new TraceBizActionDecoratorCollector();
        collector.setEnabled(false);

        List<IServiceActionDecorator> decorators = new ArrayList<>();
        collector.collectDecorator("MyObject", newActionModel("get"), decorators);
        collector.collectDecorator("MyObject", "get", funcModelNamed("fn"), decorators);

        assertEquals(0, decorators.size());
    }

    /**
     * 函数模型重载：显式 actionName 优先；actionName 缺省时回退 funcModel.getName()。
     */
    @Test
    public void testFunctionModelOverload() {
        TraceBizActionDecoratorCollector collector = new TraceBizActionDecoratorCollector();

        List<IServiceActionDecorator> withName = new ArrayList<>();
        collector.collectDecorator("MyObject", "query", null, withName);
        assertEquals(1, withName.size());

        List<IServiceActionDecorator> byFuncName = new ArrayList<>();
        collector.collectDecorator("MyObject", null, funcModelNamed("funcName"), byFuncName);
        assertEquals(1, byFuncName.size());
    }

    /**
     * null 防御：bizObjName / actionModel / actionName+funcModel 均无标识时不产出、不抛；
     * 显式 actionName + null funcModel 合法（降级语义显式：标识齐即建 span）。
     */
    @Test
    public void testNullIdentityProducesNothing() {
        TraceBizActionDecoratorCollector collector = new TraceBizActionDecoratorCollector();

        List<IServiceActionDecorator> decorators = new ArrayList<>();
        collector.collectDecorator(null, newActionModel("get"), decorators);
        collector.collectDecorator("MyObject", null, decorators);
        collector.collectDecorator("MyObject", null, funcModelNamed(null), decorators);
        assertEquals(0, decorators.size());

        List<IServiceActionDecorator> withActionName = new ArrayList<>();
        collector.collectDecorator("MyObject", "get", (IFunctionModel) null, withActionName);
        assertEquals(1, withActionName.size());
    }

    /**
     * BizLoaderModel 保持接口 default 空实现（显式 out-of-scope 裁定，Plan 2634）：不产出。
     */
    @Test
    public void testLoaderModelNotDecorated() {
        TraceBizActionDecoratorCollector collector = new TraceBizActionDecoratorCollector();
        List<IServiceActionDecorator> decorators = new ArrayList<>();
        collector.collectDecorator(new BizLoaderModel(), decorators);
        assertEquals(0, decorators.size());
    }
}
