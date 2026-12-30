package io.nop.devtools.recorder.export;

import io.nop.core.lang.json.JsonTool;
import io.nop.devtools.recorder.LiveRecordingSession;
import io.nop.devtools.recorder.lineage.RecordedStep;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 从封存会话条目装配 {@link RecordingBundleData}（plan 2598 Phase 4，Phase 5 载荷合并升级）。
 *
 * <p>Phase 1/5 接线后 {@code graphql-result} / {@code rpc-result} 条目携带
 * {@code requestQuery} / {@code requestVariables} / {@code responseBody} 载荷：
 * 装配器将其合并进对应步骤（无入口帧时以完成语条目自建步骤），并解析响应体为
 * 步骤 response（血缘提取定位器与回放期望模板的输入）。
 *
 * <p>诚实边界：对仍缺失载荷的步骤如实登记 captureGap（{@code request-body-not-captured} /
 * {@code after-image-missing}），不伪造步骤内容。
 */
public class RecordingBundleAssembler {

    /** 平台序列游标实体（nop_sys_sequence）：取号推进为再生性状态，排除出期望/夹具层。 */
    public static final String PLATFORM_SEQUENCE_ENTITY = "io.nop.sys.dao.entity.NopSysSequence";

    public RecordingBundleData assemble(LiveRecordingSession session, Map<String, Object> options) {
        List<Map<String, Object>> entries = session.entriesSnapshot();

        List<RecordedStep> steps = new ArrayList<>();
        Map<Long, RecordedStep> bySeq = new TreeMap<>();
        List<Map<String, Object>> captureGaps = new ArrayList<>();
        Map<String, List<Map<String, Object>>> readSetRows = new LinkedHashMap<>();
        java.util.Set<String> seenReadRows = new java.util.HashSet<>();
        // 会话内新建行的 rowKey：这些行在录制起点不存在，无 Pre-State 可保留——
        // 即使其后在本会话中被读取/更新，也不得进入夹具 readSet（否则回放期步骤
        // 重建该行时撞预置主键）
        java.util.Set<String> createdRowKeys = new java.util.HashSet<>();
        for (Map<String, Object> entry : entries) {
            if ("orm-change".equals(entry.get("kind")) && "insert".equals(entry.get("op")))
                createdRowKeys.add(entry.get("entity") + "#" + entry.get("rowKey"));
        }
        List<Map<String, Object>> sqlTrace = new ArrayList<>();

        int index = 0;
        for (Map<String, Object> entry : entries) {
            String kind = String.valueOf(entry.get("kind"));
            switch (kind) {
                case "http-request-body": {
                    // R2.3（plan 2717）：finish() 阶段捕获的请求体（独立条目，startServerSeq
                    // 关联入口步）——归并进对应步骤的 request.body；无匹配步骤时登记 gap。
                    long startSeq = toLong(entry.get("startServerSeq"));
                    RecordedStep target = null;
                    for (RecordedStep step : steps)
                        if (toLong(step.serverSeq()) == startSeq)
                            target = step;
                    if (target == null) {
                        Map<String, Object> gap = new LinkedHashMap<>();
                        gap.put("kind", "http-raw-body-orphan");
                        gap.put("severity", "warn");
                        gap.put("detail", Map.of("startServerSeq", startSeq));
                        captureGaps.add(gap);
                    } else if (!target.request().containsKey("body")) {
                        target.request().put("body", entry.get("requestBody"));
                        if (entry.get("requestBodyCaptureGap") != null)
                            target.request().put("bodyCaptureGap", entry.get("requestBodyCaptureGap"));
                        // R2.3（plan 2717）：/r/ REST 步骤载荷走 HTTP body（REST 层把它作为引擎
                        // 变量 data 传入）；回放端 executeGraphqlOrRest 只读 query/variables，
                        // 故把 body.data 映射为 variables.data（录制 query 文本不含内联参数）
                        if ("rest".equals(target.protocol()) && entry.get("requestBody") instanceof Map<?, ?> restBody
                                && restBody.containsKey("data") && !target.request().containsKey("variables"))
                            target.request().put("variables", new LinkedHashMap<>(Map.of("data", restBody.get("data"))));
                    }
                    break;
                }
                case "http-request-start": {
                    long serverSeq = toLong(entry.get("serverSeq"));
                    String path = String.valueOf(entry.get("path"));
                    // R2.2（plan 2716）：浏览器录制头 nop-client-seq 优先（缺失回退 serverSeq）
                    long clientSeq = entry.get("clientSeq") != null ? toLong(entry.get("clientSeq")) : serverSeq;
                    RecordedStep step = new RecordedStep(index++, String.valueOf(entry.get("serverSeq")),
                            classifyProtocol(path), path, clientSeq, serverSeq);
                    if (entry.get("txnId") != null)
                        step.setTxnId(String.valueOf(entry.get("txnId")));
                    Map<String, Object> request = new LinkedHashMap<>();
                    request.put("path", path);
                    request.put("method", entry.get("method"));
                    request.put("headers", entry.get("headers"));
                    // FT2.2（plan 2604）：http-raw 步骤合并捕获的请求体（脱敏后文本/JSON）
                    Object rawBody = entry.get("requestBody");
                    if (rawBody != null)
                        request.put("body", rawBody);
                    // FT2.3（plan 2604）：/px/{serviceName}/{opName} 路径解析出分派目标
                    if ("rpc-proxy".equals(step.protocol())) {
                        String[] segments = path.split("/");
                        if (segments.length >= 4) {
                            request.put("serviceName", segments[2]);
                            request.put("serviceMethod", segments[3]);
                        }
                    }
                    step.setRequest(request);
                    bySeq.put(serverSeq, step);
                    steps.add(step);
                    break;
                }
                case "orm-change": {
                    // 平台序列游标表（nop_sys_sequence）的取号推进是再生性状态而非业务期望：
                    // 回放期由 SequenceManager 推进游标，不进入 committedWrites/expected/fixture
                    if (PLATFORM_SEQUENCE_ENTITY.equals(String.valueOf(entry.get("entity"))))
                        break;
                    Map<String, Object> before = (Map<String, Object>) entry.get("beforeImage");
                    String entity = String.valueOf(entry.get("entity"));
                    String op = String.valueOf(entry.get("op"));
                    Map<String, Object> write = new LinkedHashMap<>();
                    write.put("entity", entity);
                    write.put("rowKey", entry.get("rowKey"));
                    write.put("op", op);
                    write.put("beforeData", before);
                    Object after = entry.get("afterImage");
                    if (!(after instanceof Map)) {
                        Map<String, Object> gap = new LinkedHashMap<>();
                        gap.put("kind", "after-image-missing");
                        gap.put("severity", "warn");
                        gap.put("detail", entity + "#" + entry.get("rowKey") + " op=" + op);
                        captureGaps.add(gap);
                        write.put("afterData", null);
                    } else {
                        write.put("afterData", after);
                    }
                    if (!steps.isEmpty()) {
                        RecordedStep step = steps.get(steps.size() - 1);
                        // 变更归属最后可见步骤（事务提交晚于请求返回时按最近因果前置归属）
                        if ("insert".equals(op) || "update".equals(op) || "delete".equals(op))
                            step.committedWrites().add(write);
                    }
                    if (before != null && !"insert".equals(op)
                            && !createdRowKeys.contains(entity + "#" + entry.get("rowKey"))) {
                        readSetRows.computeIfAbsent(entity, k -> new ArrayList<>())
                                .add(new LinkedHashMap<>(before));
                    }
                    // FT3.4（plan 2605）：partial-before-image 封存期告警——会话内已修改行
                    // 的 Before-Image 相对 After-Image 缺列（懒加载/延迟加载列未随首触装载）
                    // 时，夹具层无法安全复原该行，登记 captureGap（如实边界，不伪造补全）
                    if (before != null && after instanceof Map<?, ?> afterMap) {
                        java.util.Set<String> beforeKeys = new java.util.HashSet<>();
                        for (Object k : before.keySet())
                            beforeKeys.add(String.valueOf(k));
                        for (Object keyObj : afterMap.keySet()) {
                            String key = String.valueOf(keyObj);
                            if (!beforeKeys.contains(key)) {
                                Map<String, Object> gap = new LinkedHashMap<>();
                                gap.put("kind", "partial-before-image");
                                gap.put("severity", "warn");
                                gap.put("entity", entity);
                                gap.put("rowKey", entry.get("rowKey"));
                                gap.put("missingColumn", key);
                                captureGaps.add(gap);
                            }
                        }
                    }
                    break;
                }
                case "var": {
                    Map<String, Object> var = new LinkedHashMap<>();
                    var.put("name", entry.get("name"));
                    var.put("propName", entry.get("propName"));
                    var.put("value", entry.get("value"));
                    if (!steps.isEmpty())
                        steps.get(steps.size() - 1).explicitVars().add(var);
                    break;
                }
                case "orm-read": {
                    // 只读行的 Before-Image 进入 readSet（按行去重，夹具层幂等）
                    Object before = entry.get("beforeImage");
                    if (before instanceof Map) {
                        String entity = String.valueOf(entry.get("entity"));
                        String rowKey = String.valueOf(entry.get("rowKey"));
                        if (!createdRowKeys.contains(entity + "#" + rowKey)
                                && seenReadRows.add(entity + "#" + rowKey))
                            readSetRows.computeIfAbsent(entity, k -> new ArrayList<>())
                                    .add(new LinkedHashMap<>((Map<String, Object>) before));
                    }
                    break;
                }
                case "sql-trace": {
                    sqlTrace.add(new LinkedHashMap<>(entry));
                    break;
                }
                case "graphql-result":
                case "rpc-result": {
                    attachResultPayload(entry, steps, index, captureGaps, bySeq);
                    // 完成语条目可能自建新步骤
                    index = steps.size();
                    break;
                }
                default:
                    break;
            }
        }

        // 诚实登记：全部步骤均无请求体载荷时才阻断 H2 回放（Phase 1 载荷捕获接线后不再恒真）
        boolean anyPayload = steps.stream().anyMatch(s -> s.request().containsKey("query")
                || s.request().containsKey("data"));
        if (!steps.isEmpty() && !anyPayload) {
            Map<String, Object> bodyGap = new LinkedHashMap<>();
            bodyGap.put("kind", "request-body-not-captured");
            bodyGap.put("severity", "blocking-for-h2");
            bodyGap.put("detail", "no completion entry carried request payload for any step");
            captureGaps.add(0, bodyGap);
        }

        markRolledBackSteps(entries, steps);

        String label = options == null ? null : String.valueOf(options.get("label"));
        RecordingBundleData data = new RecordingBundleData(session.recordingSessionId(),
                label == null || "null".equals(label) ? session.recordingSessionId() : label);
        data.setSteps(steps);
        // FT4.3（plan 2606）：前端实时上行条目并入 bundle（frontend 层，不进 backend 净效果）
        List<Map<String, Object>> clientEntries = new ArrayList<>();
        for (Map<String, Object> entry : entries) {
            if ("frontend".equals(entry.get("source")))
                clientEntries.add(new LinkedHashMap<>(entry));
        }
        data.setClientEntries(clientEntries);
        data.setReadSetRows(readSetRows);
        data.setCaptureGaps(captureGaps);
        data.setSqlTrace(sqlTrace);
        data.setMetadata(session.metadata());
        return data;
    }

    /**
     * FT3.1（plan 2605）：事务边界分组——graphql/rpc 完成语条目携带写时绑定的 txnId
     * （{@code RecordingOrmCollector.ATTR_LAST_TXN_ID}），与 orm-change-discarded 的
     * txnId 精确匹配后标记该步骤所属事务已回滚；回放端跳过此类步骤（回滚写入不属于
     * 确定性净效果路径）。
     */
    static void markRolledBackSteps(List<Map<String, Object>> entries, List<RecordedStep> steps) {
        java.util.Set<String> discardedTxnIds = new java.util.HashSet<>();
        for (Map<String, Object> entry : entries) {
            if ("orm-change-discarded".equals(entry.get("kind"))
                    && entry.get("txnId") != null)
                discardedTxnIds.add(String.valueOf(entry.get("txnId")));
        }
        if (discardedTxnIds.isEmpty())
            return;
        for (RecordedStep step : steps) {
            Object stepTxnId = step.txnId();
            if (stepTxnId != null && discardedTxnIds.contains(String.valueOf(stepTxnId)))
                step.request().put("txnRolledBack", true);
        }
    }

    String classifyProtocol(String path) {
        if (path == null)
            return "http-raw";
        if (path.startsWith("/px/"))
            return "rpc-proxy";
        if (path.startsWith("/r/") || path.startsWith("/p/"))
            return "rest";
        if (path.startsWith("/g/") || path.startsWith("/graphql"))
            return "graphql";
        return "http-raw";
    }

    /**
     * Phase 5 载荷合并：把 graphql-result / rpc-result 条目的 requestQuery /
     * requestVariables / responseBody 合并进最近一步（该步尚无请求体载荷时）；
     * 无任何入口帧（如进程内直驱场景）时以完成语条目自建步骤。
     * 响应体 JSON 解析为步骤 response；解析失败如实登记 captureGap，不伪造。
     */
    @SuppressWarnings("unchecked")
    private static final String[] VOLATILE_KEYS = {"createTime", "updateTime", "createdBy", "updateBy", "updatedBy", "updatedTime", "version", "delVersion"};

    /** 递归剥离易变审计键（一层 map + data 子对象）。 */
    private void stripVolatileKeys(Map<String, Object> node) {
        for (String key : VOLATILE_KEYS)
            node.remove(key);
        for (Object value : node.values())
            if (value instanceof Map<?, ?> child && !child.isEmpty())
                stripVolatileKeys(castMap(child));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> child) {
        return (Map<String, Object>) child;
    }

    private void attachResultPayload(Map<String, Object> entry, List<RecordedStep> steps,
                                     int index, List<Map<String, Object>> captureGaps,
                                     Map<Long, RecordedStep> bySeq) {
        String kind = String.valueOf(entry.get("kind"));
        long serverSeq = toLong(entry.get("serverSeq"));
        boolean rpc = "rpc-result".equals(kind);

        // R3.2（plan 2720）：并发请求下"取最近一步"会把载荷并到错误步骤（如 getDict 的
        // query/response 并到尚无载荷的 findPage 步）——优先按 serverSeq 精确关联
        RecordedStep step = bySeq.get(serverSeq);
        if (step == null) {
            // 无精确 seq 关联时仅当最近一步与本条目路径一致才合并（防止并发下载荷
            // 并到别的操作步骤——如 getDict 载荷并到 findPage 步）
            RecordedStep last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
            Object epath = entry.get("path");
            if (last != null && epath != null) {
                Object lpath = last.request() == null ? null : last.request().get("path");
                if (epath.equals(lpath))
                    step = last;
            } else if (last != null && epath == null) {
                step = last;
            }
        }
        boolean stepHasPayload = step != null
                && (step.request().containsKey("query") || step.request().containsKey("data"));
        if (step == null || stepHasPayload) {
            String protocol = rpc ? "rpc-proxy" : "graphql";
            // R2.2（plan 2716）：条目携带 clientSeq（前端 kind=session 上行）时优先
            long clientSeq = entry.get("clientSeq") != null ? toLong(entry.get("clientSeq")) : serverSeq;
            step = new RecordedStep(index, String.valueOf(serverSeq), protocol,
                    rpc ? "rpc-proxy" : "graphql", clientSeq, serverSeq);
            if (entry.get("txnId") != null)
                step.setTxnId(String.valueOf(entry.get("txnId")));
            Map<String, Object> request = new LinkedHashMap<>();
            Object path = entry.get("path");
            if (path != null)
                request.put("path", path);
            step.setRequest(request);
            steps.add(step);
        }

        if (step.txnId() == null && entry.get("txnId") != null)
            step.setTxnId(String.valueOf(entry.get("txnId")));

        Object query = entry.get("requestQuery");
        if (query != null && !String.valueOf(query).isEmpty())
            step.request().put("query", query);
        Object variables = entry.get("requestVariables");
        if (variables instanceof Map<?, ?> vars && !vars.isEmpty())
            step.request().put("variables", new LinkedHashMap<>((Map<String, Object>) vars));

        // FT2.1（plan 2604）：rpc 代理请求体合并（requestBody → request.data），
        // 使 rpc-proxy 步骤在回放端经 IRpcServiceInvoker 分派可达
        Object requestBody = entry.get("requestBody");
        if (requestBody instanceof Map<?, ?> bodyMap && !bodyMap.isEmpty())
            step.request().put("data", new LinkedHashMap<>((Map<String, Object>) bodyMap));
        else if (requestBody instanceof String bodyText && !bodyText.isEmpty())
            step.request().put("data", bodyText);

        Object body = entry.get("responseBody");
        if (body != null && !String.valueOf(body).isEmpty()) {
            try {
                Object parsed = JsonTool.parseNonStrict(String.valueOf(body));
                if (parsed instanceof Map) {
                    Map<String, Object> responseMap = new LinkedHashMap<>((Map<String, Object>) parsed);
                    // FT2.3（plan 2604）：rpc-proxy 回放面不含 headers（executeRpcProxy 产出
                    // status/code/data）——模板保留 headers 会导致必然不匹配
                    if ("rpc-proxy".equals(step.protocol()))
                        responseMap.remove("headers");
                    // R2.3（plan 2717）：rest 步骤经 executeGraphqlOrRest 回放（产出 {data,errors}），
                    // 录制侧 REST 信封键（headers/status/code/msg/bizFatal）在模板中必致
                    // field-not-exists——与 rpc-proxy 同理剥离信封键，保留 data
                    if ("rest".equals(step.protocol()))
                        for (String envelopeKey : new String[]{"headers", "status", "code", "msg", "message", "bizFatal"})
                            responseMap.remove(envelopeKey);
                    // R2.3（plan 2717）：易变审计字段（服务端生成、回放期不确定）不入模板，
                    // 否则 subset 匹配恒失败（createdBy/createTime/version 等）
                    stripVolatileKeys(responseMap);
                    step.setResponse(responseMap);
                }
            } catch (Exception e) {
                Map<String, Object> gap = new LinkedHashMap<>();
                gap.put("kind", "response-body-parse-failed");
                gap.put("severity", "warn");
                gap.put("serverSeq", serverSeq);
                captureGaps.add(gap);
            }
        }
        if (step.request().isEmpty() || (!step.request().containsKey("query")
                && !step.request().containsKey("data"))) {
            Map<String, Object> gap = new LinkedHashMap<>();
            gap.put("kind", "request-body-not-captured");
            gap.put("severity", "blocking-for-h2");
            gap.put("requestId", step.requestId());
            captureGaps.add(gap);
        }
    }

    private long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
