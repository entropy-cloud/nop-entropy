package io.nop.devtools.recorder.export;

import java.io.File;
import java.util.Map;

/**
 * Recording Bundle 导出器（plan 2598 Phase 4）：bundle-dir-ref 形态优先，
 * zip-base64 显式 unsupported（不静默降级）。
 */
public interface IRecordingBundleExporter {
    String FORMAT_DIR_REF = "bundle-dir-ref";
    String FORMAT_ZIP_BASE64 = "bundle-zip-base64";

    /**
     * @param format {@link #FORMAT_DIR_REF}（当前唯一支持形态）
     * @return {@code bundleDirRef / bundleId / layers / checksums}
     */
    Map<String, Object> export(RecordingBundleData data, File bundleDir, String format);
}
