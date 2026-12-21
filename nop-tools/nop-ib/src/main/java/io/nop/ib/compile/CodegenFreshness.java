package io.nop.ib.compile;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.tasks.TaskFingerprint;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 2026-12-14 generator-input freshness gate (upstream root fix for the
 * "stale generated sources compiled by the fast path" defect).
 *
 * <p>History on this file's concern, in three steps:</p>
 * <ol>
 *   <li>2026-11-22 defect 3: generated products under
 *       {@code target/generated-sources} join the fast-path compile source set
 *       (mvn add-source-root parity); a module whose generated sources are
 *       missing entirely delegates to Maven (only Maven owns the generator).</li>
 *   <li>2026-12-04 "antlr-orphan-fix": the delegation condition was hardened
 *       (root-derived source roots; orphan sweep conservatism).</li>
 *   <li>THIS gate closes the remaining hole: generated products PRESENT but
 *       STALE. Editing a grammar ({@code *.g4}) under the antlr4 source dir
 *       (or the plugin
 *       configuration, or upgrading the generator) left the old generated
 *       contexts on disk; the fast path happily compiled them and the build
 *       failed with 找不到符号 on the new grammar rules (coblab
 *       cobol-parser {@code STOP RUN GIVING} merge, 2026-12-14 precedent).
 *       ib has no {@code .g4} change detection: grammars are not java units,
 *       and no {@code nop-ib.tasks.json} was declared, so nothing compared
 *       generator inputs against products.</li>
 * </ol>
 *
 * <p>Judgement model — generator inputs are more than the grammar files
 * (fail-closed direction: anything that can change the output is an input):</p>
 * <ul>
 *   <li>source declarations: every regular file under the plugin's grammar
 *       source directory (antlr4 default {@code src/main/antlr4}, or the
 *       plugin/execution {@code <sourceDirectory>} overrides);</li>
 *   <li>plugin configuration: the normalized text of the plugin-level and
 *       every execution-level {@code <configuration>} subtree, in document
 *       order — {@code listener}/{@code visitor}/{@code libDirectory} flips
 *       change the product set shape;</li>
 *   <li>generator artifacts: the plugin group/artifact/version as declared —
 *       a generator upgrade invalidates products even with unchanged
 *       grammars.</li>
 * </ul>
 *
 * <p>Judgement is THREE-state, not the legacy two-state:</p>
 * <pre>
 *   outputs missing (codegen never ran)      → legacy delegation (unchanged)
 *   inputs fingerprint mismatched/absent     → regenerate BEFORE compiling (new middle state)
 *   inputs fingerprint matched               → fast path as-is
 * </pre>
 *
 * <p>Scope discipline: only plugins whose input closure ib can extract
 * reliably get the fingerprint channel (antlr4-maven-plugin today); every
 * other declared codegen plugin keeps the legacy behaviour verbatim — a
 * conservatively-skipped gate can never turn a stale build green, it only
 * fails to speed it up.</p>
 */
public final class CodegenFreshness {

    /** the one plugin whose input closure is extracted today. */
    public static final String ANTLR4_PLUGIN = "antlr4-maven-plugin";

    /** reserved fingerprint name under target/nop-ib/tasks/ (TaskFingerprint format). */
    public static final String FP_TASK_NAME = "codegen-antlr4";

    private CodegenFreshness() {
    }

    /** Extracted generator-input closure for one module. */
    public record Spec(Path sourceDir, List<Path> inputFiles, String signature,
                       List<ExecConf> executions, String pluginVersion) {
    }

    /**
     * One antlr4-maven-plugin execution's generation parameters, in the mojo's
     * defaults (Antlr4Mojo fields). {@code libDir}/{@code outputDir} are
     * module-basedir-relative; {@code null} libDir = not configured.
     */
    public record ExecConf(List<String> includes, List<String> excludes,
                           String libDir, String outputDir,
                           boolean listener, boolean visitor) {
        static ExecConf ofDefaults() {
            // Antlr4Mojo field defaults: **/*.g4, no excludes/lib, mojo output
            // default = ${project.build.directory}/generated-sources/antlr4,
            // listener=true, visitor=false
            return new ExecConf(List.of("**/*.g4"), List.of(), null,
                    "target/generated-sources/antlr4", true, false);
        }
    }

    /**
     * Extracts the antlr4 generator-input closure from the module pom, or
     * {@code null} when the plugin is absent/undeclared in
     * {@code build/plugins} (pluginManagement alone does not run).
     */
    public static Spec extractAntlr4(IbModule module, IbModel model) {
        if (module.getBasedir() == null)
            return null;
        Path pom = model.resolve(module.getBasedir()).toPath().resolve("pom.xml");
        if (!Files.isRegularFile(pom))
            return null;
        try {
            var dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var doc = dbf.newDocumentBuilder().parse(pom.toFile());
            // review F-nop-ib-part2-04: only direct plugin declarations under
            // build/plugins run codegen — doc.getElementsByTagName("plugin")
            // also matched pluginManagement entries, which never execute and
            // must not produce a Spec (the Javadoc contract above).
            Element pluginsEl = null;
            var build = directChild(doc.getDocumentElement(), "build");
            if (build != null)
                pluginsEl = directChild(build, "plugins");
            if (pluginsEl == null)
                return null;
            var pluginList = directChildren(pluginsEl, "plugin");
            for (Element plugin : pluginList) {
                String artifact = childText(plugin, "artifactId");
                if (!ANTLR4_PLUGIN.equals(artifact))
                    continue;
                String groupId = childText(plugin, "groupId");
                String version = childText(plugin, "version");
                StringBuilder signature = new StringBuilder()
                        .append("plugin=").append(groupId).append(':').append(artifact)
                        .append(':').append(version == null ? "inherited" : version)
                        .append('\n');
                List<String> sourceDirs = new ArrayList<>();
                List<ExecConf> execs = new ArrayList<>();
                // plugin-level configuration, then execution-level, document order
                ExecConf pluginLevel = appendConfig(plugin, signature, sourceDirs, null);
                NodeList executions = plugin.getElementsByTagName("execution");
                for (int e = 0; e < executions.getLength(); e++) {
                    Element exec = (Element) executions.item(e);
                    signature.append("execution=")
                            .append(childText(exec, "id") == null ? "-" : childText(exec, "id"))
                            .append('\n');
                    ExecConf merged = appendConfig(exec, signature, sourceDirs, pluginLevel);
                    execs.add(merged);
                }
                if (execs.isEmpty())
                    execs.add(pluginLevel != null ? pluginLevel : ExecConf.ofDefaults());
                Path basedir = model.resolve(module.getBasedir()).toPath();
                Path sourceDir = sourceDirs.isEmpty()
                        ? basedir.resolve("src/main/antlr4")
                        : basedir.resolve(sourceDirs.get(0)); // first override wins (plugin-level)
                if (!Files.isDirectory(sourceDir))
                    return null; // nothing to generate from: not this gate's concern
                List<Path> inputs = new ArrayList<>();
                try (Stream<Path> stream = Files.walk(sourceDir)) {
                    stream.filter(Files::isRegularFile).sorted().forEach(inputs::add);
                }
                String resolvedVersion = version != null && !version.isBlank()
                        ? version
                        : versionFromParentPoms(pom.getParent());
                return new Spec(sourceDir, List.copyOf(inputs), signature.toString(),
                        List.copyOf(execs), resolvedVersion);
            }
        } catch (Exception e) {
            // unreadable pom → gate cannot judge → stay out of the way (fail-open
            // here is safe: the legacy paths below still handle missing products)
            return null;
        }
        return null;
    }

    /** configuration keys the regenerator replicates; anything else → unsupported. */
    private static final java.util.Set<String> SUPPORTED_CONFIG_KEYS = java.util.Set.of(
            "sourceDirectory", "outputDirectory", "libDirectory", "includes",
            "excludes", "listener", "visitor");

    /**
     * Appends a normalized {@code <configuration>} text; collects
     * sourceDirectory; merges typed config over {@code base} (execution-level
     * overrides plugin-level, mojo field semantics). Returns {@code null} when
     * an unsupported configuration key appears — the caller then keeps legacy
     * behaviour instead of mis-replicating the generator.
     */
    private static ExecConf appendConfig(Element owner, StringBuilder signature,
                                         List<String> sourceDirs, ExecConf base) {
        ExecConf conf = base != null ? base : ExecConf.ofDefaults();
        NodeList configs = owner.getChildNodes();
        for (int i = 0; i < configs.getLength(); i++) {
            Node n = configs.item(i);
            if (!(n instanceof Element el) || !"configuration".equals(el.getTagName()))
                continue;
            for (int k = 0; k < el.getChildNodes().getLength(); k++) {
                Node c = el.getChildNodes().item(k);
                if (!(c instanceof Element key))
                    continue;
                String tag = key.getTagName();
                if (!SUPPORTED_CONFIG_KEYS.contains(tag))
                    return null; // unsupported → fail-closed to the caller
                switch (tag) {
                    case "sourceDirectory" -> {
                        String sd = normalizePath(key.getTextContent());
                        if (!sd.isBlank())
                            sourceDirs.add(sd);
                    }
                    case "libDirectory" ->
                            conf = new ExecConf(conf.includes(), conf.excludes(),
                                    normalizePath(key.getTextContent()), conf.outputDir(),
                                    conf.listener(), conf.visitor());
                    case "outputDirectory" ->
                            conf = new ExecConf(conf.includes(), conf.excludes(), conf.libDir(),
                                    normalizePath(key.getTextContent()), conf.listener(),
                                    conf.visitor());
                    case "includes" -> {
                        List<String> pats = patterns(key);
                        if (!pats.isEmpty())
                            conf = new ExecConf(pats, conf.excludes(), conf.libDir(),
                                    conf.outputDir(), conf.listener(), conf.visitor());
                    }
                    case "excludes" ->
                            conf = new ExecConf(conf.includes(), patterns(key), conf.libDir(),
                                    conf.outputDir(), conf.listener(), conf.visitor());
                    case "listener" ->
                            conf = new ExecConf(conf.includes(), conf.excludes(), conf.libDir(),
                                    conf.outputDir(), Boolean.parseBoolean(key.getTextContent().trim()),
                                    conf.visitor());
                    case "visitor" ->
                            conf = new ExecConf(conf.includes(), conf.excludes(), conf.libDir(),
                                    conf.outputDir(), conf.listener(),
                                    Boolean.parseBoolean(key.getTextContent().trim()));
                    default -> { /* includes handled above */ }
                }
            }
            signature.append(normalize(el.getTextContent())).append('\n');
        }
        return conf;
    }

    private static List<String> patterns(Element listEl) {
        List<String> out = new ArrayList<>();
        NodeList children = listEl.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node c = children.item(i);
            if (c instanceof Element el && (el.getTagName().equals("include")
                    || el.getTagName().equals("exclude")))
                out.add(el.getTextContent().trim());
        }
        return out;
    }

    /**
     * Walks {@code <relativePath>} parent poms (repo-internal only) collecting
     * pluginManagement versions for the antlr4 plugin — the common case where
     * the module pom delegates plugin versions to a parent
     * (coblab-lang-cobol-parser precedent).
     */
    static String versionFromParentPoms(Path pomDir) {
        int depth = 0;
        Path dir = pomDir;
        while (dir != null && depth++ < 8) {
            Path parentPom = dir.resolve("pom.xml");
            if (Files.isRegularFile(parentPom)) {
                try {
                    String text = Files.readString(parentPom, java.nio.charset.StandardCharsets.UTF_8);
                    int i = text.indexOf(ANTLR4_PLUGIN);
                    while (i >= 0) {
                        int versionTag = text.indexOf("<version>", i);
                        int versionEnd = versionTag >= 0
                                ? text.indexOf("</version>", versionTag) : -1;
                        // the version tag must belong to the same plugin block
                        int blockEnd = text.indexOf("</plugin>", i);
                        if (versionTag >= 0 && versionEnd > versionTag
                                && (blockEnd < 0 || versionEnd < blockEnd)) {
                            return text.substring(versionTag + "<version>".length(),
                                    versionEnd).trim();
                        }
                        i = text.indexOf(ANTLR4_PLUGIN, i + 1);
                    }
                } catch (IOException e) {
                    return null;
                }
            }
            if (dir.getParent() == null)
                break;
            dir = dir.getParent();
        }
        return null;
    }

    private static String normalizePath(String p) {
        String out = p.trim()
                .replace("${project.basedir}", "")
                .replace("${basedir}", "");
        while (out.startsWith("/"))
            out = out.substring(1); // property-stripped values are module-relative
        return out;
    }

    private static String normalize(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    /** First direct child element with the given tag, or null. */
    private static Element directChild(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && tag.equals(el.getTagName()))
                return el;
        }
        return null;
    }

    private static List<Element> directChildren(Element parent, String tag) {
        List<Element> out = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && tag.equals(el.getTagName()))
                out.add(el);
        }
        return out;
    }

    private static String childText(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && tag.equals(el.getTagName()))
                return el.getTextContent().trim();
        }
        return null;
    }

    /**
     * SHA-256 over the config signature plus every input file's
     * repo-relative path, size and mtime (TaskRunner.hashInputs conventions).
     */
    public static String inputsHash(Spec spec, Path basedir) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        md.update("#sig:".getBytes(StandardCharsets.UTF_8));
        md.update(spec.signature().getBytes(StandardCharsets.UTF_8));
        for (Path input : spec.inputFiles()) {
            var attrs = Files.readAttributes(input, java.nio.file.attribute.BasicFileAttributes.class);
            md.update(basedir.relativize(input).toString().replace('\\', '/')
                    .getBytes(StandardCharsets.UTF_8));
            md.update((":" + attrs.size() + ":" + attrs.lastModifiedTime().toMillis() + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /**
     * Non-null reason when the gate must regenerate before compiling; null
     * when inputs are fingerprint-fresh (or the module carries no extractable
     * antlr4 closure — legacy behaviour applies).
     */
    public static String staleReason(IbModule module, IbModel model,
                                     List<Path> generatedJavaFiles) {
        Spec spec = extractAntlr4(module, model);
        if (spec == null)
            return null;
        try {
            Path basedir = model.resolve(module.getBasedir()).toPath();
            List<String> outputs = generatedJavaFiles.stream()
                    .map(f -> basedir.relativize(f).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
            TaskFingerprint fp = TaskFingerprint.load(basedir, FP_TASK_NAME);
            if (fp == null)
                return "no stored codegen fingerprint (first gate run)";
            String hash = inputsHash(spec, basedir);
            if (!fp.inputsHash.equals(hash))
                return "generator inputs changed since last generation";
            List<String> current = outputs;
            if (!new java.util.LinkedHashSet<>(fp.outputsPresent).equals(new java.util.LinkedHashSet<>(current)))
                return "generated product set drifted from the fingerprint";
            return null;
        } catch (Exception e) {
            return "codegen freshness check failed: " + e;
        }
    }

    /** Saves the fresh fingerprint after a successful regeneration. */
    public static void saveFingerprint(IbModule module, IbModel model,
                                       List<Path> generatedJavaFiles) {
        try {
            Spec spec = extractAntlr4(module, model);
            if (spec == null)
                return;
            Path basedir = model.resolve(module.getBasedir()).toPath();
            List<String> outputs = generatedJavaFiles.stream()
                    .map(f -> basedir.relativize(f).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
            new TaskFingerprint(inputsHash(spec, basedir), outputs)
                    .save(basedir, FP_TASK_NAME);
        } catch (Exception e) {
            // fingerprint save failure must never fail the build; next run pays
            // one extra regeneration
            System.err.println("[nop-ib] warn: codegen fingerprint save failed: " + e);
        }
    }

    /** Test/inspection helper: spec + hash + stored fp state in one map. */
    public static Map<String, Object> inspect(IbModule module, IbModel model) {
        Map<String, Object> out = new LinkedHashMap<>();
        Spec spec = extractAntlr4(module, model);
        if (spec == null)
            return out;
        Path basedir = model.resolve(module.getBasedir()).toPath();
        out.put("sourceDir", basedir.relativize(spec.sourceDir()).toString());
        out.put("inputCount", spec.inputFiles().size());
        try {
            out.put("inputsHash", inputsHash(spec, basedir));
        } catch (IOException | UncheckedIOException e) {
            out.put("inputsHash", "error: " + e);
        }
        return out;
    }
}
