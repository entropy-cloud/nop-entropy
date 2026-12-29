package io.nop.devtools.recorder.export;

import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.bundle.FixtureBundleExporter;
import io.nop.autotest.bundle.FixtureBundleSensitiveRules;
import io.nop.autotest.bundle.FixtureBundleValidator;
import io.nop.commons.util.FileHelper;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.impl.FileResource;
import io.nop.core.resource.record.csv.CsvHelper;
import io.nop.devtools.recorder.causality.CausalityDagBuilder;
import io.nop.devtools.recorder.lineage.IRecordingLineageResolver;
import io.nop.devtools.recorder.lineage.LineageEntityMeta;
import io.nop.devtools.recorder.lineage.LineageEntityMetaProvider;
import io.nop.devtools.recorder.lineage.LineageProducer;
import io.nop.devtools.recorder.lineage.LineageResult;
import io.nop.devtools.recorder.lineage.RecordedStep;
import io.nop.devtools.recorder.lineage.RecordingLineageResolver;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_EXPORT_FRAME_BUDGET_EXCEEDED;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN;

/**
 * Recording Bundle 目录导出器（plan 2598 Phase 4）：
 * manifest.json5 / causality.json / vars-lineage.json5 / backend/steps / backend/expected/tables
 * / backend/fixture（readSet 非空时）+ 双端脱敏 fail-closed 门禁。
 */
public class RecordingBundleExporter implements IRecordingBundleExporter {

    private final IRecordingLineageResolver lineageResolver;
    private final CausalityDagBuilder dagBuilder;
    private final LineageEntityMetaProvider metaProvider;
    private final FixtureBundleSensitiveRules sensitiveRules;

    public RecordingBundleExporter(LineageEntityMetaProvider metaProvider) {
        this(new RecordingLineageResolver(), new CausalityDagBuilder(), metaProvider,
                new FixtureBundleSensitiveRules());
    }

    public RecordingBundleExporter(IRecordingLineageResolver lineageResolver, CausalityDagBuilder dagBuilder,
                                   LineageEntityMetaProvider metaProvider,
                                   FixtureBundleSensitiveRules sensitiveRules) {
        this.lineageResolver = lineageResolver;
        this.dagBuilder = dagBuilder;
        this.metaProvider = metaProvider;
        this.sensitiveRules = sensitiveRules;
    }

    @Override
    public Map<String, Object> export(RecordingBundleData data, File bundleDir, String format) {
        if (FORMAT_ZIP_BASE64.equals(format))
            return exportZipBase64(data, bundleDir);
        if (!FORMAT_DIR_REF.equals(format))
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED).param("format", format);

        try {
            return exportDirRef(data, bundleDir);
        } catch (NopException e) {
            // R2.4（plan 2718）：fail-closed 泄漏写出修复——违规抛错时 bundleDir 已写入
            // 期望表/fixture CSV（敏感明文），必须删除残留再传播，否则泄漏落盘
            deleteRecursively(bundleDir);
            throw e;
        }
    }

    private void deleteRecursively(File dir) {
        File[] files = dir.listFiles();
        if (files != null)
            for (File f : files)
                deleteRecursively(f);
        dir.delete();
    }

    private Map<String, Object> exportDirRef(RecordingBundleData data, File bundleDir) {

        LineageResult lineage = lineageResolver.resolve(data.steps(), metaProvider);
        Map<String, Object> causality = dagBuilder.build(data.steps(), lineage.bindings(), null);

        Map<String, Object> checksums = new LinkedHashMap<>();

        File causalityFile = new File(bundleDir, "causality.json");
        writeText(causalityFile, JsonTool.serialize(causality, true));
        checksums.put("causality.json", FixtureBundleExporter.sha256(causalityFile));

        File lineageFile = new File(bundleDir, "vars-lineage.json5");
        writeText(lineageFile, JsonTool.serialize(lineagePayload(lineage), true));
        checksums.put("vars-lineage.json5", FixtureBundleExporter.sha256(lineageFile));

        writeSteps(data.steps(), bundleDir);
        List<String> expectedCsvRelPaths = writeExpectedTables(lineage, bundleDir, checksums);

        boolean backendFixture = !data.readSetRows().isEmpty();
        File fixtureDir = new File(bundleDir, "backend/fixture");
        Map<String, Integer> maskedTableColumns = new LinkedHashMap<>();
        int maskedFieldCount = 0;
        if (backendFixture) {
            maskedFieldCount = writeFixture(data, fixtureDir, checksums, maskedTableColumns);
        }

        if (data.frontendSessionRef() != null) {
            File frontendDir = new File(bundleDir, "frontend");
            frontendDir.mkdirs();
            FileHelper.copyFile(new File(data.frontendSessionRef()),
                    new File(frontendDir, "session.json"));
        }

        writeSqlTrace(data, bundleDir);

        // FT4.3（plan 2606）：前端实时条目落 bundle frontend 层
        if (!data.clientEntries().isEmpty()) {
            File clientFile = new File(bundleDir, "frontend/client-entries.json5");
            clientFile.getParentFile().mkdirs();
            writeText(clientFile, JsonTool.serialize(data.clientEntries(), true));
            checksums.put("frontend/client-entries.json5", FixtureBundleExporter.sha256(clientFile));
        }

        Map<String, Object> manifest = buildManifest(data, backendFixture, checksums, maskedFieldCount,
                maskedTableColumns, expectedCsvRelPaths);
        File manifestFile = new File(bundleDir, "manifest.json5");
        writeText(manifestFile, JsonTool.serialize(manifest, true));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("format", FORMAT_DIR_REF);
        result.put("bundleDirRef", bundleDir.getAbsolutePath());
        result.put("bundleId", manifest.get("bundleId"));
        result.put("layers", manifest.get("layers"));
        result.put("checksums", checksums);
        return result;
    }

    private Map<String, Object> lineagePayload(LineageResult lineage) {
        Map<String, Object> payload = new LinkedHashMap<>();
        List<Map<String, Object>> producers = new ArrayList<>();
        for (LineageProducer producer : lineage.producers()) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("varName", producer.varName());
            map.put("stdDataType", producer.stdDataType());
            map.put("sourceKind", producer.sourceKind());
            map.put("stepIndex", producer.stepIndex());
            map.put("originEntity", producer.originEntity());
            map.put("originCol", producer.originCol());
            map.put("propName", producer.propName());
            map.put("insertOrdinalInStep", producer.insertOrdinalInStep());
            map.put("explicitVarName", producer.explicitVarName());
            map.put("responseJsonPaths", producer.responseJsonPaths());
            producers.add(map);
        }
        payload.put("producers", producers);
        payload.put("bindings", lineage.bindings());
        payload.put("ambiguityWarnings", lineage.ambiguityWarnings());
        return payload;
    }

    /**
     * FT6.1（plan 2607）：bundle-zip-base64 形态——dir 产物原样打包为 zip（bytes）+
     * 整体 SHA-256，base64 随 export 结果返回。体积超 WSS 帧预算（配置
     * {@code nop.devtools.recorder.export-frame-budget-bytes}）时显式失败——分块通道
     * 需上游协议支持（capture.upload kind=bundle 裁定前），禁止静默截断。
     */
    private Map<String, Object> exportZipBase64(RecordingBundleData data, File bundleDir) {
        // 先走既有 dir 形态全流程（checksums/manifest 一致），再整体打包
        Map<String, Object> dirResult = export(data, bundleDir, FORMAT_DIR_REF);
        int budget = frameBudgetBytes();
        // F-09（P2 triage）：先流式统计 zip 体积（不保留字节）做预算预检，
        // 超预算直接失败——避免为超限 bundle 在内存中构建完整 byte[] 的峰值
        long zipSize = zipDirectory(bundleDir, java.io.OutputStream.nullOutputStream());
        if (zipSize > budget)
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_FRAME_BUDGET_EXCEEDED)
                    .param("sizeBytes", zipSize).param("budgetBytes", budget);

        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream((int) Math.min(zipSize, Integer.MAX_VALUE));
        zipDirectory(bundleDir, bos);
        byte[] zip = bos.toByteArray();
        if (zip.length > budget)
            throw new NopException(ERR_DEVTOOLS_RECORDER_EXPORT_FRAME_BUDGET_EXCEEDED)
                    .param("sizeBytes", zip.length).param("budgetBytes", budget);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("format", FORMAT_ZIP_BASE64);
        result.put("bundleSha256", sha256Bytes(zip));
        result.put("bundleBase64", java.util.Base64.getEncoder().encodeToString(zip));
        result.put("sizeBytes", zip.length);
        result.put("bundleId", dirResult.get("bundleId"));
        result.put("layers", dirResult.get("layers"));
        result.put("checksums", dirResult.get("checksums"));
        return result;
    }

    /** 帧预算配置读取点（protected 供测试覆盖）。 */
    protected int frameBudgetBytes() {
        return io.nop.devtools.recorder.NopRecorderConfigs.CFG_EXPORT_FRAME_BUDGET_BYTES.get();
    }

    private static String sha256Bytes(byte[] bytes) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash)
                sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 目录 → zip 写入指定输出流，返回写入字节数（相对路径条目，目录条目以 / 结尾）。 */
    private static long zipDirectory(File dir, java.io.OutputStream out) {
        long[] count = {0};
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(
                new java.io.FilterOutputStream(out) {
                    @Override
                    public void write(int b) throws java.io.IOException {
                        out.write(b);
                        count[0]++;
                    }

                    @Override
                    public void write(byte[] b, int off, int len) throws java.io.IOException {
                        out.write(b, off, len);
                        count[0] += len;
                    }
                })) {
            java.util.Deque<File> stack = new java.util.ArrayDeque<>();
            stack.push(dir);
            java.util.Map<File, String> relByFile = new java.util.HashMap<>();
            relByFile.put(dir, "");
            while (!stack.isEmpty()) {
                File current = stack.pop();
                String rel = relByFile.get(current);
                File[] children = current.listFiles();
                if (children == null)
                    continue;
                for (File child : children) {
                    String childRel = rel.isEmpty() ? child.getName() : rel + "/" + child.getName();
                    if (child.isDirectory()) {
                        zos.putNextEntry(new java.util.zip.ZipEntry(childRel + "/"));
                        zos.closeEntry();
                        relByFile.put(child, childRel);
                        stack.push(child);
                    } else {
                        zos.putNextEntry(new java.util.zip.ZipEntry(childRel));
                        java.nio.file.Files.copy(child.toPath(), zos);
                        zos.closeEntry();
                    }
                }
            }
        } catch (java.io.IOException e) {
            throw io.nop.api.core.exceptions.NopException.adapt(e);
        }
        return count[0];
    }

    private void writeSteps(List<RecordedStep> steps, File bundleDir) {
        File stepsDir = new File(bundleDir, "backend/steps");
        stepsDir.mkdirs();
        for (RecordedStep step : steps) {
            String prefix = String.format("%03d", step.index() + 1) + "_"
                    + safeName(step.operationName());
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("protocol", step.protocol());
            request.put("requestId", step.requestId());
            request.put("operationName", step.operationName());
            request.put("request", step.request());
            writeText(new File(stepsDir, prefix + ".request.json5"), JsonTool.serialize(request, true));

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("protocol", step.protocol());
            response.put("requestId", step.requestId());
            response.put("expectedResponse", step.response());
            writeText(new File(stepsDir, prefix + ".response.json5"), JsonTool.serialize(response, true));
        }
    }

    private String safeName(String operationName) {
        if (operationName == null || operationName.isEmpty())
            return "op";
        return operationName.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private List<String> writeExpectedTables(LineageResult lineage, File bundleDir, Map<String, Object> checksums) {
        Map<String, List<Map<String, Object>>> byEntity = new TreeMap<>();
        for (Map.Entry<Integer, Map<String, List<Map<String, Object>>>> entry : lineage.expectedRows().entrySet()) {
            for (Map.Entry<String, List<Map<String, Object>>> tableEntry : entry.getValue().entrySet()) {
                byEntity.computeIfAbsent(tableEntry.getKey(), k -> new ArrayList<>())
                        .addAll(tableEntry.getValue());
            }
        }
        List<String> csvPaths = new ArrayList<>();
        File tablesDir = new File(bundleDir, "backend/expected/tables");
        tablesDir.mkdirs();
        for (Map.Entry<String, List<Map<String, Object>>> entry : byEntity.entrySet()) {
            String entity = entry.getKey();
            List<Map<String, Object>> rows = entry.getValue();
            List<String> headers = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                for (String key : row.keySet()) {
                    if (!headers.contains(key))
                        headers.add(key);
                }
            }
            File csvFile = new File(tablesDir, safeName(entity) + ".csv");
            CsvHelper.writeCsv(new FileResource(csvFile),
                    org.apache.commons.csv.CSVFormat.DEFAULT, headers, rows);

            // 脱敏 fail-closed：期望表同样过敏感列扫描
            String violation = sensitiveRules.findViolation(entity, headers, null);
            if (violation != null)
                throw new NopException(ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN)
                        .param("table", entity).param("column", violation);

            String rel = "backend/expected/tables/" + csvFile.getName();
            csvPaths.add(rel);
            checksums.put(rel, FixtureBundleExporter.sha256(csvFile));
        }
        return csvPaths;
    }

    /** 生成 FixtureBundle 兼容夹具目录（快照层），返回脱敏列计数。 */
    private int writeFixture(RecordingBundleData data, File fixtureDir, Map<String, Object> checksums,
                             Map<String, Integer> maskedTableColumns) {
        File initDir = new File(fixtureDir, "snapshots/init");
        initDir.mkdirs();

        List<Map<String, Object>> tableEntries = new ArrayList<>();
        int maskedColumns = 0;
        int loadOrder = 0;
        for (Map.Entry<String, List<Map<String, Object>>> entry : new TreeMap<>(data.readSetRows()).entrySet()) {
            String entity = entry.getKey();
            List<Map<String, Object>> rows = entry.getValue();
            loadOrder++;

            List<String> headers = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                for (String key : row.keySet()) {
                    if (!headers.contains(key))
                        headers.add(key);
                }
            }

            List<String> masked = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                for (String header : headers) {
                    Object original = row.get(header);
                    Object maskedValue = maskValue(entity, header, original, masked);
                    if (maskedValue != original) {
                        row.put(header, maskedValue);
                        if (!masked.contains(header)) {
                            masked.add(header);
                            maskedColumns++;
                        }
                    }
                }
            }
            maskedTableColumns.put(entity, masked.size());

            File csvFile = new File(initDir, safeName(entity) + ".csv");
            CsvHelper.writeCsv(new FileResource(csvFile),
                    org.apache.commons.csv.CSVFormat.DEFAULT, headers, rows);

            // fail-closed：任何规则命中的敏感列都必须已被标记脱敏
            String violation = sensitiveRules.findViolation(entity, headers, masked);
            if (violation != null)
                throw new NopException(ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN)
                        .param("table", entity).param("column", violation);

            Map<String, Object> tableEntry = new LinkedHashMap<>();
            tableEntry.put("table", entity);
            tableEntry.put("layer", "payload");
            tableEntry.put("loadOrder", loadOrder);
            tableEntry.put("rowCount", rows.size());
            tableEntry.put("csv", "snapshots/init/" + csvFile.getName());
            tableEntry.put("sha256", FixtureBundleExporter.sha256(csvFile));
            tableEntry.put("maskedColumns", masked);
            tableEntry.put("source", "observed-session");
            tableEntry.put("captureGaps", 0);
            tableEntry.put("columnFingerprint", java.util.HexFormat.of().formatHex(
                    io.nop.commons.crypto.HashHelper.sha256(
                            String.join("|", headers).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            new byte[0])));
            tableEntries.add(tableEntry);
        }

        Map<String, Object> fixtureManifest = new LinkedHashMap<>();
        fixtureManifest.put("formatVersion", 1);
        fixtureManifest.put("bundleName", "recording-fixture");
        List<Map<String, Object>> snapshots = new ArrayList<>();
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", "init");
        snapshot.put("tables", tableEntries);
        snapshots.add(snapshot);
        fixtureManifest.put("snapshots", snapshots);
        File fixtureManifestFile = new File(fixtureDir, "manifest.json5");
        writeText(fixtureManifestFile, JsonTool.serialize(fixtureManifest, true));

        checksums.put("backend/fixture/manifest.json5", FixtureBundleExporter.sha256(fixtureManifestFile));
        return maskedColumns;
    }

    /**
     * 类型与列宽安全的脱敏占位符（设计 §8.2）。字符串敏感列 precision 不足以容纳
     * 安全占位符时 fail-closed 拒绝导出。
     */
    Object maskValue(String table, String column, Object value, List<String> maskedOut) {
        if (!sensitiveRules.isSensitive(table, column))
            return value;
        LineageEntityMeta meta = metaProvider == null ? null : metaProvider.meta(table);
        LineageEntityMeta.ColumnMeta colMeta = meta == null ? null : meta.column(column);
        String stdDataType = colMeta == null || colMeta.stdDataType() == null
                ? (value instanceof Number ? "Long" : "String") : colMeta.stdDataType();
        if (stdDataType.equalsIgnoreCase("String")) {
            Integer precision = colMeta == null ? null : colMeta.precision();
            if (precision != null && precision < 4)
                throw new NopException(ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN)
                        .param("table", table).param("column", column)
                        .param("reason", "precision-too-small-for-safe-placeholder");
            String placeholder = precision != null && precision < "MASKED-BUNDLE-SEED".length()
                    ? "MASK" : "MASKED-BUNDLE-SEED";
            return placeholder;
        }
        if (stdDataType.equalsIgnoreCase("Boolean"))
            return false;
        return 0;
    }

    private Map<String, Object> buildManifest(RecordingBundleData data, boolean backendFixture,
                                              Map<String, Object> checksums, int maskedFieldCount,
                                              Map<String, Integer> maskedTableColumns,
                                              List<String> expectedCsvRelPaths) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("formatVersion", 1);
        manifest.put("bundleId", UUID.randomUUID().toString());
        manifest.put("label", data.bundleLabel());
        manifest.put("recordingSessionId", data.recordingSessionId());
        manifest.put("envFingerprint", data.envFingerprint());
        manifest.put("authProfile", data.authProfile());
        manifest.put("clockAnchor", data.clockAnchor());
        manifest.put("metadata", data.metadata());

        Map<String, Object> layers = new LinkedHashMap<>();
        layers.put("frontend", data.frontendSessionRef() != null);
        layers.put("backendFixture", backendFixture);
        layers.put("backendSteps", !data.steps().isEmpty());
        layers.put("e2eSpec", false);
        manifest.put("layers", layers);
        if (backendFixture)
            manifest.put("backendFixtureLoadMode", "preserve-pk");

        Map<String, Object> redactionProof = new LinkedHashMap<>();
        redactionProof.put("frontendApplied", data.frontendSessionRef() != null);
        redactionProof.put("backendApplied", true);
        redactionProof.put("ruleSetVersion", "builtin-1");
        redactionProof.put("maskedFieldCount", maskedFieldCount);
        redactionProof.put("maskedTableColumns", maskedTableColumns);
        redactionProof.put("sensitiveColumnsFailClosed", true);
        manifest.put("redactionProof", redactionProof);

        manifest.put("captureGaps", data.captureGaps());
        manifest.put("expectedTables", expectedCsvRelPaths);
        manifest.put("checksums", checksums);
        return manifest;
    }

    private void writeSqlTrace(RecordingBundleData data, File bundleDir) {
        if (data.sqlTrace().isEmpty())
            return;
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> entry : data.sqlTrace()) {
            sb.append(JsonTool.serialize(entry, false)).append('\n');
        }
        writeText(new File(bundleDir, "backend/expected/sql-trace.jsonl"), sb.toString());
    }

    private void writeText(File file, String text) {
        file.getParentFile().mkdirs();
        FileHelper.writeText(file, text, null);
    }

    /** 导出后自检（可选）：夹具非空时运行 FixtureBundleValidator。 */
    public void validateFixture(File bundleDir) {
        new FixtureBundleValidator().validate(new File(bundleDir, "backend/fixture"));
    }
}
