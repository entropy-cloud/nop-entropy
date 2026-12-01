/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.stream.runtime.multijvm;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * multi-JVM gated 测试的显式启用门（graph-ir roadmap WI6/Phase 6 硬门：gated 场景
 * 必须实际执行并留证，不得静默跳过）。满足任一即启用：
 * <ol>
 *   <li>{@code -Dnop.stream.test.multi-jvm.enabled=true}（原有 maintainer 入口）；</li>
 *   <li>module 根下存在显式 marker 文件 {@code MULTI_JVM_GATE}（nop-ib 常驻构建服务
 *       不透传 -D 系统属性与环境变量——marker 是唯一能穿过构建服务的显式开关；
 *       测试进程 cwd = module basedir）。生成器/运行结束后 marker 保留与否由
 *       维护者决定：留在仓内会被 git status 显式暴露，天然防误提交。</li>
 * </ol>
 * 默认（无任何开关）= 跳过。这是显式 opt-in 门，不是静默降级。
 */
public class MultiJvmGate implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (Boolean.getBoolean("nop.stream.test.multi-jvm.enabled")) {
            return ConditionEvaluationResult.enabled("system property gate set");
        }
        if (Files.exists(Path.of("MULTI_JVM_GATE"))) {
            return ConditionEvaluationResult.enabled("marker file MULTI_JVM_GATE present");
        }
        return ConditionEvaluationResult.disabled(
                "multi-JVM gated tests are an explicit maintainer action "
                        + "(-Dnop.stream.test.multi-jvm.enabled=true or MULTI_JVM_GATE marker)");
    }
}
