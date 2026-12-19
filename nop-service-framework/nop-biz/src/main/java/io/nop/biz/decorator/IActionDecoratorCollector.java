/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.decorator;

import io.nop.biz.model.BizActionModel;
import io.nop.biz.model.BizLoaderModel;
import io.nop.core.context.action.IServiceActionDecorator;
import io.nop.core.reflect.IFunctionModel;

import java.util.List;

public interface IActionDecoratorCollector {
    void collectDecorator(IFunctionModel funcModel, List<IServiceActionDecorator> decorators);

    void collectDecorator(BizActionModel actionModel, List<IServiceActionDecorator> decorators);

    default void collectDecorator(BizLoaderModel loaderModel, List<IServiceActionDecorator> decorators) {

    }

    /**
     * 携带 bizObjName 的装饰器收集（observability-analysis-fusion WI2，Plan 2634）。
     * 默认忽略 bizObjName 委托给既有重载，保持既有实现二进制兼容。
     */
    default void collectDecorator(String bizObjName, BizActionModel actionModel,
                                  List<IServiceActionDecorator> decorators) {
        collectDecorator(actionModel, decorators);
    }

    /**
     * 携带 bizObjName/actionName 的装饰器收集（函数模型路径，observability WI2，Plan 2634）。
     * 默认忽略标识参数委托给既有重载。
     */
    default void collectDecorator(String bizObjName, String actionName, IFunctionModel funcModel,
                                  List<IServiceActionDecorator> decorators) {
        collectDecorator(funcModel, decorators);
    }
}
