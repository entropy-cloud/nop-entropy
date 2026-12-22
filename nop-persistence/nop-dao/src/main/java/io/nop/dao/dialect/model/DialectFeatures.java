/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dao.dialect.model;

import io.nop.dao.dialect.model._gen._DialectFeatures;

/**
 * {@code dialect.xdef} 中 {@code <features>} 的具体模型类（xdef 绑定所需的具体子类）。
 *
 * <p>全部属性声明由官方生成器产出于 {@link _DialectFeatures}
 * （{@code nop-dao/precompile/gen-dao-xdsl.xgen} + {@code CodeGenTask}）。
 * 本类不得再手写与生成物同名的字段或访问器：同名双声明会让 xdef 反射绑定与模型合并
 * 落到不同字段上，形成静默分叉。新增方言能力位一律先改 {@code dialect.xdef}，
 * 再重新生成。
 */
public class DialectFeatures extends _DialectFeatures {
}
