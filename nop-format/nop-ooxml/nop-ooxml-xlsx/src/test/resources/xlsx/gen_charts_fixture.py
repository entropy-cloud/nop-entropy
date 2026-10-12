#!/usr/bin/env python3
"""生成覆盖各种图表配置的 xlsx，用于检验 nop-ooxml-xlsx 解析器"""
import openpyxl
from openpyxl.chart import BarChart, LineChart, PieChart, DoughnutChart, ScatterChart, AreaChart, RadarChart, BubbleChart, Reference, Series
from openpyxl.chart.axis import ChartLines
from openpyxl.chart.label import DataLabelList
from openpyxl.chart.marker import Marker
from openpyxl.drawing.text import RichTextProperties
from openpyxl.chart.text import RichText
from openpyxl.chart.shapes import GraphicalProperties
from openpyxl.chart.legend import Legend
from openpyxl.chart.title import Title

wb = openpyxl.Workbook()
ws = wb.active
ws.title = "Data"
# 数据表
rows = [
    ["Quarter", "Sales", "Cost", "Profit"],
    ["Q1", 120, 80, 40],
    ["Q2", 150, 90, 60],
    ["Q3", 180, 110, 70],
    ["Q4", 210, 130, 80],
]
for r in rows:
    ws.append(r)

cats = Reference(ws, min_col=1, min_row=2, max_row=5)
sales = Reference(ws, min_col=2, min_row=1, max_row=5)
cost = Reference(ws, min_col=3, min_row=1, max_row=5)

ch = wb.create_sheet("Charts")

def place(chart, cell, w=15, h=8):
    ch.add_chart(chart, cell)

# 1. 簇状柱形图 + 数据标签
c = BarChart(); c.type = "col"; c.grouping = "clustered"; c.title = "Clustered Column"
c.add_data(sales, titles_from_data=True); c.add_data(cost, titles_from_data=True); c.set_categories(cats)
c.dLbls = DataLabelList(); c.dLbls.showVal = True
place(c, "A1")

# 2. 堆积条形图 (horizontal stacked)
c = BarChart(); c.type = "bar"; c.grouping = "stacked"; c.title = "Stacked Bar"; c.overlap = 100
c.add_data(sales, titles_from_data=True); c.add_data(cost, titles_from_data=True); c.set_categories(cats)
place(c, "J1")

# 3. 折线图 marker + 平滑
c = LineChart(); c.title = "Line with Markers"; c.marker = True; c.smooth = True
c.add_data(sales, titles_from_data=True); c.add_data(cost, titles_from_data=True); c.set_categories(cats)
c.series[0].marker = Marker(symbol="circle", size=7)
c.series[0].smooth = True
place(c, "A18")

# 4. 对数轴折线图 (logBase — 检验元素 vs 属性解析)
c = LineChart(); c.title = "Log Axis"
c.add_data(sales, titles_from_data=True); c.set_categories(cats)
c.y_axis.scaling.logBase = 10
c.y_axis.scaling.min = 10
c.y_axis.scaling.max = 1000
place(c, "J18")

# 5. 饼图
c = PieChart(); c.title = "Pie"
c.add_data(Reference(ws, min_col=2, min_row=1, max_row=5), titles_from_data=True); c.set_categories(cats)
place(c, "A35")

# 6. 圆环
c = DoughnutChart(); c.title = "Doughnut"; c.holeSize = 60
c.add_data(Reference(ws, min_col=2, min_row=1, max_row=5), titles_from_data=True); c.set_categories(cats)
place(c, "J35")

# 7. 散点
c = ScatterChart(); c.title = "Scatter"; c.style = 13
xref = Reference(ws, min_col=2, min_row=2, max_row=5)
yref = Reference(ws, min_col=4, min_row=2, max_row=5)
s = Series(yref, xref, title="Profit vs Sales"); s.marker = Marker(symbol="diamond", size=6)
c.series.append(s)
place(c, "A52")

# 8. 面积图
c = AreaChart(); c.title = "Area"; c.grouping = "stacked"
c.add_data(sales, titles_from_data=True); c.add_data(cost, titles_from_data=True); c.set_categories(cats)
place(c, "J52")

# 9. 雷达
c = RadarChart(); c.title = "Radar"; c.type = "marker"
c.add_data(sales, titles_from_data=True); c.add_data(cost, titles_from_data=True); c.set_categories(cats)
place(c, "A69")

# 10. 气泡
c = BubbleChart(); c.title = "Bubble"
xref = Reference(ws, min_col=2, min_row=2, max_row=5)
yref = Reference(ws, min_col=3, min_row=2, max_row=5)
zref = Reference(ws, min_col=4, min_row=2, max_row=5)
s = Series(yref, xref, title="Bubbles", zvalues=zref)
c.series.append(s)
place(c, "J69")

# 11. 组合图：柱 + 折线（次坐标轴）
bar = BarChart(); bar.type = "col"; bar.title = "Combo Bar+Line (secondary axis)"
bar.add_data(sales, titles_from_data=True); bar.set_categories(cats)
bar.y_axis.majorGridlines = ChartLines()
line = LineChart(); line.add_data(cost, titles_from_data=True)
line.y_axis.axId = 200; line.y_axis.title = "Cost"; line.y_axis.crosses = "max"
bar += line
place(bar, "A86")

# 12. 主/次刻度线 + 图例位置 + 轴标题
c = BarChart(); c.type = "col"; c.title = "Axis Config"
c.add_data(sales, titles_from_data=True); c.set_categories(cats)
c.x_axis.title = "Quarter"; c.y_axis.title = "Amount"
c.x_axis.majorTickMark = "out"; c.y_axis.minorTickMark = "out"
c.legend.position = "b"; c.legend.overlay = False
place(c, "J86")

wb.save("charts-generated.xlsx")
print("charts-generated.xlsx saved")
