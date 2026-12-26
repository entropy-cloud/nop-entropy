package io.nop.code.cli;

import io.nop.api.core.exceptions.NopException;
import io.nop.code.cli.NopCodeCliErrors;
import io.nop.code.core.util.GlobMatcher;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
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
        GlobMatcher.Compiled compiledGlob = glob != null ? GlobMatcher.compile(glob) : null;
        byte[] needle = text.getBytes(StandardCharsets.UTF_8);
        try (Stream<Path> stream = Files.walk(root)) {
            Iterator<Path> it = stream.filter(Files::isRegularFile).iterator();
            while (it.hasNext()) {
                if (items.size() >= max) {
                    truncated = true;
                    break;
                }
                Path p = it.next();
                String rel = root.relativize(p).toString();
                if (!accept(p, rel, compiledGlob))
                    continue;
                collect(p, rel, items, needle);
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
        return accept(p, root.relativize(p).toString(),
                glob != null ? GlobMatcher.compile(glob) : null);
    }

    boolean accept(Path p, String rel, GlobMatcher.Compiled compiledGlob) {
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
        if (compiledGlob != null && !compiledGlob.matches(rel))
            return false;
        return true;
    }

    /** 仅探测前 8KB，避免为二进制判断读取整个文件。 */
    boolean isBinary(Path p) {
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[BINARY_PROBE_BYTES];
            int n = in.readNBytes(buf, 0, BINARY_PROBE_BYTES);
            for (int i = 0; i < n; i++)
                if (buf[i] == 0)
                    return true;
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /** 单遍字节读取：按 UTF-8 字节序列定位命中行，仅对命中行解码构造字符串，
     * 消除整文件双读与全量行解码/分配。@return true 正常；false 读取失败（跳过该文件） */
    boolean collect(Path p, String rel, List<Map<String, Object>> items, byte[] needle) {
        try {
            byte[] bytes = Files.readAllBytes(p);
            int probe = Math.min(bytes.length, BINARY_PROBE_BYTES);
            for (int i = 0; i < probe; i++)
                if (bytes[i] == 0)
                    return true;
            if (indexOfBytes(bytes, 0, bytes.length, needle) < 0)
                return true;

            int len = bytes.length;
            int start = 0;
            int lineNo = 1;
            while (start < len) {
                int end = start;
                while (end < len && bytes[end] != '\n' && bytes[end] != '\r')
                    end++;
                if (indexOfBytes(bytes, start, end, needle) >= 0) {
                    String line = new String(bytes, start, end - start, StandardCharsets.UTF_8);
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("file", rel);
                    item.put("line", lineNo);
                    item.put("content", line);
                    items.add(item);
                }
                if (end == len)
                    break;
                if (bytes[end] == '\r' && end + 1 < len && bytes[end + 1] == '\n')
                    end += 2;
                else
                    end++;
                start = end;
                lineNo++;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    boolean collect(Path root, Path p, List<Map<String, Object>> items) {
        return collect(p, root.relativize(p).toString(), items,
                text.getBytes(StandardCharsets.UTF_8));
    }

    /** 利用 Arrays.mismatch 的向量化比较在字节区间内查找关键词（UTF-8 自同步，
     * 字节级命中与解码后 String.contains 等价；仅在命中行才做 UTF-8 解码）。 */
    private static int indexOfBytes(byte[] bytes, int start, int end, byte[] needle) {
        int n = needle.length;
        if (n == 0)
            return start;
        int last = end - n;
        for (int i = start; i <= last; i++) {
            if (bytes[i] == needle[0]
                    && Arrays.mismatch(bytes, i, i + n, needle, 0, n) < 0)
                return i;
        }
        return -1;
    }
}
