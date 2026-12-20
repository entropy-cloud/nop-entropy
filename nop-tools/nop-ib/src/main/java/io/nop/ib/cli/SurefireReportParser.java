package io.nop.ib.cli;

import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structured Surefire XML &amp; console report parser (DF-10 / ARCH-11 / AR-12).
 *
 * <p>Uses hardened DOM XML parsing (XXE disabled) so {@code <testsuite>}
 * attribute order never breaks summary aggregation and {@code TEST-*.xml}
 * passing suites ({@code failures="0" errors="0"}) are never misclassified as
 * failed classes (the legacy substring check for {@code "Failures: 0"} failed
 * on every XML report). Malformed XML reports emit an explicit warning.
 */
final class SurefireReportParser {

    private static final Pattern SUREFIRE_SUMMARY =
            Pattern.compile("Tests run: (\\d+), Failures: (\\d+), Errors: (\\d+), Skipped: (\\d+)");

    private SurefireReportParser() {
    }

    static List<int[]> extractSummaries(String output) {
        List<int[]> out = new ArrayList<>();
        if (output == null || output.isEmpty())
            return out;
        StringBuilder summaries = new StringBuilder();
        for (String line : output.split("\n")) {
            if (line.contains(" -- in "))
                continue;
            summaries.append(line).append('\n');
        }
        Matcher m = SUREFIRE_SUMMARY.matcher(summaries.toString());
        while (m.find()) {
            out.add(new int[]{
                    Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4))
            });
        }
        return out;
    }

    static int[] surefireReportsSummary(IbModel model, List<String> moduleIds) {
        return surefireReportsSummary(model, moduleIds, null);
    }

    static int[] surefireReportsSummary(IbModel model, List<String> moduleIds, PrintWriter err) {
        int tests = 0, failed = 0, errors = 0, skipped = 0;
        boolean any = false;
        for (String moduleId : moduleIds) {
            IbModule module = model.module(moduleId);
            if (module == null || module.getBasedir() == null)
                continue;
            Path reports = Path.of(model.getRepoRoot()).resolve(module.getBasedir())
                    .resolve("target/surefire-reports");
            if (!Files.isDirectory(reports))
                continue;
            try (var files = Files.list(reports)) {
                for (Path xml : files
                        .filter(p -> p.getFileName().toString().startsWith("TEST-"))
                        .filter(p -> p.getFileName().toString().endsWith(".xml"))
                        .sorted().toList()) {
                    Element root = parseXmlRoot(xml, err);
                    if (root == null || !"testsuite".equals(root.getTagName()))
                        continue;
                    String tAttr = root.getAttribute("tests");
                    if (tAttr == null || tAttr.isEmpty())
                        continue;
                    try {
                        int t = Integer.parseInt(tAttr.trim());
                        int f = parseIntAttr(root, "failures");
                        int e = parseIntAttr(root, "errors");
                        int sk = parseIntAttr(root, "skipped");
                        tests += t;
                        failed += f;
                        errors += e;
                        skipped += sk;
                        any = true;
                    } catch (NumberFormatException ex) {
                        warn(err, "malformed numeric attribute in surefire XML " + xml + ": " + ex);
                    }
                }
            } catch (Exception e) {
                warn(err, "failed to read surefire reports dir " + reports + ": " + e);
            }
        }
        return any ? new int[]{tests, failed, errors, skipped} : null;
    }

    /**
     * Extracts failing class names from {@code target/surefire-reports}.
     * Prefers structured {@code TEST-*.xml} (reading {@code <testcase classname=...>}
     * with {@code <failure>} / {@code <error>} children, falling back to suite
     * {@code name} attribute when failures/errors &gt; 0). Plain {@code TEST-*.txt}
     * reports are only consulted when no XML reports exist in the directory.
     */
    static List<String> failedClassesFromReports(Path reportsDir, PrintWriter err) {
        if (reportsDir == null || !Files.isDirectory(reportsDir))
            return List.of();
        Set<String> failedClasses = new LinkedHashSet<>();
        try (var stream = Files.list(reportsDir)) {
            List<Path> all = stream.sorted().toList();
            List<Path> xmls = new ArrayList<>();
            List<Path> txts = new ArrayList<>();
            for (Path p : all) {
                String name = p.getFileName().toString();
                if (!name.startsWith("TEST-"))
                    continue;
                if (name.endsWith(".xml"))
                    xmls.add(p);
                else if (name.endsWith(".txt"))
                    txts.add(p);
            }
            if (!xmls.isEmpty()) {
                for (Path xml : xmls) {
                    Element root = parseXmlRoot(xml, err);
                    if (root == null || !"testsuite".equals(root.getTagName()))
                        continue;
                    int f = parseIntAttr(root, "failures");
                    int e = parseIntAttr(root, "errors");
                    if (f == 0 && e == 0)
                        continue;
                    NodeList cases = root.getElementsByTagName("testcase");
                    boolean addedCase = false;
                    for (int i = 0; i < cases.getLength(); i++) {
                        if (!(cases.item(i) instanceof Element tc))
                            continue;
                        if (tc.getElementsByTagName("failure").getLength() > 0
                                || tc.getElementsByTagName("error").getLength() > 0) {
                            String cls = tc.getAttribute("classname");
                            if (cls != null && !cls.isBlank()) {
                                failedClasses.add(cls.trim());
                                addedCase = true;
                            }
                        }
                    }
                    if (!addedCase) {
                        String suiteName = root.getAttribute("name");
                        if (suiteName != null && !suiteName.isBlank())
                            failedClasses.add(suiteName.trim());
                    }
                }
            } else {
                for (Path txt : txts) {
                    String text = Files.readString(txt, StandardCharsets.UTF_8);
                    Matcher m = SUREFIRE_SUMMARY.matcher(text);
                    if (m.find() && Integer.parseInt(m.group(2)) == 0 && Integer.parseInt(m.group(3)) == 0)
                        continue;
                    String name = txt.getFileName().toString();
                    String cls = name.replaceAll("^TEST-|\\.txt$", "");
                    if (!cls.isBlank())
                        failedClasses.add(cls);
                }
            }
        } catch (Exception e) {
            warn(err, "failed to scan surefire reports " + reportsDir + ": " + e);
        }
        return new ArrayList<>(failedClasses);
    }

    static String surefireFallbackArgs(IbModule module, List<String> testClasses, Path includesFile) {
        StringBuilder args = new StringBuilder("-pl :" + module.getArtifactId() + " test");
        if (testClasses != null && !testClasses.isEmpty()) {
            if (includesFile != null) {
                args.append(" -Dsurefire.includesFile=")
                        .append(includesFile.toAbsolutePath().toString().replace('\\', '/'));
            } else {
                args.append(" -Dtest=").append(String.join(",", testClasses));
            }
            args.append(" -DfailIfNoSpecifiedTests=false");
        }
        args.append(" -Denforcer.skip=true -Dmaven.build.cache.skipCache=true");
        return args.toString();
    }

    private static Element parseXmlRoot(Path xml, PrintWriter err) {
        try {
            byte[] bytes = Files.readAllBytes(xml);
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            try {
                dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            } catch (Exception e) {
                System.err.println("[nop-ib] warn: parser does not support disallow-doctype-decl: " + e);
            }
            dbf.setXIncludeAware(false);
            dbf.setExpandEntityReferences(false);
            try {
                dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
                dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            } catch (IllegalArgumentException e) {
                System.err.println("[nop-ib] warn: parser rejected external-access restriction: " + e);
            }
            try {
                dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
                dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            } catch (Exception e) {
                System.err.println("[nop-ib] warn: parser does not support external-entity features: " + e);
            }
            DocumentBuilder builder = dbf.newDocumentBuilder();
            builder.setErrorHandler(null);
            Document doc = builder.parse(new ByteArrayInputStream(bytes));
            return doc.getDocumentElement();
        } catch (Exception e) {
            warn(err, "malformed surefire XML " + xml + ": " + e);
            return null;
        }
    }

    private static int parseIntAttr(Element el, String name) {
        String raw = el.getAttribute(name);
        if (raw == null || raw.isEmpty())
            return 0;
        return Integer.parseInt(raw.trim());
    }

    private static void warn(PrintWriter err, String msg) {
        if (err != null)
            err.println("[nop-ib] warn: " + msg);
    }
}
