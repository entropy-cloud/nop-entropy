/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.xlang.xdef.domain;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.api.core.validate.IValidationErrorCollector;
import io.nop.commons.text.CDataText;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.handler.CollectJObjectHandler;
import io.nop.core.type.IGenericType;
import io.nop.core.type.PredefinedGenericTypes;
import io.nop.xlang.api.XLangCompileTool;
import io.nop.xlang.xdef.IStdDomainHandler;
import io.nop.xlang.xdef.XDefConstants;

import static io.nop.xlang.XLangErrors.ARG_PROP_NAME;
import static io.nop.xlang.XLangErrors.ARG_STD_DOMAIN;
import static io.nop.xlang.XLangErrors.ERR_XDEF_STD_DOMAIN_NOT_ALLOW_NODE_CONTENT;
import static io.nop.xlang.XLangErrors.ERR_XDEF_STD_DOMAIN_NOT_SUPPORT_PROP;

public class XJsonListDomainHandler implements IStdDomainHandler {
    @Override
    public String getName() {
        return XDefConstants.STD_DOMAIN_XJSON_LIST;
    }

    @Override
    public IGenericType getGenericType(boolean mandatory, String options) {
        return PredefinedGenericTypes.LIST_ANY_TYPE;
    }

    @Override
    public boolean supportXmlChild() {
        return true;
    }

    @Override
    public Object parseXmlChild(String options, XNode body, XLangCompileTool cp) {
        // 兼容识别：AI 生成时经常将 xjson-list 写成 JSON 数组文本（如 <meta>[1,2,3]</meta>），
        // 与 XJsonDomainHandler 的 JSON 文本兼容行为保持一致；XML 子节点形式不受影响。
        if (!body.hasChild() && body.hasContent()) {
            Object content = body.getContentValue();
            if (content instanceof String || content instanceof CDataText) {
                String text = content.toString().trim();
                if (text.startsWith("[") || text.startsWith("{")) {
                    return JsonTool.parseNonStrict(body.content().getLocation(), text);
                }
            }
            throw new NopException(ERR_XDEF_STD_DOMAIN_NOT_ALLOW_NODE_CONTENT).loc(body.getLocation())
                    .param(ARG_STD_DOMAIN, getName());
        }
        if (!body.hasChild())
            return null;

        CollectJObjectHandler handler = new CollectJObjectHandler();
        for (XNode child : body.getChildren()) {
            child.process(handler);
        }
        return handler.getList();
    }

    @Override
    public boolean isFullXmlNode() {
        return false;
    }

    @Override
    public Object parseProp(String options, SourceLocation loc, String propName, Object text,
                            XLangCompileTool cp) {
        throw new NopException(ERR_XDEF_STD_DOMAIN_NOT_SUPPORT_PROP).loc(loc).param(ARG_STD_DOMAIN, getName())
                .param(ARG_PROP_NAME, propName);
    }

    @Override
    public void validate(SourceLocation loc, String propName, Object value, IValidationErrorCollector collector) {

    }
}