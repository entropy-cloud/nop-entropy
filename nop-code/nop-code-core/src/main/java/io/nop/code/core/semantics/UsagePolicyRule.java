package io.nop.code.core.semantics;

import java.util.List;

/**
 * Plan 45: usagePolicy 规则——使用事实的通道/性质/读档位分类声明
 * （设计 {@code ai-dev/design/nop-code/usage-analysis-design.md} §3.1/§3.4）。
 *
 * <p>本规则族只承载声明与查询；分类的执行（分析器/持久化消费）归 nop-code-lang-java
 * 与 nop-code-service。channel 取值域 FRONTEND|BACKEND，nature 限定取值域
 * TEST|OBSERVABILITY，读档位取值域 REFERENCE|VALUE|DECISION——合法性由
 * {@code CodeSemanticsParser} fail-closed 强制。</p>
 */
public record UsagePolicyRule(String id, List<ChannelRule> channels,
                              List<GeneratedGlob> generatedGlobs,
                              List<StandardAction> standardActions,
                              List<ObservationExclude> observationExcludes,
                              List<ReadDegreeRule> readDegrees) {

    /** fileGlob → channel 映射（文件定性）。 */
    public record ChannelRule(String fileGlob, String channel) {
    }

    /** 生成物路径 glob（文件定性 generated 标记）。 */
    public record GeneratedGlob(String glob) {
    }

    /** 标准动作声明：bizAction 名称模式；matchBases=按基类继承链匹配。 */
    public record StandardAction(String pattern, boolean matchBases) {
    }

    /** 观测/测试限定：fileGlob 或 call 上下文命中 → nature 限定词（不改档位）。 */
    public record ObservationExclude(String role, String fileGlob, String call) {
    }

    /** call 上下文 → 读档位映射。 */
    public record ReadDegreeRule(String call, String degree) {
    }
}
