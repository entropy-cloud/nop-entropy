/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.autotest.junit;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.autotest.core.NopIbTestEnvResetter;
import io.nop.core.initialize.CoreInitialization;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归：nop-ib worker 在类前调用 resetBefore 时，不得抢先用默认配置初始化
 * {@link JunitBaseTestCase} 管理的类，否则 {@code @NopTestConfig} 注入的配置
 * 会因随后 {@code NopJunitExtension.beforeAll} 的 initialize() 成为 no-op 而失效。
 */
@NopTestConfig(localDb = true)
public class TestNopIbTestEnvResetter extends JunitBaseTestCase {

    @Test
    public void testResetterDefersManagedClassInitializationToExtension() {
        CoreInitialization.destroy();
        assertFalse(CoreInitialization.isInitialized());

        NopIbTestEnvResetter.resetBefore(JunitBaseTestCase.class.getName());

        assertFalse(CoreInitialization.isInitialized(),
                "NopJunitExtension-managed class must initialize after its test config is applied");

        NopIbTestEnvResetter.resetBefore(TestNopJunitExtensionConfigRestore.class.getName());
        assertTrue(CoreInitialization.isInitialized(),
                "plain JUnit class must still get an initialized platform between workers");
    }
}
