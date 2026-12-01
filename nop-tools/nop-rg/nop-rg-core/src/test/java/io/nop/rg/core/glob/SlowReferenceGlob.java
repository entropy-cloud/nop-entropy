package io.nop.rg.core.glob;

import java.util.ArrayList;
import java.util.List;

/**
 * plan 2589 差分对拍参考实现：globset-parity 优化（roadmap Wave G1–G3）落地前的
 * CompiledGlob 逐语义冻结副本（split + substring + List 组件 + 每次 equals("**")）。
 * 仅测试源集持有，产品代码禁止引用；语义钉死以本类为准，优化类必须与其逐路径一致。
 */
public final class SlowReferenceGlob {
    private final List<String> components;
    private final boolean basenameOnly;

    private SlowReferenceGlob(List<String> components, boolean basenameOnly) {
        this.components = components;
        this.basenameOnly = basenameOnly;
    }

    public static SlowReferenceGlob compile(String pattern) {
        List<String> components = splitComponents(pattern);
        boolean basenameOnly = !pattern.contains("/") && !pattern.isEmpty();
        return new SlowReferenceGlob(components, basenameOnly);
    }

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
                current.append(c);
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

    public boolean matches(String relativePath) {
        if (components.isEmpty()) {
            return false;
        }
        if (basenameOnly) {
            String base = basename(relativePath);
            return segmentMatches(components.get(0), base);
        }
        List<String> pathComponents = splitPath(relativePath);
        return matchComponents(components, 0, pathComponents, 0);
    }

    private static String basename(String path) {
        int idx = path.lastIndexOf('/');
        return idx < 0 ? path : path.substring(idx + 1);
    }

    private static List<String> splitPath(String path) {
        List<String> parts = new ArrayList<>();
        for (String part : path.split("/")) {
            if (!part.isEmpty()) {
                parts.add(part);
            }
        }
        return parts;
    }

    private static boolean matchComponents(List<String> pats, int pi, List<String> paths, int si) {
        while (pi < pats.size()) {
            String pc = pats.get(pi);
            boolean isDoubleStar = pc.equals("**");
            boolean isLast = pi == pats.size() - 1;
            if (isDoubleStar && isLast) {
                return si < paths.size();
            }
            if (isDoubleStar) {
                for (int take = 0; take <= paths.size() - si; take++) {
                    if (matchComponents(pats, pi + 1, paths, si + take)) {
                        return true;
                    }
                }
                return false;
            }
            if (si >= paths.size() || !segmentMatches(pc, paths.get(si))) {
                return false;
            }
            pi++;
            si++;
        }
        return si == paths.size();
    }

    static boolean segmentMatches(String pat, String value) {
        int p = 0, v = 0;
        int starP = -1, starV = -1;
        while (v < value.length()) {
            if (p < pat.length()) {
                char pc = pat.charAt(p);
                if (pc == '\\') {
                    if (p + 1 < pat.length() && pat.charAt(p + 1) == value.charAt(v)) {
                        p += 2;
                        v++;
                        continue;
                    }
                } else if (pc == '*') {
                    starP = p;
                    starV = v;
                    p++;
                    continue;
                } else if (pc == '?') {
                    p++;
                    v++;
                    continue;
                } else if (pc == '[') {
                    int close = findClassEnd(pat, p);
                    if (close < 0) {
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
            if (starP >= 0) {
                p = starP + 1;
                starV++;
                v = starV;
            } else {
                return false;
            }
        }
        while (p < pat.length() && pat.charAt(p) == '*') {
            p++;
        }
        return p == pat.length();
    }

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
