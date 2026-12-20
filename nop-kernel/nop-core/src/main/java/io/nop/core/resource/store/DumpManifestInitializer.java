/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.core.resource.store;

import io.nop.core.initialize.ICoreInitializer;
import io.nop.core.resource.IVirtualFileSystem;
import io.nop.core.resource.VirtualFileSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.nop.core.CoreConstants.INITIALIZER_PRIORITY_POST_PROCESS;

/**
 * 在应用启动序列末端生成 {@code _dump} 清单（owner design：
 * {@code ai-dev/design/nop-debug/dump-manifest-design.md}）。
 * <p>
 * 真实运行时调用方是 {@code CoreInitialization}：它排在 IoC 容器启动与后处理之后执行，因此启动期产生的
 * dump（包括不受 {@code nop.debug} 门控的 GraphQL schema dump）已经落盘。
 * <p>
 * 失败隔离：清单是诊断辅助，不是启动依赖；任何异常只记 WARN，不阻断启动。
 */
public class DumpManifestInitializer implements ICoreInitializer {
    static final Logger LOG = LoggerFactory.getLogger(DumpManifestInitializer.class);

    @Override
    public int order() {
        return INITIALIZER_PRIORITY_POST_PROCESS;
    }

    @Override
    public void initialize() {
        if (!VirtualFileSystem.isInitialized()) {
            LOG.debug("nop.dump-manifest.skip-no-vfs");
            return;
        }

        try {
            initialize(VirtualFileSystem.instance());
        } catch (Exception e) {
            LOG.warn("nop.dump-manifest.initialize-fail", e);
        }
    }

    void initialize(IVirtualFileSystem vfs) {
        DumpManifestGenerator.generate(vfs);
    }
}
