/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.dialect.DialectManager;
import io.nop.db.migration.LoadDataColumnType;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;
import org.junit.jupiter.api.Test;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * v3 WI1 F1/F2 constant-memory proof: a CSV much larger than the child JVM heap is
 * streamed by the validation pass and the execution-verification pass with a constant
 * working set (one current row/chunk, no retained rows). The child gets a deliberately
 * small heap; retaining all parsed rows would exhaust it.
 */
class TestLoadDataConstantMemory {
    private static final long ROWS = 800_000L;
    private static final Path DIR = Path.of("target/test-classes/_vfs/nop/db-migration/v3");

    @Test
    void testEightHundredThousandRowsStreamThroughNinetySixMegabyteHeapTwice() throws Exception {
        String fileName = "constant-memory-" + UUID.randomUUID().toString().replace("-", "") + ".csv";
        Path file = DIR.resolve(fileName);
        Files.createDirectories(file.getParent());
        try {
            writeLargeCsv(file);
            assertTrue(Files.size(file) > 40_000_000L,
                    "the fixture must be much larger than the child's heap");

            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            ProcessBuilder builder = new ProcessBuilder(Arrays.asList(java,
                    "-Xmx96m", "-XX:+ExitOnOutOfMemoryError",
                    "-Dfile.encoding=UTF-8",
                    "-cp", System.getProperty("java.class.path"),
                    TestLoadDataConstantMemory.class.getName(),
                    "/nop/db-migration/v3/" + fileName, String.valueOf(ROWS)));
            builder.redirectErrorStream(true);
            builder.directory(Path.of("").toAbsolutePath().toFile());
            long started = System.currentTimeMillis();
            Process process = builder.start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(180, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                fail("constant-memory probe timed out; output=" + output);
            }
            assertEquals(0, process.exitValue(), output);
            assertTrue(output.contains("MEMORY_PROBE_OK rows=" + ROWS), output);
            System.out.println("MEMORY_PROBE_PARENT elapsedMs="
                    + (System.currentTimeMillis() - started) + " fixtureBytes=" + Files.size(file)
                    + " heap=96m rows=" + ROWS);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void writeLargeCsv(Path file) throws Exception {
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(file), StandardCharsets.UTF_8), 1 << 16)) {
            out.write("id,name\n");
            String tail = "1," + "x".repeat(64) + "\n";
            StringBuilder block = new StringBuilder(tail.length() * 4096);
            for (int i = 0; i < 4096; i++) {
                block.append(tail);
            }
            String chunk = block.toString();
            long rows = 0;
            while (rows < ROWS) {
                long batch = Math.min(4096, ROWS - rows);
                out.write(chunk, 0, (int) (batch * tail.length()));
                rows += batch;
            }
        }
    }

    /** Child JVM entry point: initialize the platform and stream the file twice. */
    public static void main(String[] args) {
        int exit = 0;
        try {
            String path = args[0];
            long expectedRows = Long.parseLong(args[1]);
            CoreInitialization.initialize();
            LoadDataChange change = new LoadDataChange();
            change.setId("constant-memory-probe");
            change.setType("loadData");
            change.setTableName("ld_probe");
            change.setFile(path);
            change.setRelativeToMigrationFile(false);
            change.setHeader(true);
            change.setMaxRows(expectedRows + 1000L);
            change.setMaxBytes(200L * 1024 * 1024);
            LoadDataColumnModel id = new LoadDataColumnModel();
            id.setName("id");
            id.setType(LoadDataColumnType.NUMERIC);
            LoadDataColumnModel name = new LoadDataColumnModel();
            name.setName("name");
            name.setType(LoadDataColumnType.STRING);
            change.setColumns(List.of(id, name));

            MigrationContext context = new MigrationContext();
            context.setDialect(DialectManager.instance().getDialect("h2"));

            long childStart = System.currentTimeMillis();
            long[] seen = {0L};
            LoadDataCsvSupport.ScanResult validation = LoadDataCsvSupport.scanDetailed(change, context, path,
                    (rowIndex, names, literals) -> seen[0]++);
            if (seen[0] != expectedRows) {
                throw new IllegalStateException("validation read " + seen[0] + " rows, expected " + expectedRows);
            }
            seen[0] = 0L;
            LoadDataCsvSupport.ScanResult execution = LoadDataCsvSupport.scanVerified(change, context, path,
                    validation.getFingerprint(), (rowIndex, names, literals) -> seen[0]++);
            if (seen[0] != expectedRows) {
                throw new IllegalStateException("execution read " + seen[0] + " rows, expected " + expectedRows);
            }
            if (execution.getFingerprint().getRowCount() != expectedRows) {
                throw new IllegalStateException("fingerprint row count is " + execution.getFingerprint().getRowCount());
            }
            System.out.println("MEMORY_PROBE_OK rows=" + expectedRows + " bytes="
                    + validation.getFingerprint().getByteCount() + " scanMs="
                    + (System.currentTimeMillis() - childStart));
        } catch (Throwable e) {
            e.printStackTrace();
            exit = 1;
        } finally {
            try {
                CoreInitialization.destroy();
            } catch (Throwable ignored) {
                // process exit code already reflects the probe result
            }
        }
        System.exit(exit);
    }
}
