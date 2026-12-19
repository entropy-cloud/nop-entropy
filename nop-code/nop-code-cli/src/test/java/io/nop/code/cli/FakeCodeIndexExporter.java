package io.nop.code.cli;

import io.nop.code.api.dto.ExportOptions;
import io.nop.code.api.dto.ExportResultDTO;
import io.nop.code.service.graph.ICodeIndexExporter;

/**
 * Test double for the export contract: records the request and returns a configurable result or
 * failure. Production code never sees this class.
 */
final class FakeCodeIndexExporter implements ICodeIndexExporter {
    int calls;
    String lastIndexId;
    ExportOptions lastOptions;
    ExportResultDTO result;
    RuntimeException failure;

    @Override
    public ExportResultDTO exportIndex(String indexId, ExportOptions options) {
        calls++;
        lastIndexId = indexId;
        lastOptions = options;
        if (failure != null) {
            throw failure;
        }
        return result;
    }
}
