package io.nop.rg.core.glob;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * glob 集合级正/负规则匹配（rg {@code -g} 语义，plan 2263 钉死）：
 *
 * <ul>
 *   <li>包含正则（非 {@code !} 前缀）时：任一正则命中且无负则命中 → 保留。</li>
 *   <li>仅负则时：全集减去负则命中（对齐 rg 单独使用排除 glob 的行为）。</li>
 *   <li>空集合：保留全部（等价无过滤）。</li>
 * </ul>
 *
 * <p>Wave 5 item 20（roadmap，plan 2574 Phase D）：编译期按模式形态分派策略。globset-parity
 * roadmap Wave G1–G3（plan 2589，决策 1–6）：
 *
 * <ul>
 *   <li>每路径一次准备 basename / 末段区间偏移，全部策略共享，热路径零 substring/split（Candidate 式）；</li>
 *   <li>前导 {@code **} 且末段无 '/' 的模式分解：{@code **} 前缀 + {@code *.ext} → 递归扩展名集、
 *       {@code **} 前缀 + 字面量 → 递归字面 basename 集、其余 → 末段单段区间匹配；</li>
 *   <li>扩展名集走候选 ext 单次哈希查找；</li>
 *   <li>SLOW 模式尾部字面量扩展名作必要条件预滤（构造上无假阴性）；</li>
 *   <li>字面量集合带长度位掩码预滤。</li>
 * </ul>
 *
 * <p>快路径语义与全 SLOW 参考实现逐路径一致（分类单测 + 差分对拍 fuzz 钉死，参考实现驻留测试源集），
 * include/exclude 语义与优先级不变。末段（最后非空段）与 basename 的区分仅在路径含尾部/连续
 * '/' 时出现，两套集合各自使用与原慢路径一致的区间，保证逐路径等价。
 */
public class GlobMatcher {
    private static final GlobMatcher ACCEPT_ALL =
            new GlobMatcher(new GlobRuleSet(), new GlobRuleSet());

    private final GlobRuleSet includes;
    private final GlobRuleSet excludes;

    private GlobMatcher(GlobRuleSet includes, GlobRuleSet excludes) {
        this.includes = includes;
        this.excludes = excludes;
    }

    public static GlobMatcher acceptAll() {
        return ACCEPT_ALL;
    }

    /**
     * 从 {@code -g} 风格规则列表构造：{@code !} 前缀为排除规则，其余为包含规则。
     */
    public static GlobMatcher of(List<String> globs) {
        GlobRuleSet includes = new GlobRuleSet();
        GlobRuleSet excludes = new GlobRuleSet();
        for (String glob : globs) {
            if (glob.isEmpty()) {
                continue; // 空规则不构成任何匹配语义，跳过（rg 对空 glob 同样忽略）
            }
            boolean exclude = glob.startsWith("!");
            String pattern = exclude ? glob.substring(1) : glob;
            Classification cls = classify(pattern);
            if (exclude) {
                excludes.add(cls, pattern);
            } else {
                includes.add(cls, pattern);
            }
        }
        includes.seal();
        excludes.seal();
        return new GlobMatcher(includes, excludes);
    }

    /**
     * 判断相对路径是否被本规则集合保留。
     */
    public boolean accept(String relativePath) {
        if (excludes.matchesAny(relativePath)) {
            return false;
        }
        if (!includes.hasRules()) {
            return true; // 无正则（含仅负则/空集合）：全集减负则
        }
        return includes.matchesAny(relativePath);
    }

    public boolean excluded(String relativePath) {
        return excludes.matchesAny(relativePath);
    }

    // ---- 编译期策略分类（Wave 5 item 20；Wave G2 扩展前导 **/ 分解）----

    enum Kind {EXTENSION, LITERAL_BASENAME, LITERAL_PATH, RECURSIVE_EXTENSION,
        RECURSIVE_LITERAL_BASENAME, RECURSIVE_SEGMENT, SLOW}

    record Classification(Kind kind) {
    }

    /**
     * 模式形态分类（同包测试接缝）：
     * <ul>
     * <li>{@code *.<suffix>}（'*' + 以 '.' 开头的无通配符后缀，且不含 '/'）→ EXTENSION；</li>
     * <li>前导 {@code **} 且 REST（不含 '/'，非空且非 {@code **}）为 {@code *.ext} → RECURSIVE_EXTENSION；</li>
     * <li>前导 {@code **} 且 REST 无通配符 → RECURSIVE_LITERAL_BASENAME；</li>
     * <li>前导 {@code **} 且 REST 含通配符 → RECURSIVE_SEGMENT（末段单段匹配）；</li>
     * <li>无任何通配符/转义且不含 '/' → LITERAL_BASENAME；</li>
     * <li>无任何通配符/转义且含 '/' → LITERAL_PATH；</li>
     * <li>其余 → SLOW。</li>
     * </ul>
     */
    static Classification classify(String pattern) {
        if (pattern.startsWith("**/")) {
            String rest = pattern.substring(3);
            if (!rest.isEmpty() && !rest.equals("**") && rest.indexOf('/') < 0) {
                if (isExtensionForm(rest)) {
                    return new Classification(Kind.RECURSIVE_EXTENSION);
                }
                if (!containsWildcard(rest, 0)) {
                    return new Classification(Kind.RECURSIVE_LITERAL_BASENAME);
                }
                return new Classification(Kind.RECURSIVE_SEGMENT);
            }
        }
        if (isExtensionForm(pattern) && !pattern.contains("/")) {
            return new Classification(Kind.EXTENSION);
        }
        boolean hasSlash = pattern.indexOf('/') >= 0;
        if (!containsWildcard(pattern, 0)) {
            return new Classification(hasSlash ? Kind.LITERAL_PATH : Kind.LITERAL_BASENAME);
        }
        return new Classification(Kind.SLOW);
    }

    /**
     * {@code *.<suffix>} 形态：'*' 开头、第二字符 '.'、其余无通配符/转义（'*' 之后）。
     */
    private static boolean isExtensionForm(String s) {
        return s.length() > 1 && s.charAt(0) == '*' && s.charAt(1) == '.'
                && !containsWildcard(s, 1);
    }

    /**
     * 自 from 起是否含通配符/转义字符（* ? [ \ {——brace 为字面量但形态罕见，归 SLOW 保守处理）。
     */
    private static boolean containsWildcard(String s, int from) {
        for (int i = Math.max(0, from); i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '*' || c == '?' || c == '[' || c == '\\' || c == '{') {
                return true;
            }
        }
        return false;
    }

    /**
     * SLOW 模式的尾部字面量扩展名（决策 4）：自右向左收集无通配符字面 run，run 含 '.'
     * 且 '.' 后非空时返回 {@code ".ext"}，否则 null。该扩展名命中是完整匹配的必要非充分条件。
     */
    private static String requiredExtension(String pattern) {
        int i = pattern.length() - 1;
        while (i >= 0) {
            char c = pattern.charAt(i);
            // F-part5-06: ']' 跳回配对的 '['——字符类作为整体不参与字面 run，
            // 否则 a.[b.c] 会派生出假阴性必要条件 ".c]"。
            if (c == ']') {
                int bracket = pattern.lastIndexOf('[', i);
                if (bracket < 0) {
                    break; // 未配对的 ']' 按字面量处理，维持原行为
                }
                i = bracket;
            }
            if (c == '*' || c == '?' || c == '[' || c == '{' || c == '\\' || c == '/') {
                break;
            }
            i--;
        }
        int end = pattern.length();
        int dot = -1;
        for (int j = i + 1; j < end; j++) {
            if (pattern.charAt(j) == '.') {
                dot = j;
            }
        }
        if (dot < 0 || dot == end - 1) {
            return null;
        }
        return pattern.substring(dot);
    }

    /**
     * 单侧规则集（include 或 exclude）：编译产物 + 快路径集合 + 长度位掩码。
     */
    private static final class GlobRuleSet {
        private static final String[] EMPTY_STRINGS = {};

        final Set<String> extensions = new HashSet<>();
        final Set<String> recursiveExtensions = new HashSet<>();
        // 多点扩展名（如 ".tar.gz"）：候选 ext（末 '.' 起）≠ 完整后缀，不能走哈希查找，
        // seal() 时拆出，用区间 endsWith（语义与原 endsWith 循环逐例一致）
        private String[] multiDotExtensions = EMPTY_STRINGS;
        private String[] multiDotRecursiveExtensions = EMPTY_STRINGS;
        final Set<String> literalBasenames = new HashSet<>();
        final Set<String> recursiveLiteralBasenames = new HashSet<>();
        final Set<String> literalPaths = new HashSet<>();
        final List<String> segmentPatterns = new ArrayList<>(); // **/REST（REST 含通配符）的 REST
        final List<CompiledGlob> slowGlobs = new ArrayList<>();
        final List<String> slowRequiredExts = new ArrayList<>(); // 与 slowGlobs 对齐，可为 null
        long literalBasenameMask; // 字面量 basename 集长度位掩码（决策 6）
        long literalPathMask;
        private String[] segmentPatternsArray = EMPTY_STRINGS;
        private CompiledGlob[] slowGlobsArray = {};
        private String[] slowRequiredExtsArray = EMPTY_STRINGS;

        boolean hasRules() {
            return !extensions.isEmpty() || !recursiveExtensions.isEmpty()
                    || !literalBasenames.isEmpty() || !recursiveLiteralBasenames.isEmpty()
                    || !literalPaths.isEmpty() || segmentPatternsArray.length > 0
                    || slowGlobsArray.length > 0;
        }

        void add(Classification cls, String pattern) {
            switch (cls.kind()) {
                case EXTENSION -> extensions.add(pattern.substring(1)); // '*' 之后的 ".ext" 后缀
                case LITERAL_BASENAME -> literalBasenames.add(pattern);
                case LITERAL_PATH -> literalPaths.add(pattern);
                case RECURSIVE_EXTENSION -> recursiveExtensions.add(pattern.substring(4));
                case RECURSIVE_LITERAL_BASENAME -> recursiveLiteralBasenames.add(pattern.substring(3));
                case RECURSIVE_SEGMENT -> segmentPatterns.add(pattern.substring(3));
                case SLOW -> {
                    slowGlobs.add(CompiledGlob.compile(pattern));
                    slowRequiredExts.add(requiredExtension(pattern));
                }
            }
        }

        /**
         * 构造完成后固化数组形态（热路径无 List 装箱/接口分发）。
         */
        void seal() {
            multiDotExtensions = splitMultiDot(extensions);
            multiDotRecursiveExtensions = splitMultiDot(recursiveExtensions);
            segmentPatternsArray = segmentPatterns.toArray(new String[0]);
            slowGlobsArray = slowGlobs.toArray(new CompiledGlob[0]);
            slowRequiredExtsArray = slowRequiredExts.toArray(new String[0]);
            for (String s : literalBasenames) {
                literalBasenameMask |= 1L << (s.length() & 63);
            }
            for (String s : literalPaths) {
                literalPathMask |= 1L << (s.length() & 63);
            }
        }

        /**
         * 任一规则命中即 true。热路径只做索引运算与必要的少量哈希查找。
         */
        boolean matchesAny(String path) {
            int len = path.length();
            int baseStart = path.lastIndexOf('/') + 1;

            // 末段（最后非空段）区间：与慢路径"空段跳过"语义一致；常规路径与 basename 区间重合
            int lastEnd = -1;
            int lastStart = -1;
            boolean needLast = !recursiveExtensions.isEmpty()
                    || !recursiveLiteralBasenames.isEmpty()
                    || segmentPatternsArray.length > 0 || hasSlowWithRequiredExt();
            if (needLast) {
                lastEnd = len;
                while (lastEnd > 0 && path.charAt(lastEnd - 1) == '/') {
                    lastEnd--;
                }
                if (lastEnd > 0) {
                    lastStart = path.lastIndexOf('/', lastEnd - 1) + 1;
                }
            }

            // 扩展名集：单点后缀走候选 ext（末 '.' 起，含前导 '.'）单次哈希查找（决策 3）；
            // 多点后缀（如 .tar.gz）走区间 endsWith。'*' 匹配空串语义 ⇒ basename 恰为 ".ext" 同样命中。
            if (!extensions.isEmpty() || !recursiveExtensions.isEmpty()) {
                String ext = candidateExt(path, baseStart, len);
                if (ext != null && extensions.contains(ext)) {
                    return true;
                }
                for (String mExt : multiDotExtensions) {
                    if (regionEndsWith(path, len, mExt)) {
                        return true;
                    }
                }
                if (lastEnd > 0 && !recursiveExtensions.isEmpty()) {
                    if (ext != null && lastStart == baseStart && lastEnd == len) {
                        if (recursiveExtensions.contains(ext)) {
                            return true;
                        }
                    } else if (recursiveExtensions.contains(candidateExt(path, lastStart, lastEnd))) {
                        return true;
                    }
                    for (String mExt : multiDotRecursiveExtensions) {
                        if (regionEndsWith(path, lastEnd, mExt)) {
                            return true;
                        }
                    }
                }
            }

            if (!recursiveLiteralBasenames.isEmpty() && lastEnd > 0) {
                String seg;
                if (lastStart == baseStart && lastEnd == len) {
                    seg = path.substring(baseStart);
                } else {
                    seg = path.substring(lastStart, lastEnd);
                }
                if (recursiveLiteralBasenames.contains(seg)) {
                    return true;
                }
            }

            if (!literalBasenames.isEmpty()) {
                int blen = len - baseStart;
                if ((literalBasenameMask & (1L << (blen & 63))) != 0
                        && literalBasenames.contains(path.substring(baseStart))) {
                    return true;
                }
            }

            if (!literalPaths.isEmpty()
                    && (literalPathMask & (1L << (len & 63))) != 0
                    && literalPaths.contains(path)) {
                return true;
            }

            for (String segPattern : segmentPatternsArray) {
                if (lastEnd > 0 && CompiledGlob.segmentMatches(segPattern, path, lastStart, lastEnd)) {
                    return true;
                }
            }

            // SLOW：尾部字面量扩展名预滤（必要非充分，决策 4）
            int n = slowGlobsArray.length;
            if (n > 0) {
                String lastExt = null;
                boolean lastExtComputed = false;
                for (int i = 0; i < n; i++) {
                    String req = slowRequiredExtsArray[i];
                    if (req != null) {
                        if (!lastExtComputed) {
                            lastExt = lastEnd > 0 ? candidateExt(path, lastStart, lastEnd) : null;
                            lastExtComputed = true;
                        }
                        if (!req.equals(lastExt)) {
                            continue;
                        }
                    }
                    if (slowGlobsArray[i].matches(path)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean hasSlowWithRequiredExt() {
            for (String req : slowRequiredExts) {
                if (req != null) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 拆出多点扩展名（'.' 之后仍含 '.'），余下的留在原集走候选 ext 哈希查找。
         */
        private static String[] splitMultiDot(Set<String> exts) {
            List<String> multiDot = new ArrayList<>();
            for (String ext : exts) {
                if (ext.indexOf('.', 1) >= 0) {
                    multiDot.add(ext);
                }
            }
            return multiDot.toArray(new String[0]);
        }

        /**
         * 路径区间 [0,end) 以 ext 结尾（无 substring 的 endsWith）。
         */
        private static boolean regionEndsWith(String path, int end, String ext) {
            int s = end - ext.length();
            return s >= 0 && path.regionMatches(s, ext, 0, ext.length());
        }

        /**
         * 区间 [from,to) 内自最后一个 '.' 起的候选 ext（含 '.'）；无 '.' 返回 null。
         */
        private static String candidateExt(String path, int from, int to) {
            int dot = -1;
            for (int i = from; i < to; i++) {
                if (path.charAt(i) == '.') {
                    dot = i;
                }
            }
            return dot < 0 ? null : path.substring(dot, to);
        }
    }
}
