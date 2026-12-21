/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.spring.delta;

import io.nop.api.core.exceptions.ErrorCode;

/**
 * 4.4-C4-004（plan 2562 裁定 G）：模块本地错误码。nop-spring-delta 不改动平台
 * 公共错误码注册面（nop-api-core 为 protected area），故在此以
 * {@link ErrorCode#define} 定义模块级 typed 拒绝错误。
 *
 * <p>F-format-misc-07 勘正：plan 2562 R4-28 的「未初始化即 fail-fast」行为已撤销——
 * 现行守卫为 {@link SpringDeltaVfsDiscovery#ensureInitialized()}（装配期推进到
 * REGISTER_COMPONENT 层，不失败）。本错误码当前无抛出点，保留注册面仅作占位，
 * Javadoc/消息描述以现行语义为准。</p>
 */
public class SpringDeltaErrors {

    /**
     * 当前无抛出点（见类 Javadoc 勘正）：保留错误码注册占位，语义描述与现行
     * {@code SpringDeltaVfsDiscovery.ensureInitialized()} 守卫一致。
     */
    public static final ErrorCode ERR_SPRING_DELTA_CORE_NOT_INITIALIZED = ErrorCode.define(
            "nop.err.spring-delta.core-not-initialized",
            "Nop platform CoreInitialization is not initialized. The Nop Spring integration " +
                    "requires VFS/component discovery to be available when the Spring context " +
                    "refreshes; the integration guard (SpringDeltaVfsDiscovery.ensureInitialized) " +
                    "advances initialization to the REGISTER_COMPONENT level as needed and does " +
                    "not fail fast. This error code is currently unused and reserved.");
}
