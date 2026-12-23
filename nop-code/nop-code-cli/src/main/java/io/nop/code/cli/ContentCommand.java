package io.nop.code.cli;

import io.nop.code.core.util.GlobMatcher;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * N12.1 (plan 42)：内容/资源搜索命令族——M9 验收回灌缺口（nop-code 统一查询面
 * 补齐内容/XML/文档级检索，消除符号族查询在 xdef/xml/docs 类问题上的 grep 退化）。
 *
 * <p>语义：project 目录内即时文件扫描（非索引）；`--glob` 段级过滤（{@link GlobMatcher}
 * 单点实现，与引擎同语义）；默认排除 {@code target/} 与 {@code node_modules/} 段；
 * 超大文件（1 MiB，沿 ProjectAnalyzer 默认阈值）跳过；二进制文件（首 8KB NUL 探测，
 * 新行为）跳过。exit code 沿 CLI 约定（0 成功/空结果，1 失败）。</p>
 */
@Command(name = "content", subcommands = {ContentFindCommand.class},
        description = "Search file contents under a project directory.")
public class ContentCommand {
}
