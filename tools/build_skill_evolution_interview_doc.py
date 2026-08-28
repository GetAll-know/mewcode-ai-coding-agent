from __future__ import annotations

import os
import textwrap
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont
from docx import Document
from docx.enum.section import WD_SECTION
from docx.enum.style import WD_STYLE_TYPE
from docx.enum.table import WD_ALIGN_VERTICAL, WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_BREAK
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Inches, Pt, RGBColor


ROOT = Path(os.environ["PROJECT_ROOT"])
OUT = Path(os.environ["DOCX_OUTPUT"])
QA = Path(os.environ["DOCX_QA_DIR"])
QA.mkdir(parents=True, exist_ok=True)
OUT.parent.mkdir(parents=True, exist_ok=True)

BLUE = "2E74B5"
DARK_BLUE = "1F4D78"
NAVY = "17324D"
INK = "243447"
MUTED = "5E6B78"
LIGHT_BLUE = "E8EEF5"
LIGHT_GRAY = "F2F4F7"
PALE_GREEN = "EAF5EE"
PALE_GOLD = "FFF6DF"
PALE_RED = "FDECEC"
WHITE = "FFFFFF"
BLACK = "111111"


def set_cell_shading(cell, fill: str) -> None:
    tc_pr = cell._tc.get_or_add_tcPr()
    shd = tc_pr.find(qn("w:shd"))
    if shd is None:
        shd = OxmlElement("w:shd")
        tc_pr.append(shd)
    shd.set(qn("w:fill"), fill)


def set_cell_margins(cell, top=80, start=120, bottom=80, end=120) -> None:
    tc = cell._tc
    tc_pr = tc.get_or_add_tcPr()
    tc_mar = tc_pr.first_child_found_in("w:tcMar")
    if tc_mar is None:
        tc_mar = OxmlElement("w:tcMar")
        tc_pr.append(tc_mar)
    for m, v in (("top", top), ("start", start), ("bottom", bottom), ("end", end)):
        node = tc_mar.find(qn(f"w:{m}"))
        if node is None:
            node = OxmlElement(f"w:{m}")
            tc_mar.append(node)
        node.set(qn("w:w"), str(v))
        node.set(qn("w:type"), "dxa")


def set_repeat_table_header(row) -> None:
    tr_pr = row._tr.get_or_add_trPr()
    tbl_header = OxmlElement("w:tblHeader")
    tbl_header.set(qn("w:val"), "true")
    tr_pr.append(tbl_header)


def set_table_geometry(table, widths_dxa: list[int], indent_dxa: int = 120) -> None:
    total = sum(widths_dxa)
    table.autofit = False
    table.alignment = WD_TABLE_ALIGNMENT.LEFT
    tbl_pr = table._tbl.tblPr
    tbl_w = tbl_pr.first_child_found_in("w:tblW")
    if tbl_w is None:
        tbl_w = OxmlElement("w:tblW")
        tbl_pr.append(tbl_w)
    tbl_w.set(qn("w:w"), str(total))
    tbl_w.set(qn("w:type"), "dxa")
    tbl_ind = tbl_pr.first_child_found_in("w:tblInd")
    if tbl_ind is None:
        tbl_ind = OxmlElement("w:tblInd")
        tbl_pr.append(tbl_ind)
    tbl_ind.set(qn("w:w"), str(indent_dxa))
    tbl_ind.set(qn("w:type"), "dxa")
    grid = table._tbl.tblGrid
    for child in list(grid):
        grid.remove(child)
    for width in widths_dxa:
        col = OxmlElement("w:gridCol")
        col.set(qn("w:w"), str(width))
        grid.append(col)
    for row in table.rows:
        for idx, cell in enumerate(row.cells):
            width = widths_dxa[min(idx, len(widths_dxa) - 1)]
            tc_pr = cell._tc.get_or_add_tcPr()
            tc_w = tc_pr.first_child_found_in("w:tcW")
            if tc_w is None:
                tc_w = OxmlElement("w:tcW")
                tc_pr.append(tc_w)
            tc_w.set(qn("w:w"), str(width))
            tc_w.set(qn("w:type"), "dxa")
            cell.width = Inches(width / 1440)
            cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
            set_cell_margins(cell)


def set_repeat_table_header(row) -> None:
    tr_pr = row._tr.get_or_add_trPr()
    tbl_header = tr_pr.find(qn("w:tblHeader"))
    if tbl_header is None:
        tbl_header = OxmlElement("w:tblHeader")
        tr_pr.append(tbl_header)
    tbl_header.set(qn("w:val"), "true")


def font(run, size=None, bold=None, italic=None, color=None, ascii_font="Calibri", cjk_font="Microsoft YaHei"):
    run.font.name = ascii_font
    run._element.get_or_add_rPr().rFonts.set(qn("w:ascii"), ascii_font)
    run._element.get_or_add_rPr().rFonts.set(qn("w:hAnsi"), ascii_font)
    run._element.get_or_add_rPr().rFonts.set(qn("w:eastAsia"), cjk_font)
    if size is not None:
        run.font.size = Pt(size)
    if bold is not None:
        run.bold = bold
    if italic is not None:
        run.italic = italic
    if color:
        run.font.color.rgb = RGBColor.from_string(color)
    return run


def add_run(p, text, **kwargs):
    return font(p.add_run(text), **kwargs)


def set_keep_with_next(p, value=True):
    p.paragraph_format.keep_with_next = value


def add_body(doc, text, bold_prefix=None, after=6, keep=False):
    p = doc.add_paragraph(style="Normal")
    if bold_prefix and text.startswith(bold_prefix):
        add_run(p, bold_prefix, bold=True, color=INK)
        add_run(p, text[len(bold_prefix):])
    else:
        add_run(p, text)
    p.paragraph_format.space_after = Pt(after)
    p.paragraph_format.line_spacing = 1.25
    if keep:
        set_keep_with_next(p)
    return p


def add_bullet(doc, text, level=0):
    p = doc.add_paragraph(style="List Bullet" if level == 0 else "List Bullet 2")
    add_run(p, text)
    p.paragraph_format.left_indent = Inches(0.375 + 0.25 * level)
    p.paragraph_format.first_line_indent = Inches(-0.188)
    p.paragraph_format.space_after = Pt(4)
    p.paragraph_format.line_spacing = 1.25
    return p


def add_numbered_list(doc, items):
    """Create a real Word decimal list that restarts at 1 for each logical sequence."""
    numbering = doc.part.numbering_part.element
    abstract_ids = [int(x.get(qn("w:abstractNumId"))) for x in numbering.findall(qn("w:abstractNum"))]
    num_ids = [int(x.get(qn("w:numId"))) for x in numbering.findall(qn("w:num"))]
    abstract_id = max(abstract_ids, default=-1) + 1
    num_id = max(num_ids, default=0) + 1

    abstract = OxmlElement("w:abstractNum")
    abstract.set(qn("w:abstractNumId"), str(abstract_id))
    multi = OxmlElement("w:multiLevelType")
    multi.set(qn("w:val"), "singleLevel")
    abstract.append(multi)
    lvl = OxmlElement("w:lvl")
    lvl.set(qn("w:ilvl"), "0")
    start = OxmlElement("w:start"); start.set(qn("w:val"), "1"); lvl.append(start)
    fmt = OxmlElement("w:numFmt"); fmt.set(qn("w:val"), "decimal"); lvl.append(fmt)
    txt = OxmlElement("w:lvlText"); txt.set(qn("w:val"), "%1."); lvl.append(txt)
    jc = OxmlElement("w:lvlJc"); jc.set(qn("w:val"), "left"); lvl.append(jc)
    ppr = OxmlElement("w:pPr")
    tabs = OxmlElement("w:tabs")
    tab = OxmlElement("w:tab"); tab.set(qn("w:val"), "num"); tab.set(qn("w:pos"), "540")
    tabs.append(tab); ppr.append(tabs)
    ind = OxmlElement("w:ind"); ind.set(qn("w:left"), "540"); ind.set(qn("w:hanging"), "270")
    ppr.append(ind); lvl.append(ppr); abstract.append(lvl)
    # OOXML requires every abstractNum before the first num element. Appending the
    # abstract after existing nums makes Word repair the numbering part and can
    # accidentally turn bullet styles into a continued decimal list.
    first_num = numbering.find(qn("w:num"))
    if first_num is None:
        numbering.append(abstract)
    else:
        numbering.insert(numbering.index(first_num), abstract)

    num = OxmlElement("w:num")
    num.set(qn("w:numId"), str(num_id))
    ref = OxmlElement("w:abstractNumId"); ref.set(qn("w:val"), str(abstract_id)); num.append(ref)
    override = OxmlElement("w:lvlOverride"); override.set(qn("w:ilvl"), "0")
    start_override = OxmlElement("w:startOverride"); start_override.set(qn("w:val"), "1")
    override.append(start_override); num.append(override)
    numbering.append(num)

    paragraphs = []
    for item in items:
        p = doc.add_paragraph(style="Normal")
        p_pr = p._p.get_or_add_pPr()
        num_pr = OxmlElement("w:numPr")
        ilvl = OxmlElement("w:ilvl"); ilvl.set(qn("w:val"), "0")
        nid = OxmlElement("w:numId"); nid.set(qn("w:val"), str(num_id))
        num_pr.append(ilvl); num_pr.append(nid); p_pr.insert(0, num_pr)
        add_run(p, item)
        p.paragraph_format.space_after = Pt(4)
        p.paragraph_format.line_spacing = 1.25
        paragraphs.append(p)
    return paragraphs


def add_callout(doc, label, text, fill=LIGHT_BLUE, color=DARK_BLUE):
    table = doc.add_table(rows=1, cols=1)
    set_table_geometry(table, [9360])
    cell = table.cell(0, 0)
    set_cell_shading(cell, fill)
    p = cell.paragraphs[0]
    p.paragraph_format.space_after = Pt(2)
    add_run(p, f"{label}  ", bold=True, color=color)
    add_run(p, text, color=INK)
    doc.add_paragraph().paragraph_format.space_after = Pt(0)
    return table


def add_table(doc, headers, rows, widths, header_fill=LIGHT_BLUE, font_size=9.2):
    table = doc.add_table(rows=1, cols=len(headers))
    table.style = "Table Grid"
    hdr = table.rows[0]
    set_repeat_table_header(hdr)
    for i, h in enumerate(headers):
        cell = hdr.cells[i]
        set_cell_shading(cell, header_fill)
        p = cell.paragraphs[0]
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        p.paragraph_format.space_after = Pt(0)
        add_run(p, h, bold=True, color=NAVY, size=font_size)
    for row_data in rows:
        row = table.add_row()
        for i, value in enumerate(row_data):
            cell = row.cells[i]
            p = cell.paragraphs[0]
            p.paragraph_format.space_after = Pt(0)
            p.paragraph_format.line_spacing = 1.15
            p.alignment = WD_ALIGN_PARAGRAPH.CENTER if i == 0 and len(headers) > 2 else WD_ALIGN_PARAGRAPH.LEFT
            add_run(p, str(value), size=font_size, color=INK)
    set_table_geometry(table, widths)
    doc.add_paragraph().paragraph_format.space_after = Pt(0)
    return table


def set_heading(doc, text, level=1):
    p = doc.add_paragraph(text, style=f"Heading {level}")
    set_keep_with_next(p)
    return p


def page_break(doc):
    doc.add_page_break()


def find_font(size: int):
    candidates = [
        Path(r"C:\Windows\Fonts\msyh.ttc"),
        Path(r"C:\Windows\Fonts\simhei.ttf"),
        Path(r"C:\Windows\Fonts\simsun.ttc"),
    ]
    for path in candidates:
        if path.exists():
            return ImageFont.truetype(str(path), size=size)
    return ImageFont.load_default()


def draw_flow(path: Path, title: str, items: list[tuple[str, str]], accent: str = "2E74B5"):
    width, height = 1800, 460
    img = Image.new("RGB", (width, height), "#FFFFFF")
    d = ImageDraw.Draw(img)
    title_font = find_font(44)
    main_font = find_font(30)
    sub_font = find_font(21)
    d.text((50, 35), title, font=title_font, fill="#17324D")
    margin, gap = 45, 34
    box_w = int((width - margin * 2 - gap * (len(items) - 1)) / len(items))
    y0, y1 = 145, 370
    for i, (main, sub) in enumerate(items):
        x0 = margin + i * (box_w + gap)
        x1 = x0 + box_w
        d.rounded_rectangle((x0, y0, x1, y1), radius=22, fill="#E8EEF5", outline=f"#{accent}", width=4)
        lines = textwrap.wrap(main, width=7)
        ty = y0 + 36
        for line in lines:
            bbox = d.textbbox((0, 0), line, font=main_font)
            d.text((x0 + (box_w - (bbox[2]-bbox[0]))/2, ty), line, font=main_font, fill="#17324D")
            ty += 40
        for line in textwrap.wrap(sub, width=12):
            bbox = d.textbbox((0, 0), line, font=sub_font)
            d.text((x0 + (box_w - (bbox[2]-bbox[0]))/2, ty + 12), line, font=sub_font, fill="#5E6B78")
            ty += 30
        if i < len(items) - 1:
            ax = x1 + 7
            ay = (y0 + y1) // 2
            d.line((ax, ay, ax + gap - 14, ay), fill=f"#{accent}", width=5)
            d.polygon([(ax + gap - 14, ay), (ax + gap - 27, ay - 10), (ax + gap - 27, ay + 10)], fill=f"#{accent}")
    img.save(path)


def add_figure(doc, path: Path, caption: str):
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = p.add_run()
    inline_shape = r.add_picture(str(path), width=Inches(6.5))
    inline_shape._inline.docPr.set("descr", caption)
    inline_shape._inline.docPr.set("title", caption.split("  ", 1)[0])
    p.paragraph_format.space_after = Pt(3)
    cap = doc.add_paragraph()
    cap.alignment = WD_ALIGN_PARAGRAPH.CENTER
    cap.paragraph_format.space_after = Pt(8)
    add_run(cap, caption, size=9, color=MUTED, italic=True)


def add_qa(doc, number, question, answer, tags=""):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(7)
    p.paragraph_format.space_after = Pt(2)
    p.paragraph_format.keep_with_next = True
    add_run(p, f"Q{number}. {question}", bold=True, color=NAVY, size=11.2)
    if tags:
        add_run(p, f"  [{tags}]", bold=True, color=BLUE, size=8.7)
    a = doc.add_paragraph()
    a.paragraph_format.left_indent = Inches(0.18)
    a.paragraph_format.space_after = Pt(5)
    a.paragraph_format.line_spacing = 1.22
    add_run(a, "答：", bold=True, color=DARK_BLUE)
    add_run(a, answer, color=INK)


doc = Document()
sec = doc.sections[0]
sec.page_width = Inches(8.5)
sec.page_height = Inches(11)
sec.top_margin = Inches(1)
sec.bottom_margin = Inches(1)
sec.left_margin = Inches(1)
sec.right_margin = Inches(1)
sec.header_distance = Inches(0.492)
sec.footer_distance = Inches(0.492)

styles = doc.styles
normal = styles["Normal"]
normal.font.name = "Calibri"
normal._element.rPr.rFonts.set(qn("w:ascii"), "Calibri")
normal._element.rPr.rFonts.set(qn("w:hAnsi"), "Calibri")
normal._element.rPr.rFonts.set(qn("w:eastAsia"), "Microsoft YaHei")
normal.font.size = Pt(11)
normal.font.color.rgb = RGBColor.from_string(BLACK)
normal.paragraph_format.space_after = Pt(6)
normal.paragraph_format.line_spacing = 1.25

for name, size, color, before, after in [
    ("Heading 1", 16, BLUE, 18, 10),
    ("Heading 2", 13, BLUE, 14, 7),
    ("Heading 3", 12, DARK_BLUE, 10, 5),
]:
    st = styles[name]
    st.font.name = "Calibri"
    st._element.rPr.rFonts.set(qn("w:ascii"), "Calibri")
    st._element.rPr.rFonts.set(qn("w:hAnsi"), "Calibri")
    st._element.rPr.rFonts.set(qn("w:eastAsia"), "Microsoft YaHei")
    st.font.size = Pt(size)
    st.font.bold = True
    st.font.color.rgb = RGBColor.from_string(color)
    st.paragraph_format.space_before = Pt(before)
    st.paragraph_format.space_after = Pt(after)
    st.paragraph_format.keep_with_next = True

for list_name in ("List Bullet", "List Bullet 2", "List Number", "List Number 2"):
    st = styles[list_name]
    st.font.name = "Calibri"
    st._element.rPr.rFonts.set(qn("w:eastAsia"), "Microsoft YaHei")
    st.font.size = Pt(11)

header = sec.header
hp = header.paragraphs[0]
hp.alignment = WD_ALIGN_PARAGRAPH.LEFT
hp.paragraph_format.space_after = Pt(0)
add_run(hp, "CODEPILOT · HARNESS / SKILL EVOLUTION", size=8.5, bold=True, color=MUTED)
footer = sec.footer
fp = footer.paragraphs[0]
fp.alignment = WD_ALIGN_PARAGRAPH.RIGHT
fp.paragraph_format.space_after = Pt(0)
add_run(fp, "源码导向面试学习手册  |  2026-08-16", size=8.5, color=MUTED)

# Cover: editorial_cover pattern.
for _ in range(4):
    p = doc.add_paragraph(); p.paragraph_format.space_after = Pt(16)
p = doc.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
add_run(p, "源码导向 · 从零到面试", size=11, bold=True, color=BLUE)
p.paragraph_format.space_after = Pt(18)
p = doc.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
add_run(p, "CodePilot 插件化 Harness\n与 Skill 自蒸馏", size=29, bold=True, color=NAVY)
p.paragraph_format.space_after = Pt(10)
p = doc.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
add_run(p, "原理、源码、使用方式、边界与业务场景面试问答", size=14, color=DARK_BLUE)
p.paragraph_format.space_after = Pt(58)
add_callout(doc, "核心结论", "项目已经具备插件运行时和完整的 Skill Evolution 后端闭环；但当前 TUI 主链仍有手工装配，自动扫描结束会话也尚未接线。因此最准确的定位是：插件化 Harness 基础已落地，Skill 自蒸馏后端已实现，当前以程序触发 + 人工审核激活为主。", fill=PALE_GOLD, color="7A5A00")
p = doc.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
p.paragraph_format.space_before = Pt(34)
add_run(p, "适用：Java / AI Agent / 平台工程面试", size=10.5, bold=True, color=MUTED)
p = doc.add_paragraph(); p.alignment = WD_ALIGN_PARAGRAPH.CENTER
add_run(p, "证据范围：当前仓库源码、测试与 docs 验证报告", size=9.5, color=MUTED)

page_break(doc)
set_heading(doc, "使用方法：先理解，再复述，再应对追问", 1)
add_body(doc, "这不是一份只背定义的资料。建议按三轮学习：第一轮只看第 1-4 章，建立概念和链路；第二轮看第 5-8 章，把源码类名和设计权衡串起来；第三轮只练第 9-12 章的口述答案与场景题。")
for s in [
    "能用自己的话解释 Harness、Plugin、Skill、Trajectory Atom、Candidate、Canary。",
    "能沿着一次会话讲清楚：事件怎样变成候选 Skill，怎样审核、安装和回滚。",
    "能明确说出当前边界：后端闭环已实现，但自动扫描结束会话尚未接入 TUI 主链。",
    "回答统一采用“机制 - 为什么 - 限制/边界”三段式，避免只报类名。",
]: add_bullet(doc, s)

set_heading(doc, "目录", 1)
toc_items = [
    "零基础概念：Harness、插件、Skill、自蒸馏",
    "项目现状：是不是“一切皆插件”",
    "Skill 自蒸馏完整链路",
    "每个阶段的输入、输出与设计原因",
    "自动还是手动：当前真实使用方式",
    "源码导航与关键不变量",
    "安全、可靠性与灰度回滚",
    "业务案例：一次重复任务怎样沉淀成 Skill",
    "面试开场：30 秒与 90 秒项目介绍",
    "高频技术问题与精炼回答",
    "业务场景问题与精炼回答",
    "速记卡与诚实表达边界",
]
add_numbered_list(doc, toc_items)

page_break(doc)
set_heading(doc, "1. 零基础概念", 1)
set_heading(doc, "1.1 先把 AI Agent 看成一个会循环工作的程序", 2)
add_body(doc, "普通聊天模型通常是“输入一次、输出一次”。AI Agent 多了一层运行框架：它会组装上下文、调用模型、解析工具请求、执行工具、记录结果，再决定继续还是结束。这个负责把模型变成可运行系统的外层框架，就是 Harness。")
add_callout(doc, "一句话", "模型像大脑，Harness 像神经、肌肉和工作制度。没有 Harness，模型知道怎么做，但不能稳定地调用工具、管理权限、恢复会话和交付结果。")

set_heading(doc, "1.2 Harness 是什么", 2)
add_body(doc, "Harness 不是某一个 Java 类，而是一整套运行约束与编排机制。它决定能力怎样注册、生命周期怎样管理、调用链怎样执行、失败怎样回滚、状态怎样记录。deepseek-harness 的启发可以概括为：把能力做成可插拔模块，让核心循环只依赖稳定接口。")
add_table(doc, ["概念", "通俗理解", "在本项目中的对应"], [
    ("Harness", "把模型组织成可运行 Agent 的外层系统", "PluginManager、Provider、ToolRuntime、SessionEvent"),
    ("Plugin", "可安装、可卸载、声明依赖的能力包", "CodePilotPlugin + PluginDescriptor + Registration"),
    ("Provider", "同一种能力的不同实现", "LlmProvider、MemoryProvider、SkillProvider 等"),
    ("Scope", "能力和配置生效的范围", "global / profile / agent"),
    ("Event", "系统发生过什么的事实记录", "SessionEventLog、RuntimeEventBus"),
], [1700, 3100, 4560])

set_heading(doc, "1.3 Skill 是什么", 2)
add_body(doc, "Skill 可以理解成 Agent 的“可复用工作说明书”。它通常包含适用场景、步骤、允许使用的工具、运行方式以及版本信息。它和 Java Tool 不同：Tool 是原子能力，例如读文件、执行命令；Skill 是把多个动作组织成一套经验流程。")
add_table(doc, ["对比项", "Tool", "Skill"], [
    ("粒度", "一个具体动作", "一段可复用工作流"),
    ("例子", "read_file、bash", "生成发布说明、排查构建失败"),
    ("来源", "开发者编码实现", "人工编写或从成功轨迹提炼"),
    ("风险", "直接产生副作用", "可能诱导调用多个 Tool，所以还要做权限交集"),
], [1700, 3800, 3860])

set_heading(doc, "1.4 什么是 Skill 自蒸馏", 2)
add_body(doc, "这里的“蒸馏”不是训练一个更小的神经网络，而是把 Agent 过去完成任务的轨迹，提炼成结构化、可版本化、可复用的 Skill。系统从自己的成功经验中总结流程，所以称为“自蒸馏”。")
add_callout(doc, "生活类比", "一个新员工做了十次上线发布。系统不是把十次聊天原样保存，而是找出共同步骤，删掉账号和临时路径，形成《上线发布检查 Skill》，以后直接复用。")

flow1 = QA / "skill_evolution_flow.png"
draw_flow(flow1, "Skill 自蒸馏：从经历到可复用能力", [
    ("会话轨迹", "发生过什么"), ("脱敏切片", "清洗并形成 Atom"),
    ("聚类候选", "判断是否值得沉淀"), ("生成版本", "带证据的 Skill"),
    ("审核灰度", "激活、观察、回滚"),
])
add_figure(doc, flow1, "图 1  自蒸馏不是“直接让模型写 Skill”，而是一个有证据、有门禁的演进流水线")

page_break(doc)
set_heading(doc, "2. 项目现状：是不是“一切皆插件”", 1)
add_callout(doc, "结论先说", "严格来说，还不是 100% 的“一切皆插件”。项目已经有真正的插件运行时和若干真实插件，但 TUI 的 initializeProvider() 仍手工 new 出 LLM Client、ToolRegistry、Agent、MCP、Memory 等对象。最准确的说法是“插件化 Harness 基础已落地，能力插件化正在迁移中”。", fill=PALE_GOLD, color="7A5A00")

set_heading(doc, "2.1 已经落地的插件运行时", 2)
for s in [
    "发现：支持显式 builtin 和受信任 classpath 的 ServiceLoader。",
    "依赖：检查缺失依赖、重复 ID 和依赖环，并按拓扑顺序挂载。",
    "生命周期：mount 返回 Registration；关闭时逆序卸载，重复关闭可安全处理。",
    "失败回滚：中途某插件挂载失败，会回滚此前已挂载插件。",
    "作用域：global / profile / agent 子 Scope 可覆盖普通配置，安全限制只能收窄。",
    "事件解耦：插件通过 RuntimeEventBus 发布事件，Telemetry 消费，不需要给 Agent Loop 加专用分支。",
]: add_bullet(doc, s)

set_heading(doc, "2.2 当前真实插件", 2)
add_table(doc, ["插件/适配器", "作用", "性质"], [
    ("TelemetryPlugin", "订阅运行事件并形成观测数据", "真实插件"),
    ("SkillInstallationPlugin", "把已激活版本安全物化到 .codepilot/skills", "真实插件"),
    ("LegacyComponentsPlugin", "把旧 ToolRegistry、PermissionChecker、HookEngine 接入插件服务", "兼容适配器"),
], [2300, 4560, 2500])

set_heading(doc, "2.3 为什么不是 100%", 2)
add_body(doc, "源码中 CodePilotModel.initializeProvider() 仍然直接创建 LegacyMemoryProvider、LlmClient、ToolRegistry、Agent、McpManager 等具体对象，再把部分对象交给 LegacyComponentsPlugin。这说明核心运行链已经具备插件治理能力，但对象装配入口尚未完全反转到 Provider/Plugin。")
add_table(doc, ["层面", "当前状态", "下一步"], [
    ("插件生命周期", "已实现", "保持稳定接口和资源释放契约"),
    ("能力 Provider", "接口和部分实现已存在", "让 TUI 从 ServiceRegistry 解析，不再直接 new"),
    ("旧组件兼容", "通过 LegacyComponentsPlugin 适配", "逐步替换适配器"),
    ("远程插件市场", "明确不在范围", "如要支持，需签名、隔离和权限审计"),
], [1800, 3460, 4100])

flow2 = QA / "plugin_runtime_flow.png"
draw_flow(flow2, "插件运行时的生命周期", [
    ("发现", "builtin / ServiceLoader"), ("校验", "ID、依赖、Scope"),
    ("拓扑挂载", "mount + Registration"), ("运行", "Provider + EventBus"),
    ("逆序卸载", "释放资源或回滚"),
], accent="1F4D78")
add_figure(doc, flow2, "图 2  插件管理的重点不是“多写几个接口”，而是可验证的生命周期、依赖和回滚")

page_break(doc)
set_heading(doc, "3. Skill 自蒸馏完整链路", 1)
add_body(doc, "完整链路可以记成八个词：选、洗、切、聚、写、存、审、验。每一步都在降低一种风险。")
steps = [
    ("1 选", "TrajectorySource", "只接收已结束、未 opt-out 的会话；lossy 会话默认排除", "避免半截数据和用户不授权数据"),
    ("2 洗", "TrajectorySanitizer + SecretRedactor", "递归脱敏 token、密码、私钥、环境变量秘密", "避免把秘密写入候选和 Skill"),
    ("3 切", "AtomizerProvider", "把长轨迹切成连续、无重叠的 TrajectoryAtom", "把噪声会话变成可比较的经验单元"),
    ("4 聚", "CandidateClusterer + CandidateStore", "先复用 active Skill，再合并 baby，最后创建新候选", "控制 Skill 数量爆炸"),
    ("5 写", "SkillSynthesisService", "基于候选引用的 Atom 和事件生成 SkillArtifact", "限制模型只能根据证据总结"),
    ("6 存", "SkillVersionStore", "内容寻址、不可变版本、manifest 和审计日志", "支持去重、追责和可靠回滚"),
    ("7 审", "SkillReviewService + 命令", "diff、promote、reject、pin、disable、rollback", "关键状态变化需要明确确认"),
    ("8 验", "CanaryRouter + Evaluator + DecisionEngine", "稳定分流、客观信号、样本门槛、安全阻断", "让新版本先小流量验证"),
]
add_table(doc, ["阶段", "核心组件", "做什么", "解决什么风险"], steps, [900, 2380, 3400, 2680], font_size=8.6)

set_heading(doc, "3.1 数据模型：Trajectory Atom", 2)
add_body(doc, "Atom 是轨迹中的最小可复用任务片段。它不是按消息条数机械切，而是围绕同一意图组织上下文、工具调用和结果。seq 范围采用左闭右开 [start, end)，并要求连续、无重叠，便于验证覆盖范围。")
add_table(doc, ["字段", "意义", "面试要点"], [
    ("id / sessionId", "原子身份和来源会话", "保证可追踪"),
    ("startSeq / endSeq", "事件范围，左闭右开", "减少边界歧义"),
    ("intent / summary / tags", "意图、摘要和标签", "用于聚类和解释"),
    ("usedSkills", "实际调用过的 Skill", "支持优先复用 active Skill"),
    ("OutcomeSignals", "完成、错误、超时、重试等", "支持贡献评分和 Canary 评价"),
    ("sourceEventSeqs", "事实证据事件序号", "生成步骤必须可回溯"),
], [2100, 3500, 3760])

set_heading(doc, "3.2 候选不是版本", 2)
add_body(doc, "Candidate 表示“这类经验可能值得成为 Skill”，它会累计多个 Atom 的贡献；Version 表示一次具体生成的不可变 Skill 内容。先聚类再生成，可以避免每次成功会话都产生一个新 Skill。")
add_callout(doc, "阈值", "默认新 Skill 分数门槛为 7，候选累计到 10 才进入审核准备；它们是可配置初值，不应描述成经过生产流量验证的最优参数。")

set_heading(doc, "3.3 生成不是自由发挥", 2)
add_body(doc, "SkillSynthesisService 先从候选贡献中取出 sourceAtomIds，再筛出对应 Atom 和源事件。生成结果中的事实步骤必须带 sourceEventSeqs；allowed_tools 只能来自轨迹中真实使用、且当前 Profile 仍允许的工具。生成脚本只保存、不执行。")
for s in [
    "防幻觉：没有证据序号的事实步骤不能通过校验。",
    "防越权：Skill 不能凭空扩大工具权限。",
    "防供应链风险：生成出来的 scripts 不会自动执行。",
]: add_bullet(doc, s)

page_break(doc)
set_heading(doc, "4. 每个阶段为什么这样设计", 1)
set_heading(doc, "4.1 选择门禁：为什么只处理 ended session", 2)
add_body(doc, "未结束会话可能缺少最终结果，成功/失败信号也不完整。只处理 SessionEnded 后的事件，可以把“是否完成”作为可靠标签。用户 opt-out 优先于系统学习需求；lossy 会话可能缺事件，所以默认排除。")

set_heading(doc, "4.2 脱敏：为什么要递归，而不是只扫用户输入", 2)
add_body(doc, "秘密可能出现在用户消息、模型响应、工具参数、工具输出或嵌套 JSON 中。只处理顶层文本会漏掉深层字段，因此 TrajectorySanitizer 对事件数据递归处理。系统只记录脱敏规则版本和命中数，不保留原始秘密。")

set_heading(doc, "4.3 Atomizer：规则版和 LLM 版怎样选", 2)
add_table(doc, ["方案", "优点", "缺点", "适用"], [
    ("RuleBasedAtomizerProvider", "确定、便宜、易测试", "语义理解有限", "默认基线、离线测试"),
    ("LlmAtomizerProvider", "能理解复杂意图边界", "有成本、时延和输出不确定性", "复杂轨迹、质量优先"),
], [2300, 2350, 2350, 2360])
add_body(doc, "关键原则是 fail-loud：如果配置了 LLM Atomizer，它失败时不悄悄切回规则版，否则同一任务可能因为隐藏降级产生不可解释结果。")

set_heading(doc, "4.4 聚类：为什么“active 复用优先”", 2)
add_body(doc, "如果当前已经有能覆盖该意图的 active Skill，继续贡献给它比创建新 Skill 更合理。只有无法复用 active、也无法合并 baby 候选，且分数达到门槛时，才创建新候选。这是治理 Skill 数量和语义重复的第一道门。")

set_heading(doc, "4.5 内容寻址版本：为什么不用覆盖文件", 2)
add_body(doc, "版本 ID 由内容决定，相同内容天然去重；旧版本目录不可变，main/staging/pinned 只在 manifest 中指向具体版本。这样 diff、审计和回滚都基于明确对象，不会出现“同一个 v1 内容悄悄变化”。")

set_heading(doc, "4.6 安装：为什么用临时目录 + 替换式移动", 2)
add_body(doc, "直接覆盖 .codepilot/skills/<name> 时，如果进程中断或 Windows 文件占用，容易留下半安装状态。SkillInstallationPlugin 先在临时目录准备完整内容，再替换目标；失败则恢复旧目录。运行期 candidates/evaluations 不复制到可执行 Skill 目录。")

page_break(doc)
set_heading(doc, "5. 自动还是手动：当前真实使用方式", 1)
add_callout(doc, "直接回答", "现在是“后端能力已实现，但默认关闭；生成链路需要程序触发，激活需要人工审核”。自动灰度有实现，但默认关闭；TUI 还没有在 SessionEnded 后自动启动 Worker 并扫描会话。", fill=PALE_GOLD, color="7A5A00")
add_table(doc, ["能力", "已实现", "默认", "当前主链状态"], [
    ("轨迹选择/脱敏/Atom/聚类", "是", "enabled=false", "可由程序调用 EvolutionPipeline"),
    ("Skill 生成与版本存储", "是", "autoGenerate=false", "需要宿主编排调用"),
    ("人工审核与安装", "是", "显式命令", "TUI 已注册审核命令"),
    ("Canary 分流与决策", "是", "autoCanary=false", "需配置并接入真实调用统计"),
    ("SessionEnded 自动扫描", "否（接线未完成）", "无", "当前 endAndCloseSession 只记录结束并关闭资源"),
], [2500, 1300, 1900, 3660], font_size=8.8)

set_heading(doc, "5.1 默认配置", 2)
add_table(doc, ["配置", "默认值", "含义"], [
    ("enabled", "false", "关闭时不启动 Worker，也不写演进状态"),
    ("autoGenerate", "false", "不自动生成 Skill 版本"),
    ("autoCanary", "false", "不自动让 staging 进入灰度"),
    ("allowLossySessions", "false", "缺失事件的会话默认不参与"),
    ("maxRetries", "3", "演进任务最大重试次数"),
    ("newSkillScoreThreshold", "7", "创建新候选的最低分"),
    ("candidatePromotionThreshold", "10", "进入审核准备的累计门槛"),
    ("canaryProbability", "0.2", "灰度启用时 staging 初始概率"),
], [3000, 1500, 4860])

set_heading(doc, "5.2 今天怎么用", 2)
add_body(doc, "实际使用分为两段：第一段由宿主代码选择会话并调用 EvolutionPipeline，必要时再调用 SkillSynthesisService 生成不可变版本；第二段由用户在 TUI 中审核、晋升和安装。")
for cmd, desc in [
    ("/evolution-status", "查看开关、Atom、候选和任务状态"),
    ("/skill-review", "列出候选及累计分数"),
    ("/skill-diff <skill> <left> <right>", "比较两个精确版本"),
    ("/skill-promote <skill> <version> <main|staging> --confirm", "晋升精确版本；main 会触发安装"),
    ("/skill-reject <skill> <version> --confirm", "拒绝具体版本"),
    ("/skill-pin <skill> <version> --confirm", "固定到已知版本并安装"),
    ("/skill-disable <skill> [--enable] --confirm", "禁用或重新启用 Skill"),
    ("/skill-history <skill>", "查看来源、评价和不可变决策历史"),
]: add_body(doc, f"{cmd}：{desc}", bold_prefix=cmd)
add_callout(doc, "安全门禁", "所有写命令都是 LOCAL 命令，需要精确版本和 --confirm，不会把聊天内容当成隐式授权。", fill=PALE_GREEN, color="216E39")

set_heading(doc, "5.3 要做到真正自动，还缺哪根线", 2)
add_numbered_list(doc, [
    "监听或扫描 SessionEnded 事件，创建持久化 EvolutionJob。",
    "由 Plugin Runtime 托管 EvolutionWorker 生命周期，并在启动时恢复未完成任务。",
    "Worker 串联 selection -> pipeline -> synthesis -> version store。",
    "autoGenerate=false 时停在候选审核；autoCanary=false 时停在人工 promote。",
    "把实际 Skill 调用结果回写 CanaryEvaluationStore，满足样本门槛后再决策。",
])

page_break(doc)
set_heading(doc, "6. 源码导航与关键不变量", 1)
source_rows = [
    ("插件入口", "runtime/plugin/PluginManager.java", "发现、依赖排序、挂载、失败回滚、逆序关闭"),
    ("插件契约", "runtime/plugin/CodePilotPlugin.java", "descriptor + mount"),
    ("默认开关", "evolution/SkillEvolutionConfig.java", "false / false / false；3、7、10、0.2"),
    ("流水线", "evolution/EvolutionPipeline.java", "脱敏 -> Atom -> 候选路由"),
    ("轨迹门禁", "evolution/trajectory/TrajectorySource.java", "ended、opt-out、lossy"),
    ("脱敏", "evolution/trajectory/TrajectorySanitizer.java", "递归清洗事件数据"),
    ("原子化", "evolution/atom/*AtomizerProvider.java", "规则版、LLM 版与统一契约"),
    ("候选", "evolution/candidate/CandidateClusterer.java", "active 复用、baby 合并、新候选"),
    ("生成", "evolution/synthesis/SkillSynthesisService.java", "证据、工具权限和脚本约束"),
    ("版本", "evolution/version/SkillVersionStore.java", "内容寻址、manifest、审计"),
    ("审核", "evolution/review/SkillReviewService.java", "promote/reject/pin/disable/rollback"),
    ("安装", "evolution/install/SkillInstallationPlugin.java", "原子物化与失败恢复"),
    ("灰度", "evolution/canary/*", "稳定路由、评价、决策"),
    ("TUI 接线", "tui/CodePilotModel.java", "当前手工装配与审核命令注册"),
]
add_table(doc, ["关注点", "源码位置（相对 src/main/java/com/codepilot）", "职责"], source_rows, [1900, 3860, 3600], font_size=8.4)

set_heading(doc, "6.1 面试必须记住的 10 个不变量", 2)
invariants = [
    "关闭演进时不启动 Worker、也不应产生演进副作用。",
    "只处理已结束且未 opt-out 的会话；lossy 默认排除。",
    "脱敏发生在 Atomizer 和生成器看到数据之前。",
    "Atom 的 seq 范围左闭右开、连续、无重叠。",
    "同一个 Atom 对候选的贡献是幂等的，重复处理不会重复加分。",
    "生成事实步骤必须能追溯 sourceEventSeqs。",
    "allowed_tools 只能取“实际用过”与“当前允许”的交集。",
    "版本内容不可变，生命周期状态由 manifest 指针表达。",
    "生成 scripts 只存储、不自动执行。",
    "LLM Judge 只能提供有限修正，不能单独触发晋升。",
]
for i in invariants: add_bullet(doc, i)

set_heading(doc, "6.2 测试证据如何讲", 2)
add_body(doc, "当前 docs/validation-report.md 记录：在 Windows、JDK 21、Gradle 8.13 环境下执行 gradlew.bat test shadowJar，190 个测试全部通过。测试使用 fake Provider、协议 fixture、临时目录和临时 Git 仓库，不等同于真实模型 SLA 或生产容量。面试时必须把“本地自动化证据”和“生产结论”分开。")

page_break(doc)
set_heading(doc, "7. 安全、可靠性与灰度回滚", 1)
set_heading(doc, "7.1 威胁模型", 2)
add_table(doc, ["风险", "防护", "仍然的边界"], [
    ("秘密泄漏", "递归脱敏；扫描结果不返回秘密原值", "规则库需要持续维护"),
    ("模型幻觉步骤", "步骤必须引用源事件序号", "证据存在不代表总结一定最优"),
    ("权限扩大", "allowed_tools 取实际使用与当前允许的交集", "工具本身仍需 PermissionChecker"),
    ("恶意生成脚本", "只保存，不自动执行", "人工执行前仍需代码审查"),
    ("版本污染", "内容寻址不可变版本 + 审计日志", "存储损坏仍需备份/恢复策略"),
    ("新版本退化", "稳定 Canary、样本门槛、安全阻断、回滚", "默认关闭，需接入真实统计"),
], [2000, 4100, 3260])

set_heading(doc, "7.2 Canary 怎么工作", 2)
add_numbered_list(doc, [
    "路由键使用 sessionId + skillName + stagingVersion 做稳定哈希，同一会话不会随机跳来跳去。",
    "disabled、manual override、pinned 等强约束优先于概率分流。",
    "main 和 staging 都达到最小样本后，比较完成度、验证、错误、重试等客观信号。",
    "只有 staging 客观信号和总分均不差于 main，且无安全阻断，才允许晋升。",
    "样本不足就等待；超期记录 timeout 并保留 main，避免为了自动化强行切换。",
])

set_heading(doc, "7.3 为什么 LLM Judge 不能拍板", 2)
add_body(doc, "LLM 适合评价文本质量和步骤合理性，但它有随机性、提示注入和偏见风险。因此本项目允许可选的、输入脱敏后的 LLM Judge，只作为有限修正项；最终门槛仍由客观指标、样本量和安全阻断控制。")

set_heading(doc, "7.4 回滚为什么可靠", 2)
add_body(doc, "回滚不是重新生成旧内容，而是把 main 或 pinned 指针切回一个已知不可变版本，再由安装插件重新物化。每次决定写入 decisions.jsonl，包含版本、操作者、理由和样本摘要，因此回滚既快又可审计。")

page_break(doc)
set_heading(doc, "8. 业务案例：重复任务怎样沉淀成 Skill", 1)
add_callout(doc, "场景", "团队经常让 Agent 根据 Git 变更、测试结果和 issue 生成发布说明。不同成员重复做了多次，步骤高度相似，但路径、版本号和临时错误不同。")
scenario_steps = [
    ("1. 记录", "每次会话把用户消息、工具调用、结果和 SessionEnded 写入事件日志。"),
    ("2. 选择", "只选最终完成、未 opt-out、事件未丢失的会话。"),
    ("3. 脱敏", "删除 token、内部账号和绝对敏感路径，只保留规则版本与命中数。"),
    ("4. Atom", "把“收集变更 -> 验证构建 -> 分类整理 -> 生成说明”识别为同一意图片段。"),
    ("5. 聚类", "如果已有 release-notes Skill 就复用；没有则合并到 baby candidate，累计达到门槛。"),
    ("6. 生成", "生成步骤时，每一步引用具体 sourceEventSeqs；工具只允许实际用过且 Profile 允许的 git/read/test。"),
    ("7. 审核", "开发者 diff 新版本，确认没有项目专属秘密和过拟合路径，再 promote 到 staging/main。"),
    ("8. 物化", "安装插件原子写入 .codepilot/skills/release-notes，失败恢复旧版本。"),
    ("9. 评价", "如开启 Canary，用完成率、验证成功、错误/重试等比较 staging 和 main。"),
]
for title, text in scenario_steps:
    p = doc.add_paragraph()
    p.paragraph_format.space_after = Pt(5)
    add_run(p, title + "  ", bold=True, color=DARK_BLUE)
    add_run(p, text)

set_heading(doc, "8.1 这个案例的业务价值", 2)
for s in [
    "降低重复提示成本：把高质量做法固化成团队可复用资产。",
    "减少经验只存在某个人聊天记录里的问题。",
    "通过版本、审核和回滚，让经验演进可治理，而不是让模型随意改提示词。",
    "通过权限交集和证据引用，降低自动学习带来的越权与幻觉。",
]: add_bullet(doc, s)

set_heading(doc, "8.2 业务指标应该怎么设", 2)
add_table(doc, ["指标", "定义", "作用"], [
    ("复用率", "满足条件的任务中实际命中 Skill 的比例", "验证 Skill 是否有真实需求"),
    ("一次完成率", "无需用户返工或二次修复的比例", "衡量结果质量"),
    ("验证通过率", "测试/检查命令成功的比例", "提供客观质量信号"),
    ("平均工具错误/重试", "每次调用的错误和重试数", "识别流程是否稳定"),
    ("人工审核通过率", "候选版本被 promote 的比例", "衡量生成质量"),
    ("回滚率/安全阻断率", "晋升后回滚或被安全门禁阻断的比例", "守住风险底线"),
], [2100, 4300, 2960])

page_break(doc)
set_heading(doc, "9. 面试开场答案", 1)
set_heading(doc, "9.1 30 秒项目亮点", 2)
add_callout(doc, "可直接说", "我参考 deepseek-harness 的思路，把 CodePilot 重构为插件化 Harness：插件有依赖校验、拓扑挂载、失败回滚和作用域隔离；同时实现了 Skill 自蒸馏后端，把结束会话经过脱敏、原子化、聚类、证据约束生成、不可变版本、人工审核和可选灰度，沉淀成可复用 Skill。当前我会明确说明：插件运行时和演进后端已经实现并有测试，但 TUI 仍有部分手工装配，结束会话自动扫描尚未接入主链。", fill=PALE_GREEN, color="216E39")

set_heading(doc, "9.2 90 秒技术版", 2)
add_body(doc, "这个优化解决两个问题。第一，原来 TUI 直接 new 很多组件，扩展能力容易侵入 Agent Loop。我引入 CodePilotPlugin、PluginDescriptor、PluginManager、ServiceRegistry 和 Scope，把插件发现、依赖排序、挂载、资源释放、失败回滚统一起来，并通过 RuntimeEventBus 解耦 Telemetry 等横切能力。第二，Agent 做完任务后，经验原本只留在会话里。我实现了 Skill Evolution：只选择已结束且授权的会话，先递归脱敏，再切成带事件范围和结果信号的 Atom；聚类时优先复用已有 Skill，达到门槛后再生成候选版本。生成步骤必须引用源事件，工具权限只能收窄，版本内容寻址且不可变；最后通过人工审核、原子安装和可选 Canary 控制上线风险。当前默认三个自动开关都是 false，所以它是可控演进，不是无人监管地自动改自己。")

set_heading(doc, "9.3 回答套路", 2)
add_table(doc, ["段落", "回答什么", "示例"], [
    ("机制", "系统怎么工作", "结束会话先脱敏，再切 Atom、聚类、生成版本"),
    ("原因", "为什么这样设计", "避免把噪声、秘密和偶然步骤直接固化"),
    ("边界", "目前不能做什么", "自动扫描未接入 TUI，默认仍需程序触发和人工审核"),
], [1600, 3100, 4660])

page_break(doc)
set_heading(doc, "10. 高频技术问题与精炼回答", 1)
questions = [
    ("什么是 Harness？", "Harness 是把模型变成可运行 Agent 的外层框架，负责上下文、工具、权限、生命周期、事件和恢复。模型负责推理，Harness 负责让推理安全、可控地落地。", "基础"),
    ("为什么要做“一切皆插件”？", "核心目的是降低耦合。新增能力通过稳定接口注册，核心循环不为每个功能增加分支；同时统一依赖、生命周期和故障回滚。但当前项目是插件化基础已落地，不是所有对象都已迁移。", "架构"),
    ("插件和 Provider 有什么区别？", "插件是部署和生命周期单元，Provider 是某类能力的实现接口。一个插件可以注册一个或多个 Provider，例如注册 LLM、Memory 或 Skill 的具体实现。", "架构"),
    ("PluginManager 做了什么？", "它发现插件、检查重复 ID 和依赖、做拓扑排序，然后依次 mount；失败会回滚已挂载插件，关闭时逆序释放 Registration。重点是可控生命周期，而不只是反射加载。", "源码"),
    ("为什么依赖要拓扑排序？", "被依赖插件必须先就绪，依赖它的插件才能挂载。拓扑排序能给出确定顺序；发现环时直接失败，避免运行到一半才出现空服务。", "算法"),
    ("为什么卸载要逆序？", "后挂载的插件通常依赖先挂载的服务，所以要先释放依赖方，再释放被依赖方，和栈展开类似。这样能避免关闭阶段访问已经销毁的资源。", "架构"),
    ("Scope 解决什么问题？", "Scope 让同一能力在 global、profile、agent 范围有不同实例或配置。普通配置可以在子 Scope 覆盖，但权限只能取交集，保证子 Agent 不能扩大父级权限。", "安全"),
    ("现在项目真的是一切皆插件吗？", "严格说不是。插件运行时、Telemetry 和 Skill 安装已经插件化，但 TUI 仍手工创建 LLM Client、ToolRegistry、Agent、MCP、Memory 等对象，所以是“插件化 Harness 基础 + 渐进迁移”。", "边界"),
    ("什么是 Skill 自蒸馏？", "它把 Agent 自己完成任务的轨迹提炼成可复用 Skill，不是训练神经网络。核心是从经验中抽取稳定流程，并通过证据、版本、审核和灰度把它变成受治理资产。", "基础"),
    ("为什么不能把整段对话直接交给模型生成 Skill？", "整段对话包含噪声、秘密、偶然错误和过拟合路径。项目先做选择、脱敏、Atom 化和聚类，再限制生成器只看引用证据，降低泄密和幻觉。", "设计"),
    ("Trajectory Atom 是什么？", "Atom 是围绕一个意图的最小可复用轨迹片段，包含 seq 范围、摘要、标签、使用过的 Skill、结果信号和源事件。范围是左闭右开，要求连续无重叠。", "数据模型"),
    ("为什么 seq 用左闭右开？", "它适合做长度计算和相邻区间拼接，end - start 就是跨度，相邻 Atom 可以让前一个 end 等于后一个 start，减少边界重复。", "细节"),
    ("规则 Atomizer 和 LLM Atomizer 怎么选？", "规则版确定、便宜、易测，适合作为基线；LLM 版语义能力强，适合复杂会话，但有成本和不确定性。项目不做静默 fallback，避免隐藏降级导致结果不可解释。", "权衡"),
    ("候选聚类怎么避免 Skill 爆炸？", "路由顺序是先匹配 active Skill，再合并 baby candidate，最后才考虑创建新候选；新候选和进入审核都有分数门槛。同一 Atom 的贡献还做幂等，避免重复加分。", "算法"),
    ("默认阈值是多少？", "新 Skill 分数门槛是 7，候选进入审核准备门槛是 10，Canary 概率是 0.2，最大重试 3 次。这些是可配置初值，不是生产最优值。", "配置"),
    ("怎样防止生成 Skill 幻觉？", "事实步骤必须引用 sourceEventSeqs，生成上下文只包含候选真正引用的 Atom 和事件。这样至少能验证每一步是否有轨迹证据，无法证明的内容不能通过校验。", "安全"),
    ("怎样防止 Skill 扩权？", "allowed_tools 只能取轨迹中实际使用过的工具与当前 Profile 允许工具的交集。即使生成器想加入更强工具，也会被服务端校验拒绝。", "安全"),
    ("为什么生成脚本不自动执行？", "脚本是最高风险产物，可能包含删除、联网或供应链操作。当前只把它作为待审查内容存储，不把“模型生成”直接变成“系统执行”。", "安全"),
    ("内容寻址版本有什么好处？", "版本 ID 由内容决定，相同内容天然去重；旧内容不可变，main/staging/pinned 只是指针。这样 diff、审计和回滚都有确定对象。", "版本"),
    ("Skill 怎样安装？", "main 激活后，SkillInstallationPlugin 先在临时目录准备文件，再替换到 .codepilot/skills/<name>。如果移动失败就恢复旧目录，避免半安装。", "可靠性"),
    ("Canary 为什么用稳定哈希？", "稳定哈希让同一 session 对同一 staging 版本始终走同一路，避免一次任务中版本来回切换，也让实验样本更可解释。", "灰度"),
    ("Canary 什么时候晋升？", "main 和 staging 都达到最小样本后，staging 的客观信号和总分不能低于 main，并且没有安全阻断。样本不足继续等待，超期保留 main。", "灰度"),
    ("LLM Judge 的作用是什么？", "它只补充评价文本质量，输入先脱敏，而且修正幅度受限。它不能单独触发晋升，最终仍由客观指标、样本门槛和安全规则决定。", "灰度"),
    ("回滚怎么做？", "把 main 或 pinned 指针切回指定的不可变版本，再重新物化；操作需要精确版本和确认，并写入 decisions.jsonl。不是重新生成，所以快且可审计。", "版本"),
    ("现在自蒸馏是自动还是手动？", "默认是关闭的。后端流水线、生成、版本、审核和 Canary 都已实现，但 TUI 没有在 SessionEnded 后自动扫描；当前主要是程序触发生成、人工命令审核激活。", "边界"),
    ("EvolutionWorker 已经自动工作了吗？", "Worker 类已实现启停和中断，但它接收宿主传入的 Runnable；当前 TUI 没有把结束会话扫描任务交给它，所以不能说主链已自动运行。", "源码"),
    ("为什么所有写命令要 --confirm？", "审核命令会改变 main、staging、pin 或 disabled 状态，属于高影响本地操作。精确版本加 --confirm 能防止模糊目标和聊天内容被误当授权。", "安全"),
    ("如何保证重复处理不会重复累计？", "候选贡献以 Atom 标识做幂等控制，同一个 Atom 再次进入不会重复加分。版本内容寻址也能避免相同产物重复生成不同版本。", "幂等"),
    ("为什么用事件日志而不是只读聊天记录？", "事件日志包含工具调用、结果、结束状态和恢复信息，比纯文本对话更完整；append-only 也方便重放、投影、Telemetry 和审计。", "事件"),
    ("你们的测试能证明生产可用吗？", "不能直接证明。当前 190 个测试和本机基准证明接口契约、边界和本地可靠性，但真实模型 SLA、生产流量阈值和统计显著性仍需要线上数据验证。", "边界"),
]
for i, (q, a, tag) in enumerate(questions, 1): add_qa(doc, i, q, a, tag)

page_break(doc)
set_heading(doc, "11. 业务场景问题与精炼回答", 1)
business = [
    ("如果一次会话中途失败，后来用户手动补救成功，能不能蒸馏？", "可以，但不能只看最后一句“成功”。Atom 要保留重试、工具错误和验证信号，贡献评分也要惩罚不稳定路径；生成时应提炼最终可靠步骤，而不是把偶然补救直接固化。"),
    ("会话里出现 API Key 怎么办？", "在 Atomizer 和生成器看到数据前先递归脱敏，覆盖用户消息、工具参数和嵌套输出；只保留规则版本和命中数。若扫描仍发现凭据特征，候选应 fail-closed，不能进入安装。"),
    ("多个团队做相似任务，怎样避免生成十个同义 Skill？", "先对 active Skill 做复用匹配，再合并 baby candidate，并结合 intent、tags、工具模式和结果信号做聚类。还要定期做候选治理，语义冲突无法可靠判断时交给人工合并。"),
    ("新 Skill 生成得很好，为什么还要人工审核？", "因为“看起来合理”不等于适合所有项目。审核需要检查证据、权限、项目专属路径、危险脚本和泛化程度；默认关自动生成和自动灰度，是用可控速度换安全。"),
    ("人工审核会不会成为瓶颈？", "会，所以前面用分数门槛和聚类降低候选量，审核界面提供 diff、来源和历史。后续可以按风险分级：低风险只需单人确认，高风险工具或脚本需要双人审核。"),
    ("Canary 的 staging 完成率高，但错误数也高，怎么决策？", "不能只看总分。项目要求客观信号不能劣于 main，并有安全阻断；错误数明显升高时应拒绝或延长观察，而不是让某个高权重指标掩盖风险。"),
    ("LLM Judge 说 staging 更好，但测试失败率更高，听谁的？", "听客观门禁。LLM Judge 只能有限修正，不能越过测试、错误和安全阻断；这种情况保持 main，并分析 staging 的具体失败轨迹。"),
    ("Windows 安装 Skill 时文件被占用怎么办？", "安装器使用临时目录和替换式移动，失败时恢复旧目录，保持可用版本不变。还应记录失败原因，允许重试，但不能留下半安装目录。"),
    ("自动演进任务重启后怎样恢复？", "把任务状态持久化到 EvolutionJobStore，启动时扫描未完成任务，依据幂等键继续；Atom 贡献和版本内容寻址保证重放不会重复累计或生成重复版本。当前 Worker 框架已有，但主链恢复编排仍需接线。"),
    ("用户不希望自己的会话用于学习怎么办？", "opt-out 是选择门禁，优先级高于业务收益；被排除会话不进入脱敏后的演进存储。还应提供可见的开关、状态和删除策略。"),
    ("lossy 会话为什么默认不用？", "事件缺失可能让步骤顺序、错误或最终验证不完整，生成的 Skill 会基于错误事实。默认排除更稳妥；如果业务要放开，应标记低置信度并提高审核要求。"),
    ("如何判断一个经验值得变成 Skill？", "至少看重复性、稳定性、可泛化性和业务价值。项目用贡献分和累计门槛做初筛，实际生产还应结合复用率、人工审核通过率、节省时间和风险等级动态调参。"),
    ("如果 Skill 过拟合绝对路径和项目名怎么办？", "生成前做脱敏和规范化，生成后校验是否包含来源项目的偶然常量；审核时看 diff 和源事件。可把路径、分支、版本号抽成参数，并用跨项目样本验证。"),
    ("如何让这套系统支持多租户？", "存储、Scope、密钥规则、候选和版本必须按 tenant 隔离；跨租户只能共享经过授权和再次脱敏的通用 Skill。Canary 指标也不能混算，否则会污染决策。"),
    ("怎样衡量这个亮点到底有没有价值？", "看复用率、一次完成率、验证通过率、平均重试、人工审核成本和回滚率。不能只统计生成了多少 Skill，因为数量多可能意味着聚类失败。"),
    ("如果候选一直达不到 10 分怎么办？", "先判断任务是否真的重复，不能为了产量降门槛。若业务重要但样本少，可以走人工创建或人工提升优先级，同时保留来源和审计。"),
    ("远程插件市场为什么没做？", "不受信任插件涉及签名、下载完整性、进程隔离、权限和供应链治理，风险远高于 classpath 受信任插件。本阶段先把本地生命周期契约做稳，是明确的范围取舍。"),
    ("怎么继续把项目改成真正“一切皆插件”？", "把 initializeProvider() 中的具体 new 迁到插件，通过 ServiceRegistry 按 Scope 解析 LLM、Tool、Memory、MCP、Agent Factory；TUI 只负责选择配置和启动 Scope。迁移要逐步做，用 LegacyComponentsPlugin 保兼容。"),
]
for i, (q, a) in enumerate(business, 1): add_qa(doc, i, q, a, "业务场景")

page_break(doc)
set_heading(doc, "12. 速记卡与诚实表达边界", 1)
set_heading(doc, "12.1 一张链路速记卡", 2)
add_table(doc, ["记忆词", "核心动作", "关键保护"], [
    ("选", "ended / opt-out / lossy gate", "数据资格"),
    ("洗", "recursive redaction", "秘密不下沉"),
    ("切", "half-open Atom", "边界可验证"),
    ("聚", "active -> baby -> new", "防候选爆炸"),
    ("写", "evidence-bound synthesis", "防幻觉、防扩权"),
    ("存", "content-addressed immutable version", "去重、审计、回滚"),
    ("审", "exact version + --confirm", "人工门禁"),
    ("验", "stable canary + objective gate", "小流量验证"),
], [1600, 4760, 3000])

set_heading(doc, "12.2 数字速记", 2)
add_callout(doc, "3 / 7 / 10 / 0.2", "最大重试 3；新候选门槛 7；进入审核准备门槛 10；Canary 初始概率 0.2。三个自动开关 enabled、autoGenerate、autoCanary 默认都是 false。", fill=PALE_GOLD, color="7A5A00")

set_heading(doc, "12.3 面试中应该怎么说", 2)
add_table(doc, ["容易说过头", "更准确的表达"], [
    ("项目已经是一切皆插件", "项目已落地插件运行时和部分真实插件，核心能力仍在渐进迁移"),
    ("系统会自动从每次会话学习", "演进后端已实现，但默认关闭，TUI 自动扫描尚未接线"),
    ("LLM 自动决定新 Skill 上线", "LLM 只参与可选原子化/评价，晋升受证据、样本、安全和人工门禁控制"),
    ("190 个测试证明生产稳定", "测试证明当前源码契约和本地边界，生产 SLA 仍需真实流量验证"),
    ("阈值 7/10 是最优参数", "它们是可配置初值，需要用审核通过率和线上指标调优"),
], [4050, 5310])

set_heading(doc, "12.4 最后 60 秒复盘", 2)
for s in [
    "Harness 管运行，Plugin 管生命周期，Provider 管能力实现，Scope 管生效范围。",
    "自蒸馏不是训练模型，而是把成功轨迹沉淀成可治理 Skill。",
    "链路：选、洗、切、聚、写、存、审、验。",
    "安全：先脱敏、证据绑定、权限交集、脚本不执行、精确确认。",
    "可靠性：幂等贡献、内容寻址、原子安装、稳定 Canary、不可变回滚。",
    "真实边界：后端已实现，默认关闭；自动扫描尚未接入 TUI；插件化仍在迁移。",
]: add_bullet(doc, s)

set_heading(doc, "附录 A：证据与验证范围", 1)
add_body(doc, "本文基于当前仓库的 Java 源码和项目内文档整理，重点证据包括：docs/architecture/plugin-harness-runtime.md、docs/skill-evolution.md、docs/implementation-status.md、docs/validation-report.md，以及 src/main/java/com/codepilot/runtime/plugin、src/main/java/com/codepilot/evolution 和 CodePilotModel.initializeProvider()。")
add_body(doc, "验证报告记录日期为 2026-08-15。外部 Provider 真实服务可用性、生产流量下的阈值优劣、远程不受信任插件沙箱不属于本地自动化测试已经证明的范围。")

page_break(doc)
set_heading(doc, "附录 B：建议练习方式", 1)
add_numbered_list(doc, [
    "第一天：不看答案，画出八阶段链路；每个阶段说出一个风险。",
    "第二天：口述 30 秒和 90 秒介绍，录音后删掉空话和过度承诺。",
    "第三天：随机抽 10 道技术题，每题控制在 30-45 秒。",
    "第四天：练 5 道业务题，回答必须包含指标、失败处理和当前边界。",
    "面试前：只看第 12 章，确保默认开关和 3/7/10/0.2 不说错。",
])

# Avoid a lone heading at document end.
add_body(doc, "建议把答案说成自己的经历：先讲你解决的耦合或重复劳动，再讲机制，最后主动交代尚未接入的自动化边界。这样比堆砌名词更可信。")

doc.core_properties.title = "CodePilot 插件化 Harness 与 Skill 自蒸馏：从零到面试实战"
doc.core_properties.subject = "源码导向知识文档与面试问答"
doc.core_properties.author = "CodePilot Project"
doc.core_properties.keywords = "Harness, Plugin, Skill Evolution, Self-Distillation, Java, AI Agent"
doc.save(OUT)
print(str(OUT))
