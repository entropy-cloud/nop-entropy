package io.nop.ib.scope;

import java.util.Locale;
import java.util.Set;

/**
 * Change routing per design 01 §七/§八. Every branch is explicit; the
 * data/model-driven test branch precedes the plain-resource branch (the 01 §七
 * history lesson: wrong branch order produced "compiles green, zero tests run").
 */
public final class ChangeClassifier {

    public enum Kind {
        POM, MAIN_JAVA, TEST_JAVA, GEN_OR_MODEL, TEST_DATA, CONFIG_RESOURCE,
        MAIN_RESOURCE, TEST_RESOURCE, OTHER
    }

    private static final Set<String> XLANG_MODEL_EXT = Set.of(
            "xgen", "xdef", "xmeta", "xbiz", "xwf", "xjob", "xtask", "xlib", "xdsl",
            "xplanet", "xddl", "xenum", "xdict", "xconfig", "xagent", "xmov", "xfull");

    public Kind classify(String relPath, boolean inMainSourceDir, boolean inTestSourceDir,
                         boolean inMainResourceDir, boolean inTestResourceDir) {
        // legacy 5-arg form keeps the historical _gen → GEN_OR_MODEL rule
        // (TestGenProductFastPath pin)
        return classify(relPath, inMainSourceDir, inTestSourceDir, inMainResourceDir,
                inTestResourceDir, null);
    }

    /**
     * plan 2602 companion overload (completes the in-flight ownsBeforeCompileTask
     * routing): a module that owns a before-compile codegen task regenerates its
     * {@code _gen} java itself, so such files classify GEN_OR_MODEL (task rerun +
     * Maven parity); without task ownership the same file is a plain source.
     */
    public Kind classify(String relPath, boolean inMainSourceDir, boolean inTestSourceDir,
                         boolean inMainResourceDir, boolean inTestResourceDir,
                         Boolean moduleOwnsCodeGenTask) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        String name = relPath.substring(relPath.lastIndexOf('/') + 1);

        if (name.equals("pom.xml"))
            return Kind.POM;
        if (lower.endsWith(".java")) {
            // A .java file is a compilation unit only when it lives in a declared
            // source root (or a Maven generated-sources root). Test fixtures under
            // src/test/resources intentionally ship .java files (e.g. duplicate
            // default-package stubs compiled individually by the test that owns
            // them); treating the extension as the source-root authority fed them
            // into one javac invocation, where same-named fixtures collided.
            boolean generatedSource = lower.contains("/target/generated-sources/")
                    || lower.startsWith("target/generated-sources/");
            if (!inMainSourceDir && !inTestSourceDir && !generatedSource) {
                if (inTestResourceDir)
                    return Kind.TEST_RESOURCE;
                if (inMainResourceDir)
                    return Kind.MAIN_RESOURCE;
                return Kind.OTHER;
            }
            boolean genPath = lower.contains("/_gen/") || lower.startsWith("_gen/");
            if (genPath) {
                // task ownership is a tri-state: TRUE → the owning before-compile
                // task regenerates it (GEN_OR_MODEL); FALSE → plain source the
                // module compiles itself (MAIN/TEST, TestGenProductFastPath pin);
                // null (legacy 5-arg) → historical GEN_OR_MODEL rule
                if (moduleOwnsCodeGenTask == null || moduleOwnsCodeGenTask)
                    return Kind.GEN_OR_MODEL;
                return inTestSourceDir ? Kind.TEST_JAVA : Kind.MAIN_JAVA;
            }
            return inTestSourceDir ? Kind.TEST_JAVA : Kind.MAIN_JAVA;
        }
        if (isGenOrModel(lower, name))
            return Kind.GEN_OR_MODEL;
        if (isTestData(lower, name))
            return Kind.TEST_DATA;
        if (isConfigResource(lower, name))
            return Kind.CONFIG_RESOURCE;
        if (inTestResourceDir)
            return Kind.TEST_RESOURCE;
        if (inMainResourceDir)
            return Kind.MAIN_RESOURCE;
        return Kind.OTHER;
    }

    /** design 01 §八 rule set for generated products / XLang models / templates. */
    public static boolean isGenOrModel(String lower, String name) {
        if ((lower.contains("/_gen/") || lower.startsWith("_gen/")))
            return true;
        // 2026-12-14 codegen-freshness companion: Maven generator inputs are
        // generator-owned surfaces, not plain resources — a grammar change must
        // route GEN_OR_MODEL (whole-build Maven parity when the module owns no
        // before-compile task) instead of silently compiling stale generated
        // products. Everything under the antlr4 source directory is a generator
        // input: grammars, imported fragments, token vocab payloads alike.
        if (lower.contains("/src/main/antlr4/"))
            return true;
        if (name.startsWith("gen-") && lower.endsWith(".xgen"))
            return true;
        if (name.startsWith("_") && !name.startsWith("__"))
            return true; // reserved retention file (normative for XLang parse trees)
        // wave 12 fix (latent defect): the dot index used to come from the file
        // NAME but substring from the FULL lower path — for any real repo-relative
        // path the computed "extension" was a garbage suffix, so the XLANG_MODEL_EXT
        // rule never fired outside name-prefix/_-retention matches
        int dot = lower.lastIndexOf('.');
        if (dot >= 0) {
            String ext = lower.substring(dot + 1);
            if (XLANG_MODEL_EXT.contains(ext))
                return true;
            if (ext.equals("xml") && (lower.endsWith(".orm.xml") || lower.endsWith(".xbiz.xml")
                    || lower.endsWith(".beans.xml") || lower.endsWith(".xdsl.xml")))
                return true;
        }
        return false;
    }

    /** design 01 §八 rule set for test data / corpora / expectation files. */
    public static boolean isTestData(String lower, String name) {
        if (lower.contains("/_cases/") || lower.contains("/_vfs/test/"))
            return true;
        return name.startsWith("_") && (lower.endsWith(".md") || lower.endsWith(".yaml")
                || lower.endsWith(".json") || lower.endsWith(".xml") || lower.endsWith(".csv")
                || lower.endsWith(".txt") || lower.endsWith(".snapshot") || lower.endsWith(".snap"));
    }

    /** configuration-class resources: they decide container assembly and codegen. */
    public static boolean isConfigResource(String lower, String name) {
        if (name.equals("bootstrap.yaml") || name.equals("bootstrap.yml") || name.equals("application.yaml"))
            return true;
        if (lower.endsWith(".beans.xml") || lower.endsWith(".service.xml"))
            return true;
        if (lower.contains("meta-inf/services/") || lower.contains("meta-inf/nop/"))
            return true;
        return name.startsWith("log4j") || name.startsWith("logback") || name.equals("logback.xml");
    }
}
