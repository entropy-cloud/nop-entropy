/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * IR 指纹 v3（graph-ir roadmap WI4；design §3.3）。
 *
 * <p>{@code GraphIRFingerprint = SHA-256(canonicalJson(hashFace))}——hash face 是
 * GraphIR 的**结构投影**，只含 design §3.3 规定的语义结构面：
 * <ul>
 *   <li>拓扑：节点 id + kind + 并行度声明 + 边集（from/to/partitioning/outputTag）；</li>
 *   <li>keying；窗口声明（窗口参数决定状态布局——duration 变化即状态不兼容）；</li>
 *   <li>states schema（name/kind/keySchema/valueSchema，ttl 为运行时调优不入哈希）+
 *       稳定排序的节点状态名引用；</li>
 *   <li>sink/source 的声明式 participant / commitProtocol / consistencyCapability
 *       与按 connector kind 版本化白名单投影的恢复/提交语义参数（连接地址/凭据不入）；</li>
 *   <li>CEP patterns（id/operatorId/output + 规范化 NFA 结构投影）；</li>
 *   <li>join 结构参数 typed spec（windowMs/timeoutMs）；</li>
 *   <li>规范排序的 requirements。</li>
 * </ul>
 * **不参与哈希**：bean 名与 xpl 源码（逻辑变更 ≠ 结构变更——换实现不换结构时状态可续）、
 * 边流控/容量等部署调优参数、lifecycle 回调、连接地址/凭据/网络参数、状态 TTL。
 *
 * <p>摘要算法取 SHA-256（恢复兼容门判据：碰撞后果是静默状态损坏，需全宽抗意外碰撞；
 * MessageDigest 规范保证跨 JVM/版本逐字节稳定）。指纹为不可变数据，构建时算一次。
 *
 * <p>版本：{@code hashFaceVersion} 升位 = 显式不兼容（恢复门 fail-fast，不做静默兼容）。
 */
@DataBean
public class GraphIRFingerprint {

    /**
     * 哈希面结构版本。投影字段集变化时必须升位——与旧指纹显式不兼容。
     * ir-fp-2：WI5 新增节点级 {@code shardable} 声明投影（声明影响部署合法性，
     * 与并行度同级；null = 未声明，不投影）。
     * ir-fp-3（WI4 重开契约）：patterns 规范化投影、join 结构参数 typed spec、
     * 稳定排序状态名引用、requirements、source/sink consistencyCapability 与按 kind
     * 白名单投影的恢复/提交语义参数进入哈希面。与 ir-fp-2 显式不兼容。
     * ir-fp-4（CLASSIFICATION_VERSION=2）：join 键表达式（leftKeyExprs/rightKeyExprs/
     * leftKey/rightKey）入 join 结构白名单——改变匹配语义与缓冲状态 keying。
     */
    public static final String HASH_FACE_VERSION = "ir-fp-4";

    private final String hashFaceVersion;
    private final String digest;
    /** SHA-256(canonicalJson(hashFace)) 的 hex 小写。 */
    private final String hashFaceJson;

    private GraphIRFingerprint(String hashFaceVersion, String digest, String hashFaceJson) {
        this.hashFaceVersion = hashFaceVersion;
        this.digest = digest;
        this.hashFaceJson = hashFaceJson;
    }

    public String getHashFaceVersion() {
        return hashFaceVersion;
    }

    public String getDigest() {
        return digest;
    }

    /** 供 serde/诊断使用的投影原文（canonical JSON）。 */
    public String getHashFaceJson() {
        return hashFaceJson;
    }

    /**
     * 从持久化存储（epoch manifest serde）重建：字段语义与 {@link #of} 产物一致。
     * hashFaceJson 可为 null（存储面只保留摘要的场景）——此时 {@link #diffSummary}
     * 无法给出结构差异，只报告摘要不匹配。
     */
    public static GraphIRFingerprint fromStored(String hashFaceVersion, String digest,
                                                String hashFaceJson) {
        return new GraphIRFingerprint(hashFaceVersion, digest, hashFaceJson);
    }

    public static GraphIRFingerprint of(GraphIR ir) {
        Map<String, Object> face = hashFace(ir);
        String json = io.nop.core.lang.json.JsonTool.serialize(face, false);
        String digest = sha256(json);
        return new GraphIRFingerprint(HASH_FACE_VERSION, digest, json);
    }

    /**
     * 结构投影。集合面按 id 排序防御手工构造的乱序 IR；例外：节点 {@code inputs}
     * 保持边序（union 多输入顺序是语义面）。字段用 TreeMap 键序——canonical
     * 前提下的再排序是幂等的（嵌套结构经 {@link #canonicalize} 递归规范化）。
     */
    public static Map<String, Object> hashFace(GraphIR ir) {
        Map<String, Object> face = new TreeMap<>();
        face.put("hashFaceVersion", HASH_FACE_VERSION);
        face.put("irVersion", ir.getVersion());

        List<Map<String, Object>> operators = new ArrayList<>();
        for (GraphNode n : sorted(ir.getOperators(), GraphNode::getId)) {
            Map<String, Object> o = new TreeMap<>();
            o.put("id", n.getId());
            o.put("kind", n.getKind());
            o.put("parallelism", n.getParallelism());
            o.put("parallelismLocked", n.isParallelismLocked());
            o.put("participant", n.isParticipant());
            if (n.getShardable() != null)
                o.put("shardable", n.getShardable());
            if (n.getKeying() != null) {
                Map<String, Object> k = new TreeMap<>();
                k.put("keyExpr", n.getKeying().getKeyExpr());
                k.put("maxParallelism", n.getKeying().getMaxParallelism());
                o.put("keying", k);
            }
            if (n.getWindow() != null)
                // E3 R2 Major-1：WindowSpec 内嵌 config/watermark map 的嵌套值同样
                // 递归规范化——与 pattern spec 同一失败类（嵌套迭代序 → 摘要漂移）
                o.put("window", canonicalizeViaJson(n.getWindow()));
            if (!n.getStates().isEmpty()) {
                List<String> stateRefs = new ArrayList<>(n.getStates());
                stateRefs.sort(String::compareTo);
                o.put("states", stateRefs);
            }
            if (n.getJoin() != null) {
                Map<String, Object> j = new TreeMap<>();
                j.put("windowMs", n.getJoin().getWindowMs());
                j.put("timeoutMs", n.getJoin().getTimeoutMs());
                o.put("join", j);
            }
            Map<String, Object> structural = structuralParams(n.getKind(), n.getParams());
            if (!structural.isEmpty())
                o.put("structuralParams", structural);
            // inputs 保持边序（union 多输入顺序是语义面）；outputs 无语义序，防御性排序
            o.put("inputs", new ArrayList<>(n.getInputs()));
            List<String> outputs = new ArrayList<>(n.getOutputs());
            outputs.sort(String::compareTo);
            o.put("outputs", outputs);
            operators.add(o);
        }
        face.put("operators", operators);

        List<Map<String, Object>> streams = new ArrayList<>();
        for (GraphStream s : sorted(ir.getStreams(), GraphStream::getId)) {
            Map<String, Object> e = new TreeMap<>();
            e.put("id", s.getId());
            e.put("from", s.getFromOperator());
            e.put("to", s.getToOperator());
            Map<String, Object> p = new TreeMap<>();
            EdgePartitioning part = s.getPartitioning();
            p.put("type", part == null ? "FORWARD" : part.getType());
            p.put("keyExpr", part == null ? null : part.getKeyExpr());
            e.put("partitioning", p);
            if (s.getOutputTag() != null)
                e.put("outputTag", s.getOutputTag());
            streams.add(e);
        }
        face.put("streams", streams);

        List<Map<String, Object>> sinks = new ArrayList<>();
        for (GraphSinkSpec s : sorted(ir.getSinks(), GraphSinkSpec::getId)) {
            Map<String, Object> k = new TreeMap<>();
            k.put("id", s.getId());
            k.put("parallelism", s.getParallelism());
            k.put("participant", s.isParticipant());
            k.put("commitProtocol", s.getCommitProtocol());
            Object capability = s.getParams().get("consistencyCapability");
            if (capability != null)
                k.put("consistencyCapability", capability);
            Map<String, Object> structural = connectorParams(s.getConnector(), s.getParams(), false);
            if (!structural.isEmpty())
                k.put("structuralParams", structural);
            sinks.add(k);
        }
        face.put("sinks", sinks);

        List<Map<String, Object>> sources = new ArrayList<>();
        for (GraphSourceSpec s : sorted(ir.getSources(), GraphSourceSpec::getId)) {
            Map<String, Object> k = new TreeMap<>();
            k.put("id", s.getId());
            k.put("parallelism", s.getParallelism());
            k.put("shardable", s.isShardable());
            Object capability = s.getParams().get("consistencyCapability");
            if (capability != null)
                k.put("consistencyCapability", capability);
            Map<String, Object> structural = connectorParams(s.getConnector(), s.getParams(), true);
            if (!structural.isEmpty())
                k.put("structuralParams", structural);
            sources.add(k);
        }
        face.put("sources", sources);

        List<Map<String, Object>> patterns = new ArrayList<>();
        for (GraphPatternSpec p : sorted(ir.getPatterns(), GraphPatternSpec::getId)) {
            Map<String, Object> k = new TreeMap<>();
            k.put("id", p.getId());
            k.put("operatorId", p.getOperatorId());
            k.put("output", p.getOutput());
            // 规范化递归到嵌套 Map/List（E3 R1 m3：顶层 TreeMap 不约束嵌套层——
            // 嵌套 map 的迭代序差异会产生跨 JVM 不同摘要）
            Map<String, Object> specFace = new TreeMap<>();
            for (Map.Entry<String, Object> se : p.getSpec().entrySet()) {
                // bean（子级 PatternProcessFunction 引用）是逻辑引用面——换实现不换
                // 结构时状态可续（E3 R1 m5：入面即违反「bean 不入哈希」契约）
                if ("bean".equals(se.getKey()))
                    continue;
                specFace.put(se.getKey(), se.getValue());
            }
            k.put("spec", canonicalize(specFace));
            patterns.add(k);
        }
        face.put("patterns", patterns);

        List<String> requirementNames = new ArrayList<>();
        for (GraphRequirement r : ir.getRequirements()) {
            requirementNames.add(r.name());
        }
        requirementNames.sort(String::compareTo);
        face.put("requirements", requirementNames);

        List<Map<String, Object>> stateDecls = new ArrayList<>();
        for (GraphStateDecl s : sorted(ir.getStates(), GraphStateDecl::getName)) {
            Map<String, Object> k = new TreeMap<>();
            k.put("name", s.getName());
            k.put("kind", s.getKind());
            k.put("keySchema", s.getKeySchema());
            k.put("valueSchema", s.getValueSchema());
            stateDecls.add(k);
        }
        face.put("stateDecls", stateDecls);

        return face;
    }

    /**
     * 兼容判定：哈希面版本一致且摘要一致。跨版本 / 摘要不一致 = 显式不兼容
     * （恢复门 fail-fast，给出 {@link #diffSummary} 的结构差异摘要）。
     */
    public boolean isCompatibleWith(GraphIRFingerprint other) {
        if (other == null)
            return false;
        return Objects.equals(hashFaceVersion, other.hashFaceVersion)
                && Objects.equals(digest, other.digest);
    }

    /**
     * 结构差异摘要（恢复拒绝消息携带）：新增/删除/变更的节点与边、状态与
     * 提交协议声明差异。仅对同版本指纹有意义；跨版本直接报告版本不兼容。
     */
    @SuppressWarnings("unchecked")
    public String diffSummary(GraphIRFingerprint other) {
        if (other == null)
            // E3 R2 Minor-2：与 isCompatibleWith 同语义——null 安全
            return "cannot diff against a null fingerprint";
        if (!Objects.equals(hashFaceVersion, other.hashFaceVersion))
            return "hashFaceVersion mismatch: carried=" + hashFaceVersion
                    + " current=" + other.hashFaceVersion + " — explicit migration required";
        if (hashFaceJson == null || other.hashFaceJson == null)
            // E3 R1 m4 / E3 R2 Minor-3：任一侧为摘要-only 指纹（存储面不保留投影
            // 原文）都不做结构 diff——兜底为空 map 会把全部实体误报为 added/removed
            return "digest-only fingerprint side; structural diff unavailable "
                    + "(digests differ)";
        Map<String, Object> a = io.nop.core.lang.json.JsonTool.parse(hashFaceJson) instanceof Map
                ? (Map<String, Object>) io.nop.core.lang.json.JsonTool.parse(hashFaceJson)
                : Map.of();
        Map<String, Object> b = other.hashFaceJson != null
                && io.nop.core.lang.json.JsonTool.parse(other.hashFaceJson) instanceof Map
                ? (Map<String, Object>) io.nop.core.lang.json.JsonTool.parse(other.hashFaceJson)
                : Map.of();

        List<String> diffs = new ArrayList<>();
        diffIds("operator", mapIds(a.get("operators")), mapIds(b.get("operators")), diffs);
        diffIds("stream", mapIds(a.get("streams")), mapIds(b.get("streams")), diffs);
        diffIds("sink", mapIds(a.get("sinks")), mapIds(b.get("sinks")), diffs);
        diffIds("source", mapIds(a.get("sources")), mapIds(b.get("sources")), diffs);
        diffIds("state", mapIds(a.get("stateDecls")), mapIds(b.get("stateDecls")), diffs);
        Map<String, String> singular = Map.of("operators", "operator", "streams", "stream",
                "sinks", "sink", "sources", "source", "stateDecls", "state");
        for (String section : List.of("operators", "streams", "sinks", "sources", "stateDecls")) {
            Object va = a.get(section);
            Object vb = b.get(section);
            if (va instanceof List<?> la && vb instanceof List<?> lb) {
                Map<String, Object> ma = byId(la);
                Map<String, Object> mb = byId(lb);
                for (String id : ma.keySet()) {
                    if (mb.containsKey(id) && !Objects.equals(ma.get(id), mb.get(id)))
                        diffs.add("changed " + singular.get(section) + " " + id);
                }
            }
        }
        return diffs.isEmpty() ? "no structural diff (digests differ by hash-face content)"
                : String.join("; ", diffs);
    }

    /** 嵌套结构的 canonical 化：Map→TreeMap 递归，List 保序递归，其余原样。 */
    private static Object canonicalize(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new TreeMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(e.getKey()), canonicalize(e.getValue()));
            }
            return out;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>(l.size());
            for (Object e : l)
                out.add(canonicalize(e));
            return out;
        }
        return v;
    }

    /**
     * Bean 值（如 WindowSpec）先经 JsonTool 落为普通 Map 再递归规范化——bean 字段
     * 序 / 嵌套 LinkedHashMap 迭代序不得影响摘要（E3 R2 Major-1）。
     */
    private static Object canonicalizeViaJson(Object bean) {
        Object parsed = io.nop.core.lang.json.JsonTool.parse(
                io.nop.core.lang.json.JsonTool.serialize(bean, false));
        return canonicalize(parsed);
    }

    private static Map<String, Object> byId(List<?> list) {
        Map<String, Object> out = new TreeMap<>();
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) {
                Object key = m.get("id") != null ? m.get("id") : m.get("name");
                if (key != null)
                    out.put(String.valueOf(key), m);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Set<String> mapIds(Object section) {
        Set<String> out = new java.util.TreeSet<>();
        if (section instanceof List<?> list)
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    Object key = m.get("id") != null ? m.get("id") : m.get("name");
                    if (key != null)
                        out.add(String.valueOf(key));
                }
            }
        return out;
    }

    private static void diffIds(String kind, Set<String> a, Set<String> b, List<String> diffs) {
        Set<String> added = new java.util.TreeSet<>(b);
        added.removeAll(a);
        Set<String> removed = new java.util.TreeSet<>(a);
        removed.removeAll(b);
        if (!added.isEmpty())
            diffs.add("added " + kind + "(s) " + added);
        if (!removed.isEmpty())
            diffs.add("removed " + kind + "(s) " + removed);
    }

    private static <T> List<T> sorted(List<T> list, java.util.function.Function<T, String> key) {
        List<T> out = new ArrayList<>(list);
        out.sort(java.util.Comparator.comparing(key));
        return out;
    }

    /**
     * 节点 params 的结构参数白名单投影（design §3.3：按 kind 版本化白名单）。
     * 有状态 kind（框架状态族）上的 UNKNOWN 参数 fail-closed——禁止以"当前未投影"
     * 放行恢复；无状态 kind 的未知参数仅排除不入哈希。
     * <p><b>watch-only（E3 R2 Minor-4）</b>：有状态判定按 kind 名子串匹配
     * （window/aggregate/reduce/join/cep/pattern）。未来若引入其它拼写、承载状态
     * 布局的新 kind，必须显式扩入本判定或改为显式 stateful-kind 注册表——依赖
     * 子串兜底的静默排除面不是扩展点。
     * （纯度门禁：本包不能引用 model 包校验器，fail-closed 以
     * {@link IllegalStateException} 表达——类型化包装在调用面的非纯层完成。）
     */
    private static Map<String, Object> structuralParams(String kind, Map<String, Object> params) {
        Map<String, Object> out = new TreeMap<>();
        boolean stateful = params != null
                && (kind != null
                    && (kind.toLowerCase(java.util.Locale.ROOT).contains("window")
                        || kind.toLowerCase(java.util.Locale.ROOT).contains("aggregate")
                        || kind.toLowerCase(java.util.Locale.ROOT).contains("reduce")
                        || kind.toLowerCase(java.util.Locale.ROOT).contains("join")
                        || kind.toLowerCase(java.util.Locale.ROOT).contains("cep")
                        || kind.toLowerCase(java.util.Locale.ROOT).contains("pattern")));
        if (params == null)
            return out;
        for (Map.Entry<String, Object> e : params.entrySet()) {
            var category = StructuralParamClassification.classify(kind, e.getKey(), false, false);
            switch (category) {
                case STRUCTURAL -> out.put(e.getKey(), e.getValue());
                case EXCLUDED -> { /* logical refs / display names / tuning */ }
                case UNKNOWN -> {
                    if (stateful)
                        throw new IllegalStateException(
                                "unclassifiable param '" + e.getKey() + "' on stateful kind '"
                                        + kind + "' — fail-closed (design §3.3): classify it in "
                                        + "StructuralParamClassification or promote it to a typed spec");
                }
            }
        }
        return out;
    }

    /** 连接器 params 的按 kind 白名单投影（恢复位点/提交边界入哈希；连接/凭据排除）。 */
    private static Map<String, Object> connectorParams(String connector, Map<String, Object> params,
                                                       boolean isSource) {
        Map<String, Object> out = new TreeMap<>();
        if (params == null)
            return out;
        for (Map.Entry<String, Object> e : params.entrySet()) {
            String key = e.getKey();
            if ("consistencyCapability".equals(key) || "maxParallelism".equals(key)
                    || "rateLimitRowsPerSecond".equals(key) || "rateLimitBytesPerSecond".equals(key))
                continue; // declared on the fingerprint face directly / runtime tuning
            // DSL <params> children nest under "params" — flatten into the same
            // classification so topic/partition/offset 等 declaration keys are judged.
            if ("params".equals(key) && e.getValue() instanceof Map<?, ?> nested) {
                Map<String, Object> flat = new TreeMap<>();
                for (Map.Entry<?, ?> ne : nested.entrySet()) {
                    flat.put(String.valueOf(ne.getKey()), ne.getValue());
                }
                out.putAll(connectorParams(connector, flat, isSource));
                continue;
            }
            var category = StructuralParamClassification.classify(connector, key, isSource, !isSource);
            switch (category) {
                case STRUCTURAL -> out.put(key, e.getValue());
                case EXCLUDED -> { /* addresses / credentials / network tuning */ }
                case UNKNOWN -> throw new IllegalStateException(
                        "unclassifiable connector param '" + key + "' on connector '"
                                + connector + "' — fail-closed (design §3.3): classify it in "
                                + "StructuralParamClassification (recovery/commit boundary vs "
                                + "connection/deployment)");
            }
        }
        return out;
    }

    private static String sha256(String s) {
        try {
            byte[] dg = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : dg)
                sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GraphIRFingerprint)) return false;
        GraphIRFingerprint that = (GraphIRFingerprint) o;
        return Objects.equals(hashFaceVersion, that.hashFaceVersion)
                && Objects.equals(digest, that.digest);
    }

    @Override
    public int hashCode() {
        return Objects.hash(hashFaceVersion, digest);
    }

    @Override
    public String toString() {
        return "GraphIRFingerprint{version='" + hashFaceVersion + "', digest='" + digest + "'}";
    }
}
