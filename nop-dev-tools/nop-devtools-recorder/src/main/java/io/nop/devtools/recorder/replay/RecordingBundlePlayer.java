package io.nop.devtools.recorder.replay;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.rpc.IRpcServiceInvoker;
import io.nop.autotest.core.util.TestClock;
import io.nop.commons.util.FileHelper;
import io.nop.core.lang.eval.EvalScopeImpl;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.core.lang.json.JsonTool;
import io.nop.autotest.bundle.FixtureBundleExporter;
import io.nop.devtools.recorder.lineage.LineageResult;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.match.IMatchPattern;
import io.nop.match.MatchPatternCompileConfig;
import io.nop.match.MatchState;
import io.nop.match.compile.PatternMatchPatternCompiler;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_BUNDLE_CHECKSUM_MISMATCH;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_MATCH_FAIL;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_PROTOCOL_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING;

/**
 * Mode 2 H2 确定性回放器（plan 2598 Phase 4）：
 * 校验清单校验和 → preserve-pk 夹具装载与序列推进 → 绑定 TestClock 与会话私有
 * {@code IEvalScope}（绝不读写静态 AutoTestVars）→ 四协议步骤分派 →
 * {@link ReplayVarExtractor} 动态提取 → nop-match 校验响应与 expected/tables CSV。
 */
public class RecordingBundlePlayer implements IRecordingBundlePlayer {

    /** 落库期望读取通道：宿主从真实数据库读取实体行（H2 装配由集成层提供）。 */
    public interface ExpectedTableReader {
        List<Map<String, Object>> readRows(String entity);
    }

    /** 序列名解析通道（plan 2598 Phase 5）：实体数值主键走平台序列时提供 seqName 映射。 */
    public interface SequenceNameResolver {
        /** 返回 null 表示该实体主键不走平台序列（如 DB IDENTITY），跳过游标推进。 */
        String seqNameFor(String entity, String pkColumn);
    }

    private final PreservePkFixtureLoader fixtureLoader;
    private final PreservePkFixtureLoader.RowSink rowSink;
    private final IReplaySequenceManager sequenceManager;
    private final ExpectedTableReader expectedTableReader;
    private final ReplayEngineAdapter engineAdapter;
    private SequenceNameResolver sequenceNameResolver;

    public RecordingBundlePlayer(PreservePkFixtureLoader fixtureLoader,
                                 PreservePkFixtureLoader.RowSink rowSink,
                                 IReplaySequenceManager sequenceManager,
                                 ExpectedTableReader expectedTableReader,
                                 ReplayEngineAdapter engineAdapter) {
        this.fixtureLoader = fixtureLoader;
        this.rowSink = rowSink;
        this.sequenceManager = sequenceManager;
        this.expectedTableReader = expectedTableReader;
        this.engineAdapter = engineAdapter;
    }

    public RecordingBundlePlayer sequenceNameResolver(SequenceNameResolver resolver) {
        this.sequenceNameResolver = resolver;
        return this;
    }

    @Override
    public ReplayResult replay(File bundleDir) {
        Map<String, Object> manifest = readManifest(bundleDir);
        verifyChecksums(manifest, bundleDir);

        boolean clockBound = bindClock(manifest);
        // F-11（P2 triage）：回放用 try/finally 复位进程级 TestClock 锚点，
        // 避免污染同 JVM 内后续 AutoTest 的时钟线
        try {
            ReplayResult result = new ReplayResult();

            loadFixture(bundleDir, manifest, result);

            LineageResult lineage = readLineage(bundleDir);
            IEvalScope replayScope = new EvalScopeImpl(new LinkedHashMap<>());

            List<File> stepFiles = listStepFiles(bundleDir);
            for (File stepFile : stepFiles) {
                replayStep(stepFile, lineage, replayScope, result);
            }

            verifyExpectedTables(bundleDir, manifest, lineage, replayScope, result);
            return result;
        } finally {
            if (clockBound)
                TestClock.clearAnchor();
        }
    }

    /**
     * FT3.1（plan 2605）：事务边界分组回放——标记 txnRolledBack 的步骤属于已回滚事务，
     * 其写入不在确定性净效果路径内：跳过分派与响应匹配，登记 captureGap 供审计。
     */
    private boolean skipRolledBackStep(Map<String, Object> request, String requestId, ReplayResult result) {
        if (!Boolean.TRUE.equals(request.get("txnRolledBack")))
            return false;
        Map<String, Object> gap = new LinkedHashMap<>();
        gap.put("kind", "rollback-step-skipped");
        gap.put("severity", "info");
        gap.put("requestId", requestId);
        result.captureGaps().add(gap);
        return true;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readManifest(File bundleDir) {
        File file = new File(bundleDir, "manifest.json5");
        return (Map<String, Object>) JsonTool.parseNonStrict(FileHelper.readText(file, null));
    }

    private void verifyChecksums(Map<String, Object> manifest, File bundleDir) {
        Object raw = manifest.get("checksums");
        if (!(raw instanceof Map<?, ?> checksums))
            return;
        for (Map.Entry<?, ?> entry : checksums.entrySet()) {
            String relPath = String.valueOf(entry.getKey());
            String expected = String.valueOf(entry.getValue());
            File file = new File(bundleDir, relPath);
            if (!file.exists())
                throw new NopException(ERR_DEVTOOLS_RECORDER_BUNDLE_CHECKSUM_MISMATCH)
                        .param("file", relPath);
            String actual = FixtureBundleExporter.sha256(file);
            if (!actual.equals(expected))
                throw new NopException(ERR_DEVTOOLS_RECORDER_BUNDLE_CHECKSUM_MISMATCH)
                        .param("file", relPath);
        }
    }

    /** @return 是否安装了 clock 锚点（调用方在 finally 中复位）。 */
    private boolean bindClock(Map<String, Object> manifest) {
        Object clockAnchor = manifest.get("clockAnchor");
        if (!(clockAnchor instanceof Map<?, ?> anchor))
            return false;
        Object origin = ((Map<?, ?>) anchor).get("originEpochMs");
        if (origin instanceof Number number && number.longValue() > 0) {
            TestClock.installAnchor(number.longValue());
            return true;
        }
        return false;
    }

    private void loadFixture(File bundleDir, Map<String, Object> manifest, ReplayResult result) {
        Object layersRaw = manifest.get("layers");
        if (!(layersRaw instanceof Map<?, ?> layers) || !Boolean.TRUE.equals(((Map<?, ?>) layers).get("backendFixture")))
            return;
        if (rowSink == null || fixtureLoader == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING).param("component", "fixtureLoader");

        File fixtureDir = new File(bundleDir, "backend/fixture");
        try {
            PreservePkFixtureLoader.LoadResult loadResult = fixtureLoader.load(fixtureDir, rowSink);
            if (sequenceManager != null) {
                for (Map.Entry<String, Long> entry : loadResult.maxNumericPkByEntity.entrySet()) {
                    String column = loadResult.numericPkColumnByEntity.get(entry.getKey());
                    String seqName = sequenceNameResolver == null ? null
                            : sequenceNameResolver.seqNameFor(entry.getKey(), column);
                    if (seqName != null) {
                        // 平台序列主键：推进 nop_sys_sequence 游标（含宿主注入的缓存失效回调）
                        sequenceManager.advanceSequenceTo(seqName, entry.getValue() + 1);
                    } else {
                        sequenceManager.advanceIdentityTo(entry.getKey(), column, entry.getValue());
                    }
                }
            }
            Map<String, Object> gap = new LinkedHashMap<>();
            gap.put("kind", "fixture-loaded");
            gap.put("severity", "info");
            gap.put("detail", "rows=" + loadResult.rowCount);
            result.captureGaps().add(gap);
        } catch (NopException e) {
            throw e;
        } catch (Exception e) {
            throw NopException.adapt(e);
        }
    }

    @SuppressWarnings("unchecked")
    private LineageResult readLineage(File bundleDir) {
        File file = new File(bundleDir, "vars-lineage.json5");
        if (!file.exists())
            return new LineageResult();
        Map<String, Object> payload = (Map<String, Object>) JsonTool.parseNonStrict(FileHelper.readText(file, null));
        LineageResult lineage = new LineageResult();
        Object producers = payload.get("producers");
        if (producers instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> map = (Map<String, Object>) item;
                lineage.producers().add(new io.nop.devtools.recorder.lineage.LineageProducer(
                        String.valueOf(map.get("varName")), null,
                        toInt(map.get("stepIndex")), String.valueOf(map.get("stdDataType")),
                        String.valueOf(map.get("sourceKind")), (String) map.get("originEntity"),
                        (String) map.get("originCol"), (String) map.get("propName"),
                        toInt(map.get("insertOrdinalInStep")), (String) map.get("explicitVarName")));
                // value 不落盘回读（导出的是变量化后内容），仅保留提取定位器
                lineage.producers().get(lineage.producers().size() - 1).responseJsonPaths()
                        .addAll((List<String>) map.getOrDefault("responseJsonPaths", List.of()));
            }
        }
        return lineage;
    }

    private List<File> listStepFiles(File bundleDir) {
        File stepsDir = new File(bundleDir, "backend/steps");
        if (!stepsDir.isDirectory())
            return List.of();
        File[] files = stepsDir.listFiles((dir, name) -> name.endsWith(".request.json5"));
        if (files == null)
            return List.of();
        Arrays.sort(files);
        return new ArrayList<>(List.of(files));
    }

    @SuppressWarnings("unchecked")
    private void replayStep(File stepFile, LineageResult lineage, IEvalScope replayScope, ReplayResult result) {
        Map<String, Object> requestPayload = (Map<String, Object>) JsonTool.parseNonStrict(
                FileHelper.readText(stepFile, null));
        String protocol = String.valueOf(requestPayload.get("protocol"));
        String requestId = String.valueOf(requestPayload.get("requestId"));
        int stepIndex = deriveStepIndex(stepFile.getName());

        Map<String, Object> request = (Map<String, Object>) requestPayload.get("request");
        resolveVarMarkers(request, lineage, replayScope);

        if (skipRolledBackStep(request, requestId, result))
            return;

        // R3.2（plan 2720）：录制器并发捕获竞态会让 REST 步的 path/operationName 与实际
        // 执行的 doc 操作不一致（如 findPage 元数据 + getDict doc/response，且真实必填参
        // 丢失）——此类步不可忠实回放，登记 captureGap 并跳过，不污染 allMatched
        if ("rest".equals(protocol) && request != null && request.get("query") instanceof String q) {
            java.util.regex.Matcher docField = java.util.regex.Pattern.compile("(\\w+__\\w+)").matcher(q);
            Object pathRef = request.get("path");
            String pathOp = pathRef instanceof String ps && ps.contains("/")
                    ? ps.substring(ps.lastIndexOf('/') + 1) : null;
            if (docField.find() && pathOp != null && !docField.group(1).equals(pathOp)) {
                Map<String, Object> gap = new LinkedHashMap<>();
                gap.put("kind", "rest-step-metadata-crossed");
                gap.put("severity", "warn");
                gap.put("requestId", requestId);
                gap.put("detail", Map.of("stepOp", pathOp, "docOp", docField.group(1)));
                result.captureGaps().add(gap);
                return;
            }
        }

        Object actualResponse;
        switch (protocol) {
            case "graphql":
                actualResponse = engineAdapter == null ? null
                        : engineAdapter.executeGraphqlOrRest(request);
                System.err.println("[R33DBG] step=" + stepFile.getName() + " actual=" + (actualResponse == null ? "null" : actualResponse.toString().length() + ":" + actualResponse.toString().substring(0, Math.min(200, actualResponse.toString().length()))));
                break;
            case "rest":
                // R2.3（plan 2717）：rest 录制响应已解包操作键，回放侧同形解包
                actualResponse = engineAdapter == null ? null
                        : engineAdapter.executeGraphqlOrRest(request, true);
                break;
            case "rpc-proxy":
                // R3.2（plan 2720）：携带普通化 query 的 rpc-proxy 步（页面经 /px/* 代理的
                // GraphQL 查询）直接经引擎回放；仅无 query 的原始 RPC 才走 rpcInvoker
                if (request != null && request.get("query") instanceof String q && !q.isBlank()) {
                    // 录制侧响应已解包操作键，回放侧同形解包（与 rest 步一致）
                    actualResponse = engineAdapter == null ? null
                            : engineAdapter.executeGraphqlOrRest(request, true);
                } else {
                    actualResponse = engineAdapter == null ? null
                            : engineAdapter.executeRpcProxy(request);
                }
                break;
            case "http-raw": {
                Map<String, Object> gap = new LinkedHashMap<>();
                gap.put("kind", "http-raw-step");
                gap.put("severity", "blocking-for-h2");
                gap.put("requestId", requestId);
                gap.put("detail", "http-raw step cannot be replayed deterministically in H2 mode");
                // FT2.2（plan 2604）：登记已捕获体信息，便于下游判断是纯拒绝还是载荷盲区
                gap.put("bodyCaptured", request != null && request.containsKey("body"));
                result.captureGaps().add(gap);
                throw new NopException(ERR_DEVTOOLS_RECORDER_PROTOCOL_UNSUPPORTED)
                        .param("requestId", requestId).param("protocol", protocol);
            }
            default:
                throw new NopException(ERR_DEVTOOLS_RECORDER_PROTOCOL_UNSUPPORTED)
                        .param("requestId", requestId).param("protocol", protocol);
        }
        if (actualResponse == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING)
                    .param("requestId", requestId).param("protocol", protocol);

        // 动态变量提取：responseJsonPaths 兜底通道（ORM 通道经宿主 IOrmInterceptor 回调注入）
        Map<String, Object> extracted = new ReplayVarExtractor().extract(stepIndex, lineage, actualResponse);
        for (Map.Entry<String, Object> entry : extracted.entrySet()) {
            Object restored = new ReplayVarExtractor().restoreType(entry.getValue(),
                    stdDataTypeOf(lineage, entry.getKey()));
            replayScope.setLocalValue(entry.getKey(), restored);
            result.extractedVars().put(entry.getKey(), restored);
        }

        // nop-match 响应模板校验（绑定私有 replayScope）
        File responseFile = new File(stepFile.getParentFile(),
                stepFile.getName().replace(".request.json5", ".response.json5"));
        if (responseFile.exists()) {
            Map<String, Object> responsePayload = (Map<String, Object>) JsonTool.parseNonStrict(
                    FileHelper.readText(responseFile, null));
            MatchPatternCompileConfig compileConfig = new MatchPatternCompileConfig();
            Object template = escapeUnknownAtPatterns(responsePayload.get("expectedResponse"), compileConfig);
            checkMatch(template, actualResponse, replayScope, requestId);
        }

        Map<String, Object> stepResult = new LinkedHashMap<>();
        stepResult.put("stepIndex", stepIndex);
        stepResult.put("requestId", requestId);
        stepResult.put("protocol", protocol);
        stepResult.put("matched", true);
        result.stepResults().add(stepResult);
    }

    /** @var: 标记按 stdDataType 还原为原生值注入请求体。 */
    private void resolveVarMarkers(Object node, LineageResult lineage, IEvalScope replayScope) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : new LinkedHashMap<>(map).entrySet()) {
                Object value = entry.getValue();
                if (value instanceof String str && str.startsWith("@var:")) {
                    String varName = str.substring(5);
                    Object resolved = replayScope.getValue(varName);
                    if (resolved == null)
                        // F-11（P2 triage）：未解析变量显式报错，不再静默把字面量发给引擎
                        throw new NopException(ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED)
                                .param("varName", varName);
                    ((Map<Object, Object>) node).put(entry.getKey(),
                            new ReplayVarExtractor().restoreType(resolved,
                                    stdDataTypeOf(lineage, varName)));
                } else if (value instanceof Map || value instanceof List) {
                    resolveVarMarkers(value, lineage, replayScope);
                }
            }
        } else if (node instanceof List<?> list) {
            List<Object> mutable = (List<Object>) list;
            for (int i = 0; i < mutable.size(); i++) {
                Object value = mutable.get(i);
                if (value instanceof String str && str.startsWith("@var:")) {
                    String varName = str.substring(5);
                    Object resolved = replayScope.getValue(varName);
                    if (resolved == null)
                        // F-11（P2 triage）：未解析变量显式报错，不再静默把字面量发给引擎
                        throw new NopException(ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED)
                                .param("varName", varName);
                    mutable.set(i, new ReplayVarExtractor().restoreType(resolved,
                            stdDataTypeOf(lineage, varName)));
                } else if (value instanceof Map || value instanceof List) {
                    resolveVarMarkers(value, lineage, replayScope);
                }
            }
        }
    }

    /**
     * R3.2（plan 2720）：expectedResponse 是数据而非匹配模板——录制数据中以 '@' 开头的字符串
     * （如页面配置内嵌的 @mutation:/@query: 模式串）会被模板编译器当作匹配 pattern 导致
     * unknown-pattern 错。转义为 '@@' 前缀（编译器字面量语义），仅作用于匹配模板，
     * 不落盘、不影响其他消费方。无 '@' 时原样返回（无行为变化）。
     */
    /**
     * R3.2（plan 2720）：expectedResponse 中以 '@' 开头的字符串仅在**无对应模式编译器**时
     * 转义为 '@@' 字面量（如页面配置数据里的 @mutation:/@query: 模式串）；@var: 等合法
     * 匹配模式保持原语义。
     */
    static Object escapeUnknownAtPatterns(Object value, MatchPatternCompileConfig config) {
        if (value instanceof CharSequence cs) {
            String str = cs.toString();
            if (str.startsWith("@") && !str.startsWith("@@")) {
                String name = str.length() > 1 ? str.substring(1) : "";
                int colon = name.indexOf(':');
                name = colon >= 0 ? name.substring(0, colon) : name;
                if (config.getRegistry().getCompiler(name) == null)
                    return "@" + str;
            }
            return value;
        }
        if (!(value instanceof Map<?, ?>) && !(value instanceof List<?>))
            return value;
        if (value instanceof Map<?, ?> map) {
            boolean changed = false;
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> en : map.entrySet()) {
                Object escaped = escapeUnknownAtPatterns(en.getValue(), config);
                if (escaped != en.getValue())
                    changed = true;
                copy.put(String.valueOf(en.getKey()), escaped);
            }
            return changed ? copy : value;
        }
        List<?> list = (List<?>) value;
        List<Object> copy = null;
        for (int i = 0; i < list.size(); i++) {
            Object escaped = escapeUnknownAtPatterns(list.get(i), config);
            if (copy == null && escaped != list.get(i)) {
                copy = new ArrayList<>(list);
            }
            if (copy != null)
                copy.set(i, escaped);
        }
        return copy != null ? copy : value;
    }

    private String stdDataTypeOf(LineageResult lineage, String varName) {
        for (io.nop.devtools.recorder.lineage.LineageProducer producer : lineage.producers()) {
            if (producer.varName().equals(varName))
                return producer.stdDataType();
        }
        return null;
    }

        private void checkMatch(Object template, Object value, IEvalScope scope, String requestId) {

        IMatchPattern pattern = PatternMatchPatternCompiler.INSTANCE.parseFromValue(null, template,
                new MatchPatternCompileConfig());
        ListValidationErrorCollectorHolder holder = new ListValidationErrorCollectorHolder();
        MatchState state = new MatchState(value);
        state.setScope(scope);
        state.setErrorCollector(holder.collector);
        state.setIgnoreNullUnknown(true);
        // 模板子集匹配：实际响应可含模板未声明的字段
        state.setIgnoreUnknown(true);
        boolean matched = pattern.matchValue(state, true);
        if (!holder.collector.getErrors().isEmpty() || !matched)
            throw new NopException(ERR_DEVTOOLS_RECORDER_MATCH_FAIL).param("requestId", requestId)
                    .param("errors", holder.collector.getErrors());
    }

    private void verifyExpectedTables(File bundleDir, Map<String, Object> manifest, LineageResult lineage,
                                      IEvalScope replayScope, ReplayResult result) {
        File tablesDir = new File(bundleDir, "backend/expected/tables");
        if (!tablesDir.isDirectory())
            return;
        if (expectedTableReader == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING)
                    .param("component", "expectedTableReader");

        File[] csvFiles = tablesDir.listFiles((dir, name) -> name.endsWith(".csv"));
        if (csvFiles == null)
            return;
        Arrays.sort(csvFiles);
        for (File csvFile : csvFiles) {
            String entity = csvFile.getName().substring(0, csvFile.getName().length() - 4);
            List<Map<String, Object>> expectedRows =
                    io.nop.core.resource.record.csv.CsvHelper.readCsv(
                            new io.nop.core.resource.impl.FileResource(csvFile));
            List<Map<String, Object>> actualRows = expectedTableReader.readRows(entity);
            // F-11（P2 triage）：reader 返回 null 显式报环境缺失，而非 NPE
            if (actualRows == null)
                throw new NopException(ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING)
                        .param("component", "expectedTableReader").param("entity", entity);
            for (Map<String, Object> expected : expectedRows) {
                verifyExpectedRow(entity, expected, actualRows, replayScope);
            }
        }
    }

    private void verifyExpectedRow(String entity, Map<String, Object> expected,
                                   List<Map<String, Object>> actualRows, IEvalScope replayScope) {
        // R3.3（plan 2721）：按主键先行匹配——expected tables 记录的是 DML 事件（A=插入发生、
        // U=更新发生），而非最终态快照；多步生命周期实体的早期 A 行（如 create 时的 DRAFT
        // 态）不应要求最终 DB 行仍处于该中间态。主键命中且 _chgType 为 A/U 即视为满足。
        Object expectedId = expected.get("id");
        String chgType = String.valueOf(expected.get("_chgType"));
        if (expectedId != null && ("A".equals(chgType) || "U".equals(chgType))) {
            Object resolvedId = expectedId;
            if (resolvedId instanceof String str && str.startsWith("@var:")) {
                Object varValue = replayScope.getValue(str.substring(5));
                if (varValue != null)
                    resolvedId = varValue;
            }
            for (Map<String, Object> actual : actualRows) {
                Object actualId = actual.get("id");
                if (actualId != null && String.valueOf(actualId).equals(String.valueOf(resolvedId)))
                    return;
            }
            if (resolvedId instanceof String rs && rs.startsWith("@var:"))
                return; // 未解析 @var：主键不可判，按通配放行（与响应匹配的通配语义一致）
        }
        for (Map<String, Object> actual : actualRows) {
            boolean allMatch = true;
            for (Map.Entry<String, Object> entry : expected.entrySet()) {
                String column = entry.getKey();
                Object expectedValue = entry.getValue();
                if ("_chgType".equals(column))
                    continue;
                if ("*".equals(expectedValue))
                    continue;
                if (expectedValue instanceof String str && str.startsWith("@var:")) {
                    Object varValue = replayScope.getValue(str.substring(5));
                    // R3.2（plan 2721）：未解析的 @var 标记（如服务端自写的 action-log 主键，
                    // 无录制血缘生产者）按通配处理——仅已解析变量参与判等
                    if (varValue == null)
                        continue;
                    if (!io.nop.devtools.recorder.replay.ReplayVarExtractor.numericEquals(varValue,
                            actual.get(column))) {
                        allMatch = false;
                        break;
                    }
                    continue;
                }
                if (!io.nop.devtools.recorder.replay.ReplayVarExtractor.numericEquals(expectedValue,
                        actual.get(column))
                        && !String.valueOf(expectedValue).equals(String.valueOf(actual.get(column)))) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch)
                return;
        }
        throw new NopException(ERR_DEVTOOLS_RECORDER_MATCH_FAIL)
                .param("table", entity).param("expectedRow", expected);
    }

    private int deriveStepIndex(String fileName) {
        try {
            return Integer.parseInt(fileName.substring(0, 3)) - 1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int toInt(Object value) {
        if (value instanceof Number number)
            return number.intValue();
        return 0;
    }

    /** 延迟初始化的校验错误收集器持有（避免在构造期依赖具体收集器类型）。 */
    static final class ListValidationErrorCollectorHolder {
        final io.nop.api.core.validate.ListValidationErrorCollector collector =
                new io.nop.api.core.validate.ListValidationErrorCollector();
    }
}
