package io.nop.code.core.util;

/**
 * N10.3/N12.1：段级 glob 匹配（** 跨任意段、* 段内），无正则转义歧义。
 * 单点实现（plan 42）：引擎与 CLI content 命令共用。
 *
 * <p>批量扫描同一 glob 时先用 {@link #compile(String)} 预编译段模式，
 * 匹配过程直接按字符区间扫描路径，避免每个文件重复拆分 glob/路径及正则分配。</p>
 */
public final class GlobMatcher {
    private GlobMatcher() {
    }

    public static boolean matches(String glob, String path) {
        return compile(glob).matches(path);
    }

    public static Compiled compile(String glob) {
        return new Compiled(glob);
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

    /** 预编译后的段级 glob，可安全复用于多个路径。 */
    public static final class Compiled {
        private final String[] globSegments;
        private final String[][] starParts;
        private final boolean[] doubleStar;

        private Compiled(String glob) {
            this.globSegments = glob.split("/");
            int n = globSegments.length;
            this.starParts = new String[n][];
            this.doubleStar = new boolean[n];
            for (int i = 0; i < n; i++) {
                String seg = globSegments[i];
                doubleStar[i] = seg.equals("**");
                if (!doubleStar[i] && seg.contains("*"))
                    starParts[i] = seg.split("\\*", -1);
            }
        }

        public boolean matches(String path) {
            if (path.isEmpty())
                return GlobMatcher.globSegs(globSegments, 0, new String[]{""}, 0);
            return globSegs(0, path, 0);
        }

        private boolean globSegs(int gi, String path, int pi) {
            while (true) {
                if (gi == globSegments.length)
                    return pi == path.length();
                if (doubleStar[gi]) {
                    if (globSegs(gi + 1, path, pi))
                        return true;
                    int next = pi;
                    while (next < path.length()) {
                        int slash = path.indexOf('/', next);
                        next = slash < 0 ? path.length() : slash + 1;
                        if (globSegs(gi + 1, path, next))
                            return true;
                    }
                    return false;
                }
                if (pi == path.length())
                    return false;
                int slash = path.indexOf('/', pi);
                int segEnd = slash < 0 ? path.length() : slash;
                if (!matchSeg(gi, path, pi, segEnd))
                    return false;
                gi++;
                pi = slash < 0 ? path.length() : slash + 1;
            }
        }

        private boolean matchSeg(int gi, String path, int start, int end) {
            String[] parts = starParts[gi];
            int segLen = end - start;
            if (parts == null)
                return globSegments[gi].length() == segLen
                        && path.regionMatches(start, globSegments[gi], 0, segLen);
            if (segLen < parts[0].length()
                    || !path.regionMatches(start, parts[0], 0, parts[0].length()))
                return false;
            int pos = start + parts[0].length();
            for (int i = 1; i < parts.length - 1; i++) {
                int idx = path.indexOf(parts[i], pos);
                if (idx < 0 || idx + parts[i].length() > end)
                    return false;
                pos = idx + parts[i].length();
            }
            String last = parts[parts.length - 1];
            return segLen - (pos - start) >= last.length()
                    && path.regionMatches(end - last.length(), last, 0, last.length());
        }
    }
}
