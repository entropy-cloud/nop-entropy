/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.impl;

import io.nop.api.core.util.OrderedComparator;
import io.nop.biz.api.IBizObject;
import io.nop.biz.decorator.IActionDecoratorCollector;
import io.nop.biz.model.BizActionModel;
import io.nop.core.context.action.IServiceAction;
import io.nop.core.context.action.IServiceActionDecorator;
import io.nop.core.reflect.IFunctionModel;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.biz.IGraphQLBizObject;
import io.nop.graphql.core.fetcher.BeanMethodAction;
import io.nop.graphql.core.fetcher.ServiceActionFetcher;
import io.nop.graphql.core.reflection.GraphQLBizModel;
import io.nop.xlang.xmeta.IObjMeta;

import java.util.function.Function;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class BizObjectBuildHelper {

    public static void addDefaultAction(IGraphQLBizObject bizObj, GraphQLBizModel bizModel,
                                        List<IActionDecoratorCollector> collectors) {
        addDefaultAction(bizObj, bizModel, collectors, null, null);
    }

    /**
     * Java 反射路径（CrudBizModel 的 save/update/batchUpdate/batchModify）同样需要实体 Input
     * 类型：这些动作在 xbiz 生成层不总是可用，实际 schema 常由反射构建的 GraphQLBizModel 提供。
     * objMeta/objMetaResolver 非空时，把 patch 类 Map arg 物化为 {Obj}Input。
     */
    public static void addDefaultAction(IGraphQLBizObject bizObj, GraphQLBizModel bizModel,
                                        List<IActionDecoratorCollector> collectors, IObjMeta objMeta,
                                        Function<String, IObjMeta> objMetaResolver) {
        bizModel.getMutationActions().forEach((name, action) -> {
            mergeBizModel(bizObj, name, action, collectors, objMeta, objMetaResolver);
        });

        bizModel.getQueryActions().forEach((name, action) -> {
            mergeBizModel(bizObj, name, action, collectors, objMeta, objMetaResolver);
        });

        bizModel.getBizActions().forEach((name, action) -> {
            // 如果xbiz文件中已经定义，则忽略java类上的定义
            if (bizObj.isAllowInheritAction(name) && !bizObj.getActions().containsKey(name)) {
                bizObj.addAction(name, buildAction(action, collectors));
            }
        });
    }

    private static void mergeBizModel(IGraphQLBizObject bizObj, String name, GraphQLFieldDefinition action,
                                     List<IActionDecoratorCollector> collectors) {
        mergeBizModel(bizObj, name, action, collectors, null, null);
    }

    private static void mergeBizModel(IGraphQLBizObject bizObj, String name, GraphQLFieldDefinition action,
                                     List<IActionDecoratorCollector> collectors, IObjMeta objMeta,
                                     Function<String, IObjMeta> objMetaResolver) {
        buildFetcher(action, collectors);
        // 如果xbiz文件中已经定义，则忽略java类上的定义
        if (bizObj.isAllowInheritAction(name)) {
            BizModelToGraphQLDefinition.applyEntityInputTypes(action, bizObj.getBizObjName(), objMeta,
                    objMetaResolver, null);
            GraphQLFieldDefinition op = bizObj.getOperations().get(name);
            if (op == null) {
                bizObj.addOperation(name, action);
            } else {
                if (op.getType() == null || op.getType().isVoidType()) {
                    if (action.getType() != null) {
                        op.setType(action.getType().deepClone());
                    }
                }
                if (op.getServiceAction() == null) {
                    op.setServiceAction(action.getServiceAction());
                    op.setFetcher(action.getFetcher());
                }
                if (op.getArguments() == null) {
                    op.setArguments(action.cloneArguments());
                }
                if( op.getArgsNormalizer() == null){
                    op.setArgsNormalizer(action.getArgsNormalizer());
                }
                if(op.getAuth() == null)
                    op.setAuth(action.getAuth());
                if(op.getMakerCheckerMeta() == null)
                    op.setMakerCheckerMeta(action.getMakerCheckerMeta());
                if(op.getMfaRequiredMeta() == null)
                    op.setMfaRequiredMeta(action.getMfaRequiredMeta());
                if(op.getLazy() == null)
                    op.setLazy(action.getLazy());
            }
        }
    }

    private static void buildFetcher(GraphQLFieldDefinition field, List<IActionDecoratorCollector> collectors) {
        IServiceAction action = field.getServiceAction();
        if (action == null)
            return;

        List<IServiceActionDecorator> decorators = buildDecorators(field.getFunctionModel(), collectors);
        action = decorateAction(action, decorators);
        field.setFetcher(new ServiceActionFetcher(action));
    }

    private static IServiceAction buildAction(BeanMethodAction action, List<IActionDecoratorCollector> collectors) {
        if (action == null || collectors == null)
            return action;
        List<IServiceActionDecorator> decorators = buildDecorators(action.getFunctionModel(), collectors);
        return decorateAction(action, decorators);
    }

    private static List<IServiceActionDecorator> buildDecorators(IFunctionModel func, List<IActionDecoratorCollector> collectors) {
        if (collectors == null)
            return Collections.emptyList();

        List<IServiceActionDecorator> decorators = new ArrayList<>();
        for (IActionDecoratorCollector collector : collectors) {
            collector.collectDecorator(func, decorators);
        }
        decorators.sort(OrderedComparator.instance());
        return decorators;
    }

    public static List<IServiceActionDecorator> buildDecorators(BizActionModel func, List<IActionDecoratorCollector> collectors) {
        if (collectors == null)
            return Collections.emptyList();

        List<IServiceActionDecorator> decorators = new ArrayList<>();
        for (IActionDecoratorCollector collector : collectors) {
            collector.collectDecorator(func, decorators);
        }
        decorators.sort(OrderedComparator.instance());
        return decorators;
    }

    private static IServiceAction decorateAction(IServiceAction action, List<IServiceActionDecorator> decorators) {
        for (IServiceActionDecorator decorator : decorators) {
            action = decorator.decorate(action);
        }
        return action;
    }

    public static IServiceAction decorateAction(IServiceAction action, BizActionModel actionModel,
                                                List<IActionDecoratorCollector> collectors) {
        if (action == null || collectors == null)
            return action;

        List<IServiceActionDecorator> decorators = buildDecorators(actionModel, collectors);
        return decorateAction(action, decorators);
    }
}