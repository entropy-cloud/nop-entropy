package io.nop.ooxml.xlsx.parse;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.impl.ClassPathResource;
import io.nop.core.unittest.BaseTestCase;
import io.nop.excel.model.ExcelChartModel;
import io.nop.excel.model.ExcelSheet;
import io.nop.excel.model.ExcelWorkbook;
import io.nop.ooxml.xlsx.output.ExcelTemplate;
import io.nop.xlang.api.XLang;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * openpyxl 生成的原生 xlsx 兼容性回归（fixture 由 test-resources 下 gen_charts_fixture.py 生成，
 * 未做任何后处理）：覆盖 rels 绝对 Target、默认命名空间序列化、oneCellAnchor、logBase 子元素、
 * 组合图系列、图表名、气泡图引用。
 */
public class TestExcelChartOpenpyxlCompat extends BaseTestCase {
    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private List<ExcelChartModel> parseCharts() {
        IResource resource = new ClassPathResource("classpath:xlsx/charts-generated.xlsx");
        ExcelWorkbook wk = new ExcelWorkbookParser().parseFromResource(resource);
        for (ExcelSheet sheet : wk.getSheets()) {
            if ("Charts".equals(sheet.getName()))
                return sheet.getCharts();
        }
        return null;
    }

    @Test
    public void testAllChartsParsed() {
        List<ExcelChartModel> charts = parseCharts();
        assertNotNull(charts, "Charts sheet should exist");
        assertEquals(12, charts.size(), "openpyxl 原生文件（默认命名空间 + oneCellAnchor）应解析出全部 12 张图表");
    }

    @Test
    public void testChartNamesParsed() {
        List<ExcelChartModel> charts = parseCharts();
        // cNvPr@name 应被解析（此前为 null/数字兜底名）
        assertTrue(charts.stream().anyMatch(c -> "Chart 1".equals(c.getName())), "chart name should be parsed");
        assertTrue(charts.stream().allMatch(c -> c.getName() != null), "all chart names should be non-null");
    }

    @Test
    public void testLogAxisParsed() {
        List<ExcelChartModel> charts = parseCharts();
        ExcelChartModel logChart = charts.stream()
                .filter(c -> c.getTitle() != null && "Log Axis".equals(c.getTitle().getText()))
                .findFirst().orElse(null);
        assertNotNull(logChart, "Log Axis chart should exist");
        assertNotNull(logChart.getPlotArea().getAxes().stream()
                .filter(a -> a.getScale() != null && a.getScale().getLogBase() != null)
                .findFirst().orElse(null), "logBase 应按 ECMA-376 子元素形式解析");
    }

    @Test
    public void testComboChartSeriesParsed() {
        List<ExcelChartModel> charts = parseCharts();
        ExcelChartModel combo = charts.stream()
                .filter(c -> c.getTitle() != null && c.getTitle().getText().contains("Combo"))
                .findFirst().orElse(null);
        assertNotNull(combo, "Combo chart should exist");
        assertEquals(2, combo.getPlotArea().getSeriesList().size(), "柱+线组合图两个系列都应解析");
        // 折线系列（Cost）不应丢失，且系列携带类型
        assertTrue(combo.getPlotArea().getSeriesList().stream()
                .anyMatch(s -> s.getType() != null && s.getType().name().equals("LINE")), "line series should have LINE type");
        assertTrue(combo.getPlotArea().getSeriesList().stream()
                .anyMatch(s -> s.getType() != null && s.getType().name().equals("BAR")), "bar series should have BAR type");
    }

    @Test
    public void testBubbleSeriesRefs() {
        List<ExcelChartModel> charts = parseCharts();
        ExcelChartModel bubble = charts.stream()
                .filter(c -> "bubble".equalsIgnoreCase(String.valueOf(c.getType())))
                .findFirst().orElse(null);
        assertNotNull(bubble, "Bubble chart should exist");
        io.nop.excel.chart.model.ChartSeriesModel s = bubble.getPlotArea().getSeriesList().get(0);
        assertNotNull(s.getCatCellRef(), "气泡图 xVal→catCellRef 应解析（此前丢失）");
        assertNotNull(s.getDataCellRef(), "气泡图 yVal→dataCellRef 应解析");
        assertTrue(s.getCatCellRef().contains("$B$"), s.getCatCellRef());
        assertTrue(s.getDataCellRef().contains("$C$"), s.getDataCellRef());
    }

    @Test
    public void testRoundTripKeepsCompatibility() {
        // 端到端：解析 → ExcelTemplate 写回 → 重解析，图表数量/组合图系列/logBase 保持
        IResource resource = new ClassPathResource("classpath:xlsx/charts-generated.xlsx");
        ExcelWorkbook wk = new ExcelWorkbookParser().parseFromResource(resource);
        File targetFile = getTargetFile("generated-openpyxl-compat.xlsx");
        new ExcelTemplate(wk).generateToFile(targetFile, XLang.newEvalScope());

        ExcelWorkbook saved = new ExcelWorkbookParser().parseFromResource(
                new io.nop.core.resource.impl.FileResource(targetFile));
        for (ExcelSheet sheet : saved.getSheets()) {
            if ("Charts".equals(sheet.getName())) {
                List<ExcelChartModel> charts = sheet.getCharts();
                assertEquals(12, charts.size(), "round-trip 后 12 张图表保持");
                assertTrue(charts.stream().anyMatch(c -> c.getTitle() != null
                        && "Log Axis".equals(c.getTitle().getText())
                        && c.getPlotArea().getAxes().stream().anyMatch(a -> a.getScale() != null && a.getScale().getLogBase() != null)),
                        "round-trip 后 logBase 保持");
                ExcelChartModel combo = charts.stream()
                        .filter(c -> c.getTitle() != null && c.getTitle().getText().contains("Combo"))
                        .findFirst().orElse(null);
                assertNotNull(combo, "round-trip 后组合图保持");
                assertEquals(2, combo.getPlotArea().getSeriesList().size(), "round-trip 后组合图系列保持");
            }
        }
    }
}
