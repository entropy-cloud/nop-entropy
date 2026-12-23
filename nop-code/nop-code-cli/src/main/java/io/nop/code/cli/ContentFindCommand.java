package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.code.cli.NopCodeCliErrors;
import io.nop.code.core.util.GlobMatcher;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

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
 * N12.1 (plan 42): `content find --project <dir> --text <kw> [--glob <seg-glob>]
 * [--ext <extList>] [--max N] [--format json|text]`。
 *
 * <p>project 目录内即时内容扫描：段级 glob 过滤（{@link GlobMatcher} 单点语义）、
 * 扩展名白名单、默认排除 {@code target/}、{@code node_modules/} 段；超大文件
 * （1 MiB，沿 ProjectAnalyzer 默认阈值）与二进制文件（首 8KB NUL 探测）跳过。
 * 输出 file/line/content 结构化结果，`--max` 截断并带 truncated 标记。</p>
 */
@Command(name = "find", description = "Find text occurrences in project files.")
public class ContentFindCommand implements Runnable {

    static final int DEFAULT_MAX = 50;
    static final long MAX_FILE_SIZE_BYTES = 1024L * 1024L;
    static final int BINARY_PROBE_BYTES = 8192;
    static final String[] DEFAULT_EXCLUDED_SEGMENTS = {"target", "node_modules"};

    @Spec
    CommandLine.Model.CommandSpec spec;

    @Option(names = {"--project"}, paramLabel = "<dir>", required = true,
            description = "Project directory to search.")
    String project;

    @Option(names = {"--text"}, paramLabel = "<kw>", required = true,
            description = "Text keyword to find.")
    String text;

    @Option(names = {"--glob"}, paramLabel = "<seg-glob>",
            description = "Segment glob filter for relative paths (e.g. '**/*.xmeta', 'docs/**').")
    String glob;

    @Option(names = {"--ext"}, paramLabel = "<extList>", split = ",",
            description = "Extension whitelist, e.g. '.xml,.xmeta,.md'.")
    List<String> exts;

    @Option(names = {"--max"}, defaultValue = "50",
            description = "Max results (default: 50).")
    int max;

    @Option(names = {"--format"}, defaultValue = "json",
            description = "json | text (default: json).")
    String format;

    @Override
    public void run() {
        Path root = CliCommandSupport.resolveProjectPath(spec, project);
        List<Map<String, Object>> items = new ArrayList<>();
        boolean truncated = false;
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path p : stream.filter(Files::isRegularFile).toArray(Path[]::new)) {
                if (items.size() >= max) {
                    truncated = true;
                    break;
                }
                if (!accept(root, p))
                    continue;
                if (!collect(root, p, items) && items.size() >= max) {
                    truncated = true;
                    break;
                }
            }
        } catch (java.io.IOException e) {
            // walk 读取失败 → NopException 经异常处理器映射 exit 1（非静默）
            throw new NopException(NopCodeCliErrors.ERR_CLI_PROJECT_NOT_FOUND, e)
                    .param("path", root.toString());
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command", "content find");
        payload.put("text", text);
        payload.put("count", items.size());
        payload.put("truncated", truncated);
        payload.put("items", items);
        if ("text".equalsIgnoreCase(format)) {
            java.io.PrintWriter out = spec.commandLine().getOut();
            for (Map<String, Object> item : items)
                out.println(item.get("file") + ":" + item.get("line") + ":" + item.get("content"));
            if (truncated)
                out.println("(truncated)");
        } else {
            CliCommandSupport.writePayload(spec, payload);
        }
    }

    boolean accept(Path root, Path p) {
        String rel = root.relativize(p).toString();
        for (String seg : DEFAULT_EXCLUDED_SEGMENTS) {
            if (rel.startsWith(seg + "/") || rel.contains("/" + seg + "/"))
                return false;
        }
        try {
            if (Files.size(p) > MAX_FILE_SIZE_BYTES)
                return false;
        } catch (Exception e) {
            return false;
        }
        String name = p.getFileName().toString();
        if (exts != null && !exts.isEmpty()) {
            boolean ok = false;
            for (String ext : exts) {
                String e = ext.startsWith(".") ? ext : "." + ext;
                if (name.endsWith(e)) {
                    ok = true;
                    break;
                }
            }
            if (!ok)
                return false;
        }
        if (glob != null && !GlobMatcher.matches(glob, rel))
            return false;
        return !isBinary(p);
    }

    boolean isBinary(Path p) {
        try {
            byte[] bytes = Files.readAllBytes(p);
            int n = Math.min(bytes.length, BINARY_PROBE_BYTES);
            for (int i = 0; i < n; i++)
                if (bytes[i] == 0)
                    return true;
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /** @return true 正常；false 读取失败（跳过该文件） */
    boolean collect(Path root, Path p, List<Map<String, Object>> items) {
        try {
            List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).contains(text)) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("file", root.relativize(p).toString());
                    item.put("line", i + 1);
                    item.put("content", lines.get(i));
                    items.add(item);
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
