package io.nop.code.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N12.1 (plan 42)：content find 命令 focused tests——跨段 glob、段内星号与 ext 过滤、
 * max 截断/二进制与 target 排除/json-text 双格式（经真实 picocli 根命令执行）。
 */
public class TestContentFindCommand {

    @TempDir
    Path tempDir;

    private Path fixture() throws Exception {
        Files.createDirectories(tempDir.resolve("docs"));
        Files.createDirectories(tempDir.resolve("demo/xmeta"));
        Files.createDirectories(tempDir.resolve("target/classes"));
        Files.writeString(tempDir.resolve("docs/guide.md"), "see getComplexProperty usage\n");
        Files.writeString(tempDir.resolve("demo/xmeta/a.xmeta"), "<prop ref=\"getComplexProperty\"/>\n");
        Files.writeString(tempDir.resolve("demo/b.xml"), "<b getComplexProperty/>\n");
        Files.writeString(tempDir.resolve("target/classes/B.class"), "\0binary\0");
        Files.writeString(tempDir.resolve("demo/big.java"), "x\n");
        return tempDir;
    }

    private CodeCliTestSupport.Result run(String... argv) {
        return CodeCliTestSupport.execute(tempDir, argv);
    }

    @Test
    void testCrossSegmentGlobAndJsonOutput() throws Exception {
        fixture();
        CodeCliTestSupport.Result r = run("content", "find", "--project", tempDir.toString(),
                "--text", "getComplexProperty", "--glob", "**/*.xmeta");
        assertEquals(0, r.exit());
        assertTrue(r.stdout().contains("\"file\"") && r.stdout().contains("a.xmeta"), r.stdout());
        assertTrue(!r.stdout().contains("guide.md"), "glob must exclude non-matching files");
        assertTrue(!r.stdout().contains("B.class"), "binary/target files must be skipped");
    }

    @Test
    void testExtFilterAndTruncation() throws Exception {
        fixture();
        CodeCliTestSupport.Result r = run("content", "find", "--project", tempDir.toString(),
                "--text", "getComplexProperty", "--ext", ".java,.xml,.xmeta,.md", "--max", "2");
        assertEquals(0, r.exit());
        assertTrue(r.stdout().contains("truncated"), r.stdout());
    }

    @Test
    void testTextFormatAndEmptyResult() throws Exception {
        fixture();
        CodeCliTestSupport.Result r = run("content", "find", "--project", tempDir.toString(),
                "--text", "getComplexProperty", "--format", "text");
        assertEquals(0, r.exit());
        assertTrue(r.stdout().contains("docs/guide.md:"), r.stdout());

        CodeCliTestSupport.Result empty = run("content", "find", "--project", tempDir.toString(),
                "--text", "no-such-keyword-xyz", "--format", "text");
        assertEquals(0, empty.exit());
    }

    @Test
    void testInvalidProjectExitsUsage() {
        CodeCliTestSupport.Result r = run("content", "find", "--project",
                tempDir.resolve("no-such-dir").toString(), "--text", "x");
        assertEquals(2, r.exit(), "invalid project must exit 2 (usage) — R-audit-1 fix");
    }

    @Test
    void testTargetAndBinaryExcludedByDefault() throws Exception {
        fixture();
        CodeCliTestSupport.Result r = run("content", "find", "--project", tempDir.toString(),
                "--text", "binary", "--format", "text");
        assertTrue(!r.stdout().contains("target/classes"), "target/ segments must be excluded by default");
        // 二进制文件（B.class 含 NUL）即使含关键词也不应崩溃/出现内容行
        assertTrue(r.exit() == 0);
    }

}
