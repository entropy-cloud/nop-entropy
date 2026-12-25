package io.nop.artifactpatch.core.creator;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.json.CanonicalJson;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Create-side strategy configuration (design §6.4). JSON shape:
 *
 * <pre>{@code
 * { "default": {"strategy": "auto", "delete": "allow"},
 *   "rules": [ {"match": "BOOT-INF/lib/*.jar", "strategy": "nested"} ] }
 * }</pre>
 *
 * Rules are evaluated in order over the entry path (glob: {@code **} crosses
 * {@code /}, {@code *} and {@code ?} stay within one segment); the last
 * matching rule wins, otherwise the default applies (implicit default is
 * {@code auto}/{@code allow}). Unknown fields, unknown strategy/delete values
 * and malformed JSON are rejected with {@code NAP-STRATEGY-INVALID}. The
 * config never enters the patch and apply never reads it — the emitted op
 * forms are self-describing.
 *
 * Adjudication (plan 2669 Phase 4): {@code strategy: replace-all} may only be
 * pinned for the artifact root, expressed with the empty match pattern
 * {@code ""}; a replace-all rule matching any inner entry path is a
 * {@code NAP-POLICY-VIOLATION}.
 */
public final class StrategyConfig {
    public enum Strategy { AUTO, NESTED, REPLACE, REPLACE_ALL }

    public enum Delete { ALLOW, DENY }

    /** Effective policy for one path. */
    public record Policy(Strategy strategy, Delete delete) {
    }

    private record Rule(String match, Strategy strategy, Delete delete) {
    }

    private static final Set<String> ROOT_KEYS = Set.of("default", "rules");
    private static final Set<String> ENTRY_KEYS = Set.of("match", "strategy", "delete");

    private final Policy defaultPolicy;
    private final List<Rule> rules;

    private StrategyConfig(Policy defaultPolicy, List<Rule> rules) {
        this.defaultPolicy = defaultPolicy;
        this.rules = rules;
    }

    public static StrategyConfig load(Path file) throws java.io.IOException {
        try (java.io.InputStream in = Files.newInputStream(file)) {
            return parse(ArtifactPatchContainerReader.readBounded(in, io.nop.artifactpatch.core.Limits.MAX_MANIFEST_BYTES, file.toString()));
        }
    }

    @SuppressWarnings("unchecked")
    public static StrategyConfig parse(byte[] bytes) {
        Object root;
        try {
            root = CanonicalJson.parse(bytes);
        } catch (ArtifactPatchException e) {
            throw new ArtifactPatchException(ArtifactPatchErrors.STRATEGY_INVALID,
                    "strategy config is not valid JSON: " + e.getMessage(), e);
        }
        if (!(root instanceof Map))
            throw invalid("strategy config must be a JSON object");
        Policy def = new Policy(Strategy.AUTO, Delete.ALLOW);
        List<Rule> rules = new ArrayList<>();
        for (Map.Entry<String, Object> e : ((Map<String, Object>) root).entrySet()) {
            if (!ROOT_KEYS.contains(e.getKey()))
                throw invalid("unknown field in strategy config").param("field", e.getKey());
            if ("default".equals(e.getKey())) {
                if (!(e.getValue() instanceof Map))
                    throw invalid("default must be a JSON object");
                Entry parsed = parseEntry((Map<String, Object>) e.getValue(), false);
                def = new Policy(parsed.strategy(), parsed.delete());
            } else {
                if (!(e.getValue() instanceof List))
                    throw invalid("rules must be a JSON array");
                int i = 0;
                for (Object o : (List<Object>) e.getValue()) {
                    if (!(o instanceof Map))
                        throw invalid("rule must be a JSON object").param("index", (long) i);
                    Map<String, Object> m = (Map<String, Object>) o;
                    if (!m.containsKey("match"))
                        throw invalid("rule is missing its match glob")
                                .param("index", (long) i);
                    Entry parsed = parseEntry(m, true);
                    rules.add(new Rule((String) m.get("match"), parsed.strategy(),
                            parsed.delete()));
                    i++;
                }
            }
        }
        // compile eagerly so bad globs fail at load time, not at first use
        for (Rule r : rules)
            glob(r.match());
        return new StrategyConfig(def, List.copyOf(rules));
    }

    private record Entry(Strategy strategy, Delete delete, boolean hasStrategy,
            boolean hasDelete) {
    }

    @SuppressWarnings("unchecked")
    private static Entry parseEntry(Map<String, Object> m, boolean rule) {
        for (String k : m.keySet())
            if (!ENTRY_KEYS.contains(k))
                throw invalid("unknown field in strategy config "
                        + (rule ? "rule" : "default")).param("field", k);
        if (!rule && m.containsKey("match"))
            throw invalid("default must not carry a match glob").param("field", "match");
        Strategy s = Strategy.AUTO;
        boolean hasStrategy = false;
        if (m.containsKey("strategy")) {
            s = parseStrategy(str(m.get("strategy")));
            hasStrategy = true;
        }
        Delete d = Delete.ALLOW;
        boolean hasDelete = false;
        if (m.containsKey("delete")) {
            d = parseDelete(str(m.get("delete")));
            hasDelete = true;
        }
        return new Entry(s, d, hasStrategy, hasDelete);
    }

    private static String str(Object v) {
        if (!(v instanceof String s))
            throw invalid("strategy config string field must be a string");
        return s;
    }

    private static Strategy parseStrategy(String v) {
        return switch (v) {
            case "auto" -> Strategy.AUTO;
            case "nested" -> Strategy.NESTED;
            case "replace" -> Strategy.REPLACE;
            case "replace-all" -> Strategy.REPLACE_ALL;
            default -> throw invalid("unknown strategy value").param("value", v);
        };
    }

    private static Delete parseDelete(String v) {
        return switch (v) {
            case "allow" -> Delete.ALLOW;
            case "deny" -> Delete.DENY;
            default -> throw invalid("unknown delete value").param("value", v);
        };
    }

    private static ArtifactPatchException invalid(String msg) {
        return new ArtifactPatchException(ArtifactPatchErrors.STRATEGY_INVALID, msg);
    }

    /** Resolves the effective policy: default first, then rules, last match wins. */
    public Policy resolve(String path) {
        Strategy s = defaultPolicy.strategy();
        Delete d = defaultPolicy.delete();
        for (Rule r : rules) {
            if (glob(r.match()).matcher(path).matches()) {
                if (r.strategy() != null)
                    s = r.strategy();
                if (r.delete() != null)
                    d = r.delete();
            }
        }
        return new Policy(s, d);
    }

    public Strategy strategyFor(String path) {
        return resolve(path).strategy();
    }

    public Delete deleteFor(String path) {
        return resolve(path).delete();
    }

    private static final Map<String, Pattern> GLOB_CACHE = new LinkedHashMap<>();

    /** Glob → regex: {@code **} crosses {@code /}; {@code *} and {@code ?} do not. */
    private static Pattern glob(String pattern) {
        synchronized (GLOB_CACHE) {
            Pattern p = GLOB_CACHE.get(pattern);
            if (p != null)
                return p;
            StringBuilder re = new StringBuilder();
            for (int i = 0; i < pattern.length(); i++) {
                char c = pattern.charAt(i);
                if (c == '*') {
                    if (i + 1 < pattern.length() && pattern.charAt(i + 1) == '*') {
                        re.append(".*");
                        i++;
                    } else {
                        re.append("[^/]*");
                    }
                } else if (c == '?') {
                    re.append("[^/]");
                } else {
                    re.append(Pattern.quote(String.valueOf(c)));
                }
            }
            p = Pattern.compile(re.toString());
            GLOB_CACHE.put(pattern, p);
            return p;
        }
    }
}
