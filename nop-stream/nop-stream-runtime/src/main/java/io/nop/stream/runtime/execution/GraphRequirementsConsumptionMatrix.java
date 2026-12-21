/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.execution;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.ProcessingGuarantee;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphRequirement;
import io.nop.stream.runtime.metrics.RuntimeMetrics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;

/**
 * WI6 声明消费门（graph-ir plan 2591）：GraphIR.requirements 全枚举消费矩阵——
 * 每一个声明值必须有可执行的处置（enforced / satisfied），不在支持面的值
 * typed fail，绝不静默忽略。
 *
 * <p>处置表（唯一权威，测试 {@code TestGraphRequirementsConsumptionMatrix} 逐值钉住）：
 * <ul>
 *   <li>guarantee 三元（STRICT_EXACTLY_ONCE / EFFECTIVELY_ONCE / AT_LEAST_ONCE）：
 *       与实际 {@link ProcessingGuarantee} 强度比对，声明强于实际 typed fail；</li>
 *   <li>DURABLE_CHECKPOINT：要求 checkpointing 已启用；</li>
 *   <li>UNALIGNED_CHECKPOINT：要求 unaligned checkpoint 已启用；</li>
 *   <li>commit sink 三元（TWO_PHASE_COMMIT_SINK / STAGED_ATOMIC_COMMIT_SINK /
 *       OUTBOX_EPOCH_LOG_SINK）：要求存在 CheckpointConfig（2PC 准备/提交前提），
 *       逐协议的 prepare/commit 校验由 2PC sink 自身承担；</li>
 *   <li>STATEFUL_PROCESSING / KEYED_STATE_PROCESSING / DISTRIBUTED_EXECUTION：
 *       结构性满足（derive 产出的 durable state 与 runtime 执行面承担）；</li>
 *   <li>其余（SPLITTABLE_SOURCE / BUNDLE_FINALIZATION / STABLE_INPUT /
 *       TIME_SORTED_INPUT / INCREMENTAL_CHECKPOINT / REMOTE_STATE_SERVICE /
 *       RESCALABLE_STATE / PROTOCOL_LEVEL_METRICS / SAMPLED_DATA_TRACING）：
 *       当前 runtime 无消费面 → typed fail（诚实失败优于静默忽略）。</li>
 * </ul>
 *
 * <p>metrics 语义报告：校验通过后注册 {@code nop.stream.engine.requirements.requested}
 * 与 {@code nop.stream.engine.requirements.satisfied}（jobId 标签）——请求/实际语义
 * 的运维观测面（名表见 owner doc「分层指标标准集」）。
 */
public final class GraphRequirementsConsumptionMatrix {

    private static final Logger LOG = LoggerFactory.getLogger(GraphRequirementsConsumptionMatrix.class);

    /** 当前 runtime 无消费面的 requirement（声明即 typed fail）。 */
    public static final Set<GraphRequirement> UNSUPPORTED = Collections.unmodifiableSet(new HashSet<>(List.of(
            GraphRequirement.SPLITTABLE_SOURCE,
            GraphRequirement.BUNDLE_FINALIZATION,
            GraphRequirement.STABLE_INPUT,
            GraphRequirement.TIME_SORTED_INPUT,
            GraphRequirement.INCREMENTAL_CHECKPOINT,
            GraphRequirement.REMOTE_STATE_SERVICE,
            GraphRequirement.RESCALABLE_STATE,
            GraphRequirement.PROTOCOL_LEVEL_METRICS,
            GraphRequirement.SAMPLED_DATA_TRACING)));

    /** guarantee 三元 → 实际配置强度的可满足判定。 */
    private static boolean guaranteeSatisfied(GraphRequirement declared, ProcessingGuarantee actual) {
        if (actual == null) {
            return false;
        }
        return switch (declared) {
            // declared STRENGTH must be <= actual strength: declaring stronger
            // semantics than the runtime provides would silently lose guarantees
            case STRICT_EXACTLY_ONCE -> actual == ProcessingGuarantee.STRICT_EXACTLY_ONCE;
            case EFFECTIVELY_ONCE -> actual == ProcessingGuarantee.STRICT_EXACTLY_ONCE
                    || actual == ProcessingGuarantee.EFFECTIVELY_ONCE;
            case AT_LEAST_ONCE -> true; // weakest — any configured guarantee satisfies it
            default -> false;
        };
    }

    private static boolean commitSinkFamily(GraphRequirement r) {
        return r == GraphRequirement.TWO_PHASE_COMMIT_SINK
                || r == GraphRequirement.STAGED_ATOMIC_COMMIT_SINK
                || r == GraphRequirement.OUTBOX_EPOCH_LOG_SINK;
    }

    /**
     * 全枚举消费矩阵校验：声明的每个 requirement 逐值判定；不满足/不支持即
     * typed fail（首个失败值点名）。返回 satisfied 值集合（供 metrics 报告）。
     */
    public static Set<GraphRequirement> validate(GraphIR ir, CheckpointConfig config, String jobId) {
        if (ir == null || ir.getRequirements() == null || ir.getRequirements().isEmpty()) {
            return Collections.emptySet();
        }
        Set<GraphRequirement> satisfied = new HashSet<>();
        for (GraphRequirement req : ir.getRequirements()) {
            boolean ok;
            String why = null;
            if (UNSUPPORTED.contains(req)) {
                ok = false;
                why = "declared requirement " + req + " has no runtime consumer — declaring it "
                        + "would be silently inert; remove the declaration or implement its "
                        + "consumption face first";
            } else if (req == GraphRequirement.STRICT_EXACTLY_ONCE
                    || req == GraphRequirement.EFFECTIVELY_ONCE
                    || req == GraphRequirement.AT_LEAST_ONCE) {
                ok = guaranteeSatisfied(req, config == null ? null : config.getProcessingGuarantee());
                if (!ok) {
                    why = "declared requirement " + req + " is stronger than the configured "
                            + "processing guarantee " + (config == null ? "<none>" : config.getProcessingGuarantee());
                }
            } else if (req == GraphRequirement.DURABLE_CHECKPOINT) {
                ok = config != null && config.isCheckpointEnabled();
                if (!ok) {
                    why = "declared requirement DURABLE_CHECKPOINT requires checkpointing to be enabled";
                }
            } else if (req == GraphRequirement.UNALIGNED_CHECKPOINT) {
                ok = config != null && config.isUnalignedCheckpointEnabled();
                if (!ok) {
                    why = "declared requirement UNALIGNED_CHECKPOINT requires unaligned checkpoints "
                            + "to be enabled in the checkpoint config";
                }
            } else if (commitSinkFamily(req)) {
                ok = config != null;
                if (!ok) {
                    why = "declared requirement " + req + " reached the runtime checkpoint path "
                            + "without a CheckpointConfig — commit protocols cannot run without checkpointing";
                }
            } else {
                // STATEFUL_PROCESSING / KEYED_STATE_PROCESSING / DISTRIBUTED_EXECUTION:
                // structurally satisfied by derive()-produced durable state and the
                // runtime execution face
                ok = true;
            }
            if (!ok) {
                throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                        "requirements consumption matrix: " + why + " (job " + jobId + ")");
            }
            satisfied.add(req);
        }
        reportMetrics(jobId, ir.getRequirements().size(), satisfied.size());
        return satisfied;
    }

    private static final String METRIC_REQUESTED = "nop.stream.engine.requirements.requested";
    private static final String METRIC_SATISFIED = "nop.stream.engine.requirements.satisfied";
    private static final String TAG_JOB_ID = "jobId";

    /** jobId -> [requested, satisfied] holders; gauges re-bind on repeated validation. */
    private static final Map<String, RequirementsReport> REPORTS = new ConcurrentHashMap<>();

    /** Per-job holders plus the registered gauge references (needed for removal). */
    private static final class RequirementsReport {
        final AtomicLong requested;
        final AtomicLong satisfied;
        final io.micrometer.core.instrument.Gauge requestedGauge;
        final io.micrometer.core.instrument.Gauge satisfiedGauge;

        RequirementsReport(AtomicLong requested, AtomicLong satisfied,
                           io.micrometer.core.instrument.Gauge requestedGauge,
                           io.micrometer.core.instrument.Gauge satisfiedGauge) {
            this.requested = requested;
            this.satisfied = satisfied;
            this.requestedGauge = requestedGauge;
            this.satisfiedGauge = satisfiedGauge;
        }
    }

    /**
     * metrics 语义报告：请求/实际语义的观测面（engine 层 gauge，jobId 标签）。
     * 注册失败不影响主路径（指标面尽力而为）。
     */
    private static void reportMetrics(String jobId, int requested, int satisfied) {
        try {
            RequirementsReport pair = REPORTS.computeIfAbsent(jobId, id -> {
                AtomicLong req = new AtomicLong(requested);
                AtomicLong sat = new AtomicLong(satisfied);
                io.micrometer.core.instrument.Gauge reqGauge = io.micrometer.core.instrument.Gauge
                        .builder(METRIC_REQUESTED, req, AtomicLong::get)
                        .tag(TAG_JOB_ID, id)
                        .register(RuntimeMetrics.registry());
                io.micrometer.core.instrument.Gauge satGauge = io.micrometer.core.instrument.Gauge
                        .builder(METRIC_SATISFIED, sat, AtomicLong::get)
                        .tag(TAG_JOB_ID, id)
                        .register(RuntimeMetrics.registry());
                return new RequirementsReport(req, sat, reqGauge, satGauge);
            });
            pair.requested.set(requested);
            pair.satisfied.set(satisfied);
        } catch (Exception e) {
            // metrics face is best-effort; never fail the consumption gate on it
            LOG.debug("Failed to report requirements metrics for job {}", jobId, e);
        }
    }

    /**
     * F-nop-stream-runtime-06: removes the per-job metric face (gauge bindings
     * + the holder map entry) when a job reaches its terminal state — the
     * long-running shared process must not accumulate one gauge pair and map
     * entry per submitted jobId. Best-effort: a removal failure is logged and
     * never fails the caller.
     */
    public static void unregister(String jobId) {
        if (jobId == null) {
            return;
        }
        RequirementsReport report = REPORTS.remove(jobId);
        if (report == null) {
            return;
        }
        try {
            RuntimeMetrics.registry().remove(report.requestedGauge);
            RuntimeMetrics.registry().remove(report.satisfiedGauge);
        } catch (Exception e) {
            LOG.debug("Failed to unregister requirements gauges for job {}", jobId, e);
        }
    }

    private GraphRequirementsConsumptionMatrix() {
    }
}
