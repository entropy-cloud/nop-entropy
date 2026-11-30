/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.api.core.annotations.data.DataBean;

import io.nop.stream.core.common.functions.sink.SinkConsistencyCapability;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceConsistencyCapability;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.transformation.SinkTransformation;
import io.nop.stream.core.transformation.SourceTransformation;
import io.nop.stream.core.transformation.Transformation;

/**
 * DataStream API 的 DSL 声明模型（source/transform/sink transformation 树）。
 * 同名类消歧（RF-4 裁定，保留两份不合并）：本类是 core 侧 Java DSL 的声明模型；
 * {@code io.nop.stream.flow.model.StreamModel} 是 flow 模块 XDSL 生成的
 * ORM/codegen 模型（{@code _gen} 基类）——两层契约不同，rename 会破坏各自
 * 的序列化/codegen 锚点，以 javadoc 澄清边界。
 */
@DataBean
public class StreamModel implements Serializable {

    private static final long serialVersionUID = 1L;

    private final StreamComponents components;
    private final Map<String, Transformation<?>> transformations;

    public StreamModel(StreamComponents components, Map<String, Transformation<?>> transformations) {
        this.components = components != null ? components : new StreamComponents();
        this.transformations = transformations != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(transformations))
                : Collections.emptyMap();
    }

    public StreamModel() {
        this(new StreamComponents(), new LinkedHashMap<>());
    }

    public StreamComponents getComponents() {
        return components;
    }

    public Map<String, Transformation<?>> getTransformations() {
        return transformations;
    }

    public Set<StreamRequirement> getRequirements() {
        return new LinkedHashSet<>(components.getRequirements());
    }

    public StreamModelFingerprint computeFingerprint() {
        StreamModelFingerprint.Builder builder = StreamModelFingerprint.builder();

        for (Map.Entry<String, Transformation<?>> entry : transformations.entrySet()) {
            // Stable per-component hash: the transformation's identity-agnostic
            // structure (class, name, parallelism). The legacy valueStr used
            // Object.toString() (class@identityHashCode), which differs for
            // every instance — an identically regenerated job would never match
            // its stored fingerprint. These hashes are informational (the
            // compatibility check uses dagTopologyHash/requirements/
            // participants), but must be stable across rebuilds.
            Transformation<?> t = entry.getValue();
            String valueStr = t != null
                    ? t.getClass().getSimpleName() + "|" + t.getName() + "|" + t.getParallelism() + "|" + t.getOutputType()
                    : "null";
            String transformHash = StreamModelFingerprint.computeSHA256(
                    entry.getKey() + ":" + valueStr);
            builder.addComponentHash(entry.getKey(), transformHash);
        }

        List<String> sortedKeys = new ArrayList<>(transformations.keySet());
        Collections.sort(sortedKeys);
        builder.dagTopologyHash(StreamModelFingerprint.computeSHA256(String.join(",", sortedKeys)));

        List<String> reqNames = new ArrayList<>();
        for (StreamRequirement req : components.getRequirements()) {
            reqNames.add(req.name());
        }
        Collections.sort(reqNames);
        builder.requirementsHash(StreamModelFingerprint.computeSHA256(String.join(",", reqNames)));

        List<String> participantIds = new ArrayList<>(components.getCheckpointParticipants());
        Collections.sort(participantIds);
        builder.checkpointParticipantsHash(StreamModelFingerprint.computeSHA256(String.join(",", participantIds)));

        return builder.build();
    }

    /**
     * Collects consistency capabilities from all source connectors in this pipeline.
     *
     * @return list of source consistency capabilities
     */
    public List<SourceConsistencyCapability> getSourceCapabilities() {
        List<SourceConsistencyCapability> caps = new ArrayList<>();
        for (Transformation<?> t : transformations.values()) {
            if (t instanceof SourceTransformation) {
                SourceFunction<?> fn = ((SourceTransformation<?>) t).getSourceFunction();
                if (fn != null) {
                    caps.add(fn.getSourceConsistency());
                }
            }
        }
        return caps;
    }

    /**
     * Collects consistency capabilities from all sink connectors in this pipeline.
     *
     * @return list of sink consistency capabilities
     */
    public List<SinkConsistencyCapability> getSinkCapabilities() {
        List<SinkConsistencyCapability> caps = new ArrayList<>();
        for (Transformation<?> t : transformations.values()) {
            if (t instanceof SinkTransformation) {
                SinkFunction<?> fn = ((SinkTransformation<?>) t).getSinkFunction();
                if (fn != null) {
                    caps.add(fn.getSinkConsistency());
                }
            }
        }
        return caps;
    }

    @Override
    public String toString() {
        return "StreamModel{" +
                "transformations=" + transformations.size() +
                ", components=" + components +
                '}';
    }
}
