/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.schema;

/**
 * schema owner 仲裁结果的只读访问面。消费方按类型注入本接口并直接使用已解析结果，
 * 不得重新读取开关自行判定 owner。
 */
public interface ISchemaOwnerResolver {
    SchemaOwner getSchemaOwner();

    SchemaOwnerResolution getSchemaOwnerResolution();
}
