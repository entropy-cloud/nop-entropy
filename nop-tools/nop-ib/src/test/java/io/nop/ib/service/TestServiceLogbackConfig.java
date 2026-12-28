package io.nop.ib.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2698 (WI-IB1) pins for the shipped service logback template
 * ({@code nop-tools/nop-ib/bin/logback-service.xml}) and the System.err
 * routing decision (correction C-8, option b):
 *
 * <ul>
 *   <li>the template is a real file (not a package-ib.sh heredoc) and is
 *       well-formed XML;</li>
 *   <li>root routes to a RollingFileAppender only (100MB × 5 gz,
 *       totalSizeCap 500MB) — nop-ib.log size is bounded by logback,
 *       independent of restart timing;</li>
 *   <li>start.sh redirects stdout to /dev/null (no nohup.out, no
 *       double-capture) and keeps raw System.err (watchdog kill lines +
 *       thread dumps) in a separate bounded {@code nop-ib.err.log}.</li>
 * </ul>
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestServiceLogbackConfig {

    private Path template() {
        Path p = locate("bin", "logback-service.xml");
        assertNotNull(p, "shipped template nop-tools/nop-ib/bin/logback-service.xml must exist");
        return p;
    }

    static Path locate(String first, String... more) {
        Path cur = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 4; i++) {
            Path candidate = cur;
            Path resolved = candidate.resolve(first);
            for (String m : more)
                resolved = resolved.resolve(m);
            if (Files.isRegularFile(resolved))
                return resolved;
            cur = cur.getParent();
            if (cur == null)
                break;
        }
        return null;
    }

    static Path packagingScript() {
        Path p = locate("bin", "package-ib.sh");
        assertNotNull(p, "bin/package-ib.sh must exist");
        return p;
    }

    @Test
    void templateIsWellFormedXmlWithRollingAppender() throws Exception {
        Document doc = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(template().toFile());
        Element root = doc.getDocumentElement();
        assertEquals("configuration", root.getTagName());
        NodeList appenders = root.getElementsByTagName("appender");
        boolean rolling = false;
        for (int i = 0; i < appenders.getLength(); i++) {
            Element a = (Element) appenders.item(i);
            if ("ch.qos.logback.core.rolling.RollingFileAppender".equals(a.getAttribute("class"))) {
                rolling = true;
                assertEquals("FILE", a.getAttribute("name"));
            }
        }
        assertTrue(rolling, "a RollingFileAppender must be present");
    }

    @Test
    void rollingParametersMatchPlan() throws Exception {
        String xml = Files.readString(template());
        assertTrue(xml.contains("nop-ib.log"), "must write the service log file");
        assertTrue(xml.contains("<maxFileSize>100MB</maxFileSize>"));
        assertTrue(xml.contains("<maxHistory>5</maxHistory>"));
        assertTrue(xml.contains("<totalSizeCap>500MB</totalSizeCap>"));
        assertTrue(xml.contains("%i"), "fixed-window rolling needs %i");
        assertTrue(xml.contains(".gz"), "rotated files must be compressed");
    }

    @Test
    void rootRoutesToFileOnly() throws Exception {
        String xml = Files.readString(template());
        String rootBlock = xml.substring(xml.indexOf("<root"));
        assertTrue(rootBlock.contains("FILE"), "root must reference the rolling FILE appender");
        assertTrue(!rootBlock.contains("STDOUT"),
                "root must NOT reference STDOUT (file owner is logback alone; "
                        + "console output goes to /dev/null via start.sh)");
    }

    @Test
    void systemErrRoutingIsOptionB() throws Exception {
        String startSh = Files.readString(packagingScript());
        assertTrue(startSh.contains("/dev/null"),
                "stdout must go to /dev/null (no nohup.out; correction C-8)");
        assertTrue(startSh.contains("nop-ib.err.log"),
                "raw System.err (kill lines + thread dumps) must land in a "
                        + "separate bounded nop-ib.err.log (correction C-8)");
    }

    @Test
    void packagingShipsTheTemplateNotAHeredoc() throws Exception {
        String pkg = Files.readString(packagingScript());
        assertTrue(pkg.contains("logback-service.xml"),
                "package-ib.sh must ship the template file");
        assertTrue(!pkg.contains("<<'LOGBACK'"),
                "the inline logback heredoc must be replaced by the template ship");
    }
}
