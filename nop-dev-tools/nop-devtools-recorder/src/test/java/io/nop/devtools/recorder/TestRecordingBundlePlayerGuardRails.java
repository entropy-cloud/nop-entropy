/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.core.util.TestClock;
import io.nop.commons.util.FileHelper;
import io.nop.devtools.recorder.replay.ReplayResult;
import io.nop.devtools.recorder.replay.RecordingBundlePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;

import java.util.List;
import java.util.Map;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * P2 triage F-11 回归：回放结束 try/finally 复位 TestClock 锚点（不污染同 JVM
 * 后续测试）；expectedTableReader 返回 null 显式报环境缺失；未解析 @var: 标记
 * 显式报错而非静默发给引擎。
 */
public class TestRecordingBundlePlayerGuardRails {

    @TempDir
    File tempDir;

    private void writeManifest(File bundleDir, boolean withClockAnchor) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        if (withClockAnchor)
            sb.append("  clockAnchor: { originEpochMs: 1700000000000 },\n");
        sb.append("  layers: { backendFixture: false, backendSteps: false }\n");
        sb.append("}\n");
        FileHelper.writeText(new File(bundleDir, "manifest.json5"), sb.toString(), null);
    }

    @Test
    public void testReplayRestoresClockAnchor() throws Exception {
        File bundleDir = new File(tempDir, "bundle-clock");
        bundleDir.mkdirs();
        writeManifest(bundleDir, true);

        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null, null, null);
        ReplayResult result = player.replay(bundleDir);

        assertFalse(TestClock.isAnchorActive(), "replay must clear the installed clock anchor");
        assertEquals(0, result.stepResults().size());
    }

    @Test
    public void testNullExpectedRowsReportEnvMissingInsteadOfNpe() throws Exception {
        File bundleDir = new File(tempDir, "bundle-tables");
        File tablesDir = new File(bundleDir, "backend/expected/tables");
        tablesDir.mkdirs();
        writeManifest(bundleDir, false);
        FileHelper.writeText(new File(tablesDir, "Order.csv"), "id\n1\n", "UTF-8");

        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null,
                entity -> null, null);
        NopException e = assertThrows(NopException.class, () -> player.replay(bundleDir));
        assertEquals(ERR_DEVTOOLS_RECORDER_REPLAY_ENV_MISSING.getErrorCode(), e.getErrorCode());
    }

    @Test
    public void testUnresolvedVarMarkerFailsExplicitly() throws Exception {
        File bundleDir = new File(tempDir, "bundle-var");
        File stepsDir = new File(bundleDir, "backend/steps");
        stepsDir.mkdirs();
        writeManifest(bundleDir, false);
        FileHelper.writeText(new File(stepsDir, "001_step.request.json5"),
                "{ protocol: 'graphql', requestId: 'r1', request: { filter: '@var:missingVar' } }\n",
                "UTF-8");

        RecordingBundlePlayer player = new RecordingBundlePlayer(null, null, null,
                entity -> List.of(), null);
        NopException e = assertThrows(NopException.class, () -> player.replay(bundleDir));
        assertEquals(ERR_DEVTOOLS_RECORDER_REPLAY_VAR_UNRESOLVED.getErrorCode(), e.getErrorCode());
    }
}
