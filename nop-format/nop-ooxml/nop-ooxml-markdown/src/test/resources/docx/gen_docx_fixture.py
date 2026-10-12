#!/usr/bin/env python3
"""生成 features.docx（自包含：doc-img.png 由脚本内嵌生成，无外部依赖文件）"""
import struct, zlib

def _make_png(path, w, h, rgb):
    def chunk(t, d):
        c = t + d
        return struct.pack('>I', len(d)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    raw = b''
    for y in range(h):
        raw += b'\x00' + bytes(rgb) * w
    png = (b'\x89PNG\r\n\x1a\n'
           + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0))
           + chunk(b'IDAT', zlib.compress(raw))
           + chunk(b'IEND', b''))
    with open(path, 'wb') as f:
        f.write(png)

_make_png('doc-img.png', 200, 100, (200, 30, 30))


import docx
from docx import Document
from docx.shared import Pt
from docx.oxml.ns import qn
from docx.oxml import OxmlElement

doc = Document()

# 1. 标题
doc.add_heading("Document Title", level=1)
doc.add_heading("Section One", level=2)

# 2. 有序列表（numbering）— python-docx 用 List Number / List Bullet 样式
for i in range(3):
    doc.add_paragraph(f"Ordered item {i+1}", style="List Number")
# 嵌套无序列表
doc.add_paragraph("Bullet item A", style="List Bullet 2")
doc.add_paragraph("Bullet item B", style="List Bullet 2")
for i in range(2):
    doc.add_paragraph(f"Bullet plain {i+1}", style="List Bullet")

# 3. 行内格式 + run 边界空格
p = doc.add_paragraph()
p.add_run("Hello ")          # 普通 run 末尾空格
p.add_run("world").bold = True
p.add_run(" foo ")           # 粗体后空格
p.add_run("italic").italic = True
p.add_run(" both ").bold = True
p.list_style_run = None
p.runs[-1].italic = True
r = p.add_run("strike"); r.font.strike = True
p.add_run(".")

# 4. 超链接
def add_hyperlink(paragraph, text, url):
    part = paragraph.part
    r_id = part.relate_to(url, docx.opc.constants.RELATIONSHIP_TYPE.HYPERLINK, is_external=True)
    hyperlink = OxmlElement('w:hyperlink')
    hyperlink.set(qn('r:id'), r_id)
    new_run = OxmlElement('w:r')
    rPr = OxmlElement('w:rPr')
    color = OxmlElement('w:color'); color.set(qn('w:val'), '0563C1'); rPr.append(color)
    u = OxmlElement('w:u'); u.set(qn('w:val'), 'single'); rPr.append(u)
    new_run.append(rPr)
    t = OxmlElement('w:t'); t.text = text; new_run.append(t)
    hyperlink.append(new_run)
    paragraph._p.append(hyperlink)

p = doc.add_paragraph("Visit ")
add_hyperlink(p, "the Nop project", "https://github.com/nop-platform/nop-entropy")
p.add_run(" for details.")

# 5. 表格（含合并单元格）
tbl = doc.add_table(rows=3, cols=3)
tbl.style = "Table Grid"
data = [["H1", "H2", "H3"], ["a", "b", "c"], ["d", "e", "f"]]
for i, row in enumerate(tbl.rows):
    for j, cell in enumerate(row.cells):
        cell.text = data[i][j]
tbl.cell(1, 0).merge(tbl.cell(1, 1))  # 水平合并
tbl.cell(0, 2).merge(tbl.cell(2, 2))  # 垂直合并

# 6. 分页符 + 普通段落
doc.add_page_break()
doc.add_paragraph("Text after page break. Version 3.1 features list:")

# 7. 行内代码风格（等宽字体 run）
p = doc.add_paragraph("Run command ")
r = p.add_run("npm install")
r.font.name = "Consolas"
rPr = r._element.get_or_add_rPr()
rFonts = rPr.find(qn('w:rFonts'))
if rFonts is None:
    rFonts = OxmlElement('w:rFonts'); rPr.append(rFonts)
rFonts.set(qn('w:ascii'), 'Consolas'); rFonts.set(qn('w:hAnsi'), 'Consolas')

# 8. 字符样式加粗（rStyle 引用带 bold 的样式）
styles = doc.styles
try:
    cs = styles.add_style("EmphChar", 2)  # WD_STYLE_TYPE.CHARACTER
    cs.font.bold = True
    p = doc.add_paragraph("Char style ")
    r = p.add_run("emphasized")
    r.style = cs
    p.add_run(" end.")
except Exception as e:
    print("char style skipped:", e)

# 9. 图片（带 alt/descr）
pic = doc.add_picture("doc-img.png", width=Pt(180))
# 设置 docPr descr (alt text)
try:
    docPr = pic._inline.docPr
    docPr.set('descr', 'A red test rectangle')
    docPr.set('name', 'test-image.png')
except Exception as e:
    print("descr skipped:", e)

# 10. A8 用例：空标题段（bookmark-only 类似物）不应产生空 "## "
doc.add_heading("", level=2)

# 11. A8 用例：outlineLvl=9（Word 正文级别）不应产生标题
from docx.oxml.ns import qn as _qn
from docx.oxml import OxmlElement as _OE
p9 = doc.add_paragraph("Body level paragraph with outlineLvl 9")
_pPr = p9._p.get_or_add_pPr()
_ol = _OE('w:outlineLvl'); _ol.set(_qn('w:val'), '9'); _pPr.append(_ol)

doc.add_paragraph("End of document.")

doc.save("features.docx")
print("features.docx saved")
