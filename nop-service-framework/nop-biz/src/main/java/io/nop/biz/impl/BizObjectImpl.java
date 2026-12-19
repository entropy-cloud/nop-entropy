/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.biz.impl;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.FieldSelectionBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.biz.BizConstants;
import io.nop.biz.api.IBizObject;
import io.nop.biz.model.BizModel;
import io.nop.biz.proxy.BizProxyInvocationHandler;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.action.IServiceAction;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.core.reflect.hook.IMethodMissingHook;
import io.nop.fsm.execution.IStateMachine;
import io.nop.graphql.core.ast.GraphQLFieldDefinition;
import io.nop.graphql.core.ast.GraphQLObjectDefinition;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.orm.model.OrmModelConstants;
import io.nop.xlang.xmeta.IObjMeta;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static io.nop.biz.BizErrors.ERR_BIZ_ACTION_ARG_NOT_FIELD_SELECTION;
import static io.nop.biz.BizErrors.ERR_BIZ_ACTION_ARG_NOT_SERVICE_CONTEXT;
import static io.nop.biz.BizErrors.ERR_BIZ_ACTION_NO_SVC_CONTEXT;
import static io.nop.biz.BizErrors.ERR_BIZ_OBJECT_NOT_SUPPORT_ACTION;
import static io.nop.graphql.core.GraphQLErrors.ARG_ACTION_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_BIZ_OBJ_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_EXPECTED_OPERATION_TYPE;
import static io.nop.graphql.core.GraphQLErrors.ARG_OPERATION_NAME;
import static io.nop.graphql.core.GraphQLErrors.ARG_OPERATION_TYPE;
import static io.nop.graphql.core.GraphQLErrors.ERR_GRAPHQL_UNEXPECTED_OPERATION_TYPE;

public class BizObjectImpl implements IBizObject, IMethodMissingHook {
    private SourceLocation location;
    // observability WI9（Plan 2627）：模块标识（build 时派生一次，构建后不可变）
    private String moduleId;
    private final String bizObjName;
    private BizModel bizModel;
    private IObjMeta objMeta;
    private IStateMachine stateMachine;
    private GraphQLObjectDefinition objectDefinition;
    private List<Object> bizModelBeans = Collections.emptyList();

    private Map<String, GraphQLFieldDefinition> operations = Collections.emptyMap();

    private Map<String, IServiceAction> actions = Collections.emptyMap();

    public BizObjectImpl(String bizObjName) {
        this.bizObjName = bizObjName;
    }

    public List<Object> getBizModelBeans() {
        return bizModelBeans;
    }

    @Override
    public Object getExtAttribute(String name) {
        if (bizModel == null)
            return null;
        return bizModel.prop_get(name);
    }

    @Override
    public boolean isAllowInheritAction(String action) {
        if (bizModel == null)
            return true;

        if (bizModel.getDisabledActions() != null) {
            if (bizModel.getDisabledActions().contains(action))
                return false;
        }

        if (bizModel.getInheritActions() != null && !bizModel.getInheritActions().isEmpty()) {
            return bizModel.getInheritActions().contains(action);
        }
        return true;
    }

    @Override
    public String getEntityName() {
        String entityName = null;
        if (getObjMeta() != null)
            entityName = getObjMeta().getEntityName();
        return entityName;
    }

    public void setBizModelBeans(List<Object> bizModelBeans) {
        this.bizModelBeans = bizModelBeans == null ? Collections.emptyList() : new ArrayList<>(bizModelBeans);
    }

    @Override
    public Map<String, GraphQLFieldDefinition> getOperations() {
        return operations;
    }

    @Override
    public Map<String, IServiceAction> getActions() {
        return actions;
    }

    @Override
    public IStateMachine getStateMachine() {
        return stateMachine;
    }

    public void setStateMachine(IStateMachine stateMachine) {
        this.stateMachine = stateMachine;
    }

    public String getModuleId() {
        return moduleId;
    }

    public void setModuleId(String moduleId) {
        this.moduleId = moduleId;
    }

    public SourceLocation getLocation() {
        return location;
    }

    public void setLocation(SourceLocation location) {
        this.location = location;
    }

    @Override
    public BizModel getBizModel() {
        return bizModel;
    }

    public void setBizModel(BizModel bizModel) {
        this.bizModel = bizModel;
    }

    @Override
    public IObjMeta getObjMeta() {
        return objMeta;
    }

    public void setObjMeta(IObjMeta objMeta) {
        this.objMeta = objMeta;
    }

    public void setOperations(Map<String, GraphQLFieldDefinition> operations) {
        this.operations = operations;
    }

    public void setActions(Map<String, IServiceAction> actions) {
        this.actions = actions;
    }

    @Override
    public String getBizObjName() {
        return bizObjName;
    }

    @Override
    public GraphQLObjectDefinition getObjectDefinition() {
        return objectDefinition;
    }

    public void setObjectDefinition(GraphQLObjectDefinition objectDefinition) {
        this.objectDefinition = objectDefinition;
    }

    @Override
    public IServiceAction getAction(String action) {
        GraphQLFieldDefinition operation = operations.get(action);
        if (operation != null)
            return operation.getServiceAction();
        return actions.get(action);
    }

    public IServiceAction requireAction(String actionName) {
        IServiceAction action = getAction(actionName);
        if (action == null)
            throw new NopException(ERR_BIZ_OBJECT_NOT_SUPPORT_ACTION).param(ARG_BIZ_OBJ_NAME, bizObjName)
                    .param(ARG_ACTION_NAME, actionName);
        return action;
    }

    @Override
    public GraphQLOperationType getOperationType(String action) {
        GraphQLFieldDefinition operation = operations.get(action);
        if (operation == null)
            return null;
        return operation.getOperationType();
    }

    @Override
    public GraphQLFieldDefinition getOperationDefinition(GraphQLOperationType opType, String name) {
        // 不对外暴露为GraphQL服务
        if (isServiceNotPublished())
            return null;

        GraphQLFieldDefinition operation = operations.get(name);
        if (operation == null)
            return null;
        if (opType != null && operation.getOperationType() != opType)
            throw new NopException(ERR_GRAPHQL_UNEXPECTED_OPERATION_TYPE)
                    .param(ARG_OPERATION_NAME, getBizObjName() + "__" + name)
                    .param(ARG_OPERATION_TYPE, operation.getOperationType()).param(ARG_EXPECTED_OPERATION_TYPE, opType);
        return operation;
    }

    @Override
    public Collection<GraphQLFieldDefinition> getOperationDefinitions(GraphQLOperationType opType) {
        // 不对外暴露为GraphQL服务
        if (isServiceNotPublished())
            return Collections.emptyList();

        List<GraphQLFieldDefinition> ret = new ArrayList<>();
        for (GraphQLFieldDefinition op : operations.values()) {
            if (opType == null || op.getOperationType() == opType) {
                ret.add(op);
            }
        }
        return ret;
    }

    @Override
    public Map<String, GraphQLFieldDefinition> getOperationDefinitions() {
        // no-service：实体级不发布服务方法（含 gRPC 走的无参入口）。
        // 注意：not-pub 在此无参入口保持既有行为不变。
        if (isNoService())
            return Collections.emptyMap();
        return operations;
    }

    private boolean isServiceNotPublished() {
        return (bizModel != null && bizModel.containsTag(OrmModelConstants.TAG_NOT_PUB)) || isNoService();
    }

    private boolean isNoService() {
        return objMeta != null && objMeta.containsTag(OrmModelConstants.TAG_NO_SERVICE);
    }

    @Override
    public Object method_invoke(String actionName, Object[] args, IEvalScope scope) {
        IServiceAction action = getAction(actionName);
        if (action == null) {
            throw new NopException(ERR_BIZ_OBJECT_NOT_SUPPORT_ACTION).param(ARG_BIZ_OBJ_NAME, bizObjName)
                    .param(ARG_ACTION_NAME, actionName);
        }

        Object request = args[0];
        FieldSelectionBean selection = null;
        IServiceContext context = null;
        if (request instanceof ApiRequest<?>) {
            ApiRequest<?> req = (ApiRequest<?>) request;
            selection = req.getSelection();
            request = req.getData();

            if (args.length > 1) {
                if (!(args[1] instanceof IServiceContext))
                    throw new NopException(ERR_BIZ_ACTION_ARG_NOT_SERVICE_CONTEXT).param(ARG_BIZ_OBJ_NAME, bizObjName)
                            .param(ARG_ACTION_NAME, actionName);
                context = (IServiceContext) args[1];
            }
        } else if (args.length > 1) {
            if (args[1] != null) {
                if (!(args[1] instanceof FieldSelectionBean))
                    throw new NopException(ERR_BIZ_ACTION_ARG_NOT_FIELD_SELECTION).param(ARG_BIZ_OBJ_NAME, bizObjName)
                            .param(ARG_ACTION_NAME, actionName);

                selection = (FieldSelectionBean) args[1];
            }
            if (args.length > 2) {
                if (!(args[2] instanceof IServiceContext))
                    throw new NopException(ERR_BIZ_ACTION_ARG_NOT_SERVICE_CONTEXT).param(ARG_BIZ_OBJ_NAME, bizObjName)
                            .param(ARG_ACTION_NAME, actionName);
                context = (IServiceContext) args[2];
            } else {
                // 两参调用(data, selection)时缺少IServiceContext参数，而非参数过多
                throw new NopException(ERR_BIZ_ACTION_NO_SVC_CONTEXT).param(ARG_BIZ_OBJ_NAME, bizObjName)
                        .param(ARG_ACTION_NAME, actionName);
            }
        } else {
            context = (IServiceContext) scope.getValue(BizConstants.ACTION_ARG_SVC_CONTEXT);
        }
        if (context == null)
            throw new NopException(ERR_BIZ_ACTION_NO_SVC_CONTEXT).param(ARG_BIZ_OBJ_NAME, getBizObjName())
                    .param(ARG_ACTION_NAME, actionName);

        return action.invoke(request, selection, context);
    }

    private Object proxy = null;

    @Override
    public synchronized <T> T asProxy() {
        if (proxy != null) {
            return (T) proxy;
        }
        proxy = BizProxyInvocationHandler.makeProxy(this);
        return (T) proxy;
    }
}
