package io.nop.rg.core.glob;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 编译后的单个 glob 模式（rg/globset 兼容语义，plan 2263 钉死）：
 *
 * <ul>
 *   <li>不含 {@code /} 的模式隐式匹配 basename（{@code *.java} 命中任意深度路径）。</li>
 *   <li>含 {@code /} 的模式匹配完整相对路径；单段内 {@code *} 不跨段。</li>
 *   <li>{@code **} 作为独立路径段时可匹配零个或多个段（模式 a、**、b 三段式命中 {@code a/b} 与 {@code a/x/b}）；
 *       尾部 {@code a/**} 要求 a 下至少还有一个段；独立 {@code **} 命中一切。</li>
 *   <li>{@code ?} 匹配单字符；{@code [...]} 字符类支持范围，前导 {@code !} 或 {@code ^} 反转（二者等价）；
 *       {@code \} 转义下一字符。</li>
 *   <li>空模式不匹配任何路径。</li>
 * </ul>
 *
 * <p>通过 {@link #compile(String)} 获取实例：相同 pattern 复用编译产物（ConcurrentHashMap 缓存，
 * 生命周期与进程一致——CLI 场景模式数量有限且只增不减，不做淘汰）。
 *
 * <p>globset-parity roadmap Wave G1（plan 2589）：热路径零中间 String——路径段以
 * {@code (String, from, to)} 区间参与匹配（决策 1/决策 5）；编译期一次性产出
 * {@code String[] components + boolean[] doubleStars} 元数据，热循环不再做
 * {@code "**"} 字符串相等判断；"前导 {@code *} + 纯字面后缀" 形态（如 {@code *.java}）
 * 编译期识别为后缀快路径，basename 区间 {@code regionMatches} 一次判定。
 */
public final class CompiledGlob {
    private static final ConcurrentHashMap<String, CompiledGlob> CACHE = new ConcurrentHashMap<>();

    // "**" 段为 null 占位外的单段通配模式；空模式为长度 0 数组
    private final String[] components;
    private final boolean[] doubleStars; // 与 components 等长，编译期判定
    private final boolean basenameOnly; // 模式不含 '/'
    // 非 null：basenameOnly 且模式为 "前导 '*' + 纯字面后缀"（无其他通配符），如 "*.java"；"*" 对应 ""
    private final String starSuffix;

    private CompiledGlob(String[] components, boolean[] doubleStars, boolean basenameOnly,
                         String starSuffix) {
        this.components = components;
        this.doubleStars = doubleStars;
        this.basenameOnly = basenameOnly;
        this.starSuffix = starSuffix;
    }

    public static CompiledGlob compile(String pattern) {
        return CACHE.computeIfAbsent(pattern, CompiledGlob::doCompile);
    }

    private static CompiledGlob doCompile(String pattern) {
        List<String> parts = splitComponents(pattern);
        boolean basenameOnly = !pattern.contains("/") && !pattern.isEmpty();
        String[] components = parts.toArray(new String[0]);
        boolean[] doubleStars = new boolean[parts.size()];
        for (int i = 0; i < parts.size(); i++) {
            doubleStars[i] = parts.get(i).equals("**");
        }
        String starSuffix = basenameOnly ? detectStarSuffix(pattern) : null;
        return new CompiledGlob(components, doubleStars, basenameOnly, starSuffix);
    }

    /**
     * "前导 '*' + 纯字面后缀"（后缀不含任何通配符/转义符；'*' 可匹配空串故后缀可为完整 basename）。
     * 该形态的 segmentMatches 结果恒等于 basename 以后缀结尾。
     */
    private static String detectStarSuffix(String pattern) {
        if (pattern.isEmpty() || pattern.charAt(0) != '*') {
            return null;
        }
        for (int i = 1; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*' || c == '?' || c == '[' || c == '\\' || c == '{') {
                return null;
            }
        }
        return pattern.substring(1);
    }

    /**
     * 按 '/' 切分为路径段；{@code \} 转义的 '/' 不切分。
     */
    private static List<String> splitComponents(String pattern) {
        List<String> components = new ArrayList<>();
        if (pattern.isEmpty()) {
            return components;
        }
        StringBuilder current = new StringBuilder();
        boolean escaped = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (escaped) {
                current.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                current.append(c); // 保留转义符，段匹配时消费
                escaped = true;
                continue;
            }
            if (c == '/') {
                components.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        components.add(current.toString());
        return components;
    }

    /**
     * 判断相对路径（'/' 分隔）是否命中本模式。热路径零中间 String：basename 以区间参与，
     * 全路径形态用段边界 int[]（每路径一次，替代原 split+substring 列表）。
     */
    public boolean matches(String relativePath) {
        if (components.length == 0) {
            return false; // 空模式不匹配
        }
        int baseStart = relativePath.lastIndexOf('/') + 1;
        if (basenameOnly) {
            if (starSuffix != null) {
                int suffixLen = starSuffix.length();
                return relativePath.length() - baseStart >= suffixLen
                        && relativePath.regionMatches(relativePath.length() - suffixLen,
                        starSuffix, 0, suffixLen);
            }
            return segmentMatches(components[0], relativePath, baseStart, relativePath.length());
        }
        int[] bounds = segmentBounds(relativePath);
        return matchComponents(relativePath, bounds, bounds.length >> 1, 0, 0);
    }

    /**
     * 段边界数组：跳过空段（与原 splitPath 语义一致），每段占相邻两个 int（start,end）。
     */
    private static int[] segmentBounds(String path) {
        int n = path.length();
        int[] b = new int[2 * (countSlashes(path) + 1)];
        int k = 0;
        int start = 0;
        for (int i = 0; i <= n; i++) {
            if (i == n || path.charAt(i) == '/') {
                if (i > start) {
                    b[k++] = start;
                    b[k++] = i;
                }
                start = i + 1;
            }
        }
        return k == b.length ? b : Arrays.copyOf(b, k);
    }

    private static int countSlashes(String path) {
        int count = 0;
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '/') {
                count++;
            }
        }
        return count;
    }

    /**
     * 组件级带回溯匹配：** 段可消耗 0..n 个路径段（尾部 ** 要求至少 1 个），其余段逐一单段匹配。
     */
    private boolean matchComponents(String value, int[] bounds, int segCount, int pi, int si) {
        while (pi < components.length) {
            boolean isLast = pi == components.length - 1;
            if (doubleStars[pi]) {
                if (isLast) {
                    // 尾部 **：要求至少消耗 1 个路径段（rg/globset：a/** 不命中 a 自身）
                    return si < segCount;
                }
                // 中间 **：尝试消耗 0..(n-si) 个路径段（含 0，如 a/**/b 命中 a/b）
                for (int take = 0; take <= segCount - si; take++) {
                    if (matchComponents(value, bounds, segCount, pi + 1, si + take)) {
                        return true;
                    }
                }
                return false;
            }
            if (si >= segCount || !segmentMatches(components[pi], value,
                    bounds[si << 1], bounds[(si << 1) + 1])) {
                return false;
            }
            pi++;
            si++;
        }
        // 模式耗尽：路径也必须耗尽
        return si == segCount;
    }

    /**
     * 单段匹配（整串便捷入口）。
     */
    static boolean segmentMatches(String pat, String value) {
        return segmentMatches(pat, value, 0, value.length());
    }

    /**
     * 单段匹配：两指针贪心 + 星号回溯；? 任意单字符；[...] 字符类；\ 转义。
     * 值以 {@code [from,to)} 区间参与，不产生中间 String。
     */
    static boolean segmentMatches(String pat, String value, int from, int to) {
        int p = 0, v = from;
        int starP = -1, starV = -1; // 最近一个 '*' 的位置与回溯点
        while (v < to) {
            if (p < pat.length()) {
                char pc = pat.charAt(p);
                if (pc == '\\') {
                    // 转义字符：字面匹配下一字符
                    if (p + 1 < pat.length() && pat.charAt(p + 1) == value.charAt(v)) {
                        p += 2;
                        v++;
                        continue;
                    }
                } else if (pc == '*') {
                    starP = p;
                    starV = v;
                    p++; // 先尝试 * 匹配空串
                    continue;
                } else if (pc == '?') {
                    p++;
                    v++;
                    continue;
                } else if (pc == '[') {
                    int close = findClassEnd(pat, p);
                    if (close < 0) {
                        // 未闭合的 '[' 按字面字符处理
                        if (value.charAt(v) == '[') {
                            p++;
                            v++;
                            continue;
                        }
                    } else if (classMatches(pat, p, close, value.charAt(v))) {
                        p = close + 1;
                        v++;
                        continue;
                    }
                } else if (pc == value.charAt(v)) {
                    p++;
                    v++;
                    continue;
                }
            }
            // 失配：回溯到最近的 '*'，让其多吞一个字符
            if (starP >= 0) {
                p = starP + 1;
                starV++;
                v = starV;
            } else {
                return false;
            }
        }
        // 值耗尽：模式剩余部分必须全为 '*'
        while (p < pat.length() && pat.charAt(p) == '*') {
            p++;
        }
        return p == pat.length();
    }

    /**
     * 返回字符类闭合 ']' 的下标（紧随 '[' 或 '!'/'^' 之后的 ']' 视为字面成员），未闭合返回 -1。
     */
    static int findClassEnd(String pat, int start) {
        int i = start + 1;
        if (i < pat.length() && (pat.charAt(i) == '!' || pat.charAt(i) == '^')) {
            i++;
        }
        boolean first = true;
        while (i < pat.length()) {
            char cc = pat.charAt(i);
            if (cc == '\\' && i + 1 < pat.length()) {
                i += 2;
                continue;
            }
            if (cc == ']' && !first) {
                return i;
            }
            first = false;
            i++;
        }
        return -1;
    }

    /**
     * 字符类命中判定：pat[start]=='['，pat[close]==']'；前导 '!' 或 '^' 反转（等价）。
     */
    static boolean classMatches(String pat, int start, int close, char c) {
        int i = start + 1;
        boolean negated = false;
        if (pat.charAt(i) == '!' || pat.charAt(i) == '^') {
            negated = true;
            i++;
        }
        boolean matched = false;
        while (i < close) {
            char lo = pat.charAt(i);
            if (lo == '\\' && i + 1 < close) {
                i++;
                lo = pat.charAt(i);
            }
            if (i + 2 < close && pat.charAt(i + 1) == '-') {
                char hi = pat.charAt(i + 2);
                if (c >= lo && c <= hi) {
                    matched = true;
                }
                i += 3;
            } else {
                if (c == lo) {
                    matched = true;
                }
                i++;
            }
        }
        return matched != negated;
    }
}
