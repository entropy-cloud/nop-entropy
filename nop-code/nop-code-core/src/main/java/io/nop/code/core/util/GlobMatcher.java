package io.nop.code.core.util;

/**
 * N10.3/N12.1：段级 glob 匹配（** 跨任意段、* 段内），无正则转义歧义。
 * 单点实现（plan 42）：引擎与 CLI content 命令共用。
 */
public final class GlobMatcher {
    private GlobMatcher() {
    }

    public static boolean matches(String glob, String path) {
        return globSegs(glob.split("/"), 0, path.split("/"), 0);
    }

    static boolean globSegs(String[] g, int gi, String[] p, int pi) {
        while (true) {
            if (gi == g.length)
                return pi == p.length;
            if (g[gi].equals("**")) {
                for (int k = pi; k <= p.length; k++) {
                    if (globSegs(g, gi + 1, p, k))
                        return true;
                }
                return false;
            }
            if (pi == p.length)
                return false;
            if (!globSeg(g[gi], p[pi]))
                return false;
            gi++;
            pi++;
        }
    }

    static boolean globSeg(String glob, String seg) {
        if (!glob.contains("*"))
            return glob.equals(seg);
        String[] parts = glob.split("\\*", -1);
        if (!seg.startsWith(parts[0]))
            return false;
        int pos = parts[0].length();
        for (int i = 1; i < parts.length - 1; i++) {
            int idx = seg.indexOf(parts[i], pos);
            if (idx < 0)
                return false;
            pos = idx + parts[i].length();
        }
        return seg.length() - pos >= parts[parts.length - 1].length()
                && seg.endsWith(parts[parts.length - 1]);
    }
}
