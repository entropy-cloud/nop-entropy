package io.nop.stream.core.model.graph;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GraphIR 纯度门禁（graph-ir-and-builder-design.md §3.2 不变量 1；roadmap WI2）：
 * IR 包对 io.nop.stream.**.operators、函数接口、bean 类型零编译依赖。
 *
 * <p>同一判据的 CLI 形态见 {@code ai-dev/tools/check-stream-ir-purity.mjs}；本测试是 CI
 * 内的强制执行点。
 */
public class TestGraphIRPurity {

    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]+)\\s*;");

    private static final String FORBIDDEN_PREFIX_STREAM = "io.nop.stream.";

    /**
     * IR 允许的 stream 包内依赖：本包自身。任何 operators/transformation/datastream
     * 等可执行面依赖都是违规。
     */
    private static final String IR_PACKAGE = "io.nop.stream.core.model.graph.";

    @Test
    public void testNoExecutableDependencies() throws IOException {
        Path dir = Path.of("src/main/java/io/nop/stream/core/model/graph");
        assertTrue(Files.isDirectory(dir), "IR package dir not found: " + dir.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                if (!file.getFileName().toString().endsWith(".java")) {
                    continue;
                }
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = IMPORT_PATTERN.matcher(content);
                while (m.find()) {
                    String imported = m.group(1);
                    if (imported.startsWith(FORBIDDEN_PREFIX_STREAM)
                            && !imported.startsWith(IR_PACKAGE)) {
                        violations.add(file.getFileName() + " imports " + imported);
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
                "GraphIR purity gate violated — IR must not depend on executable stream types:\n"
                        + String.join("\n", violations));
    }
}
