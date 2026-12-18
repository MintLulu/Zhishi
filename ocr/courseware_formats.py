"""Bounded document readers. No file extraction, links, macros or script execution."""
import csv
import io
import json
import posixpath
import re
import zipfile
from html.parser import HTMLParser
from itertools import islice
from urllib.parse import unquote

from defusedxml import ElementTree as ET
import pypdfium2 as pdf
import xlrd

IMAGES = {"png", "jpeg", "jpg", "gif", "bmp", "webp"}
PLAIN = {"txt", "text", "md", "markdown", "csv", "json", "xml", "html", "htm"}
DOCS = PLAIN | {"docx", "pptx", "pdf", "epub", "zip", "xls", "xlsx"}
MB = 1024 * 1024
MAX_PDF_PAGES = 500


class ExtractionError(ValueError):
    """Stable internal error code. Never forward exception text or file contents."""


class ExtractionLimit(ExtractionError):
    def __init__(self):
        super().__init__("EXTRACT_LIMIT")


def xml(raw):
    if raw.count(b"<") > 300_000:
        raise ExtractionLimit()
    return ET.fromstring(raw, forbid_dtd=True)


def tag(el):
    return el.tag.rsplit("}", 1)[-1]


def local_path(base, link):
    path = posixpath.normpath(posixpath.join(posixpath.dirname(base), unquote(link)))
    if path.startswith(("/", "../")) or ":" in path or "\\" in path:
        raise ValueError("Invalid path")
    return path


class Archive:
    def __init__(self, data, budget):
        if data.count(b"PK\x01\x02") > 500:
            raise ExtractionLimit()
        if not data.startswith(b"PK\x03\x04"):
            raise ValueError("Invalid ZIP directory")
        self.z = zipfile.ZipFile(io.BytesIO(data))
        self.names = set()
        self.budget = budget
        for item in self.z.infolist():
            name = item.filename
            budget["entries"] -= 1
            budget["size"] -= item.file_size
            if min(budget.values()) < 0 or item.file_size > 12 * MB:
                raise ExtractionLimit()
            if item.flag_bits & 1:
                raise ExtractionError("FILE_ENCRYPTED")
            if (name in self.names or local_path("", name) != name.rstrip("/") or ".." in name.split("/")):
                raise ValueError("Unsafe archive")
            self.names.add(name)

    def read(self, name):
        if self.z.getinfo(name).file_size > self.budget["reads"]:
            raise ExtractionLimit()
        data = self.z.read(name)
        self.budget["reads"] -= len(data)
        return data


class VisibleText(HTMLParser):
    def __init__(self):
        super().__init__()
        self.hidden = 0
        self.parts = []

    def handle_starttag(self, name, attrs):
        if name in ("head", "script", "style", "template"):
            self.hidden += 1
        elif name in ("p", "br", "div", "li", "tr", "h1", "h2", "h3", "td"):
            self.parts.append("\n")

    def handle_endtag(self, name):
        if name in ("head", "script", "style", "template") and self.hidden:
            self.hidden -= 1

    def handle_data(self, text):
        if not self.hidden:
            self.parts.append(text)


def plain(ext, data):
    if len(data) > MB:
        raise ExtractionLimit()
    text = data.decode("utf-8-sig")
    if "\0" in text:
        raise ValueError("Binary text")
    if ext in ("html", "htm"):
        parser = VisibleText()
        parser.feed(text)
        parser.close()
        return "".join(parser.parts)
    if ext == "xml":
        return "\n".join(xml(data).itertext())
    if ext == "json":
        return json.dumps(json.loads(text), ensure_ascii=False)
    if ext == "csv":
        return "\n".join("\t".join(row) for row in csv.reader(io.StringIO(text), strict=True))
    return text


def text_runs(node):
    return "".join(el.text or "" for el in node.iter() if tag(el) == "t")


def numbered(names, pattern):
    return sorted((int(m[1]), name) for name in names if (m := re.fullmatch(pattern, name)))


def office(archive, ext):
    slides = [(1, "word/document.xml")] if ext == "docx" else numbered(
        archive.names, r"ppt/slides/slide([0-9]+)\.xml")
    if not slides:
        raise ValueError("Missing content")
    seen = set()
    for index, name in slides:
        root = xml(archive.read(name))
        paragraphs = []
        for p in root.iter():
            if tag(p) != "p":
                continue
            # Text inside a nested textbox belongs to the inner paragraph.
            runs, stack, heading = [], list(reversed(p)), False
            while stack:
                el = stack.pop()
                kind = tag(el)
                if kind == "p":
                    continue
                if kind == "pStyle":
                    heading = any(v.lower().startswith(("heading", "标题")) for v in el.attrib.values())
                if kind == "t":
                    runs.append(el.text or "")
                if kind in ("br", "tab"):
                    runs.append(" ")
                stack.extend(reversed(el))
            if runs:
                paragraphs.append(("# " if heading else "") + "".join(runs))
        label = "正文" if ext == "docx" else f"幻灯片 {index}"
        yield label, "\n".join(paragraphs), None
        rel = posixpath.join(posixpath.dirname(name), "_rels", posixpath.basename(name)+".rels")
        if rel not in archive.names:
            continue
        refs = {value for el in root.iter() for key, value in el.attrib.items()
                if key.endswith(("}embed", "}id"))}
        for link in xml(archive.read(rel)):
            if (link.get("TargetMode") == "External" or link.get("Id") not in refs
                    or not link.get("Type", "").endswith("/image")):
                continue
            target = link.get("Target", "")
            path = local_path("" if target.startswith("/") else name, target.lstrip("/"))
            if path not in seen and path in archive.names:
                seen.add(path)
                yield label + " · 配图", None, lambda target=path: archive.read(target)


def sheets(archive):
    strings = []
    if "xl/sharedStrings.xml" in archive.names:
        strings = [text_runs(s) for s in xml(archive.read("xl/sharedStrings.xml"))]
    files = numbered(archive.names, r"xl/worksheets/sheet([0-9]+)\.xml")
    if not files:
        raise ValueError("Missing sheets")
    for number, name in files:
        length = 0
        for row in xml(archive.read(name)).iter():
            if tag(row) != "row":
                continue
            cells = []
            for cell in row:
                value = next((v.text or "" for v in cell if tag(v) == "v"), "")
                if cell.get("t") == "s":
                    value = strings[int(value)]
                if cell.get("t") == "inlineStr":
                    value = text_runs(cell)
                length += len(value)
                if length > MB:
                    raise ExtractionLimit()
                cells.append(value)
            yield f"工作表 {number}", "\t".join(cells), None


def epub(archive):
    package = next(n.get("full-path") for n in xml(archive.read("META-INF/container.xml")).iter()
                   if tag(n) == "rootfile")
    root = xml(archive.read(package))
    items = {n.get("id"): n.get("href") for n in root.iter() if tag(n) == "item"}
    for i, item in enumerate((n for n in root.iter() if tag(n) == "itemref"), 1):
        name = local_path(package, items[item.get("idref")])
        yield f"章节 {i}", plain("html", archive.read(name)), None

def render(page, scale, crop=(0, 0, 0, 0)):
    bitmap = page.render(scale=scale, crop=crop)
    try:
        return bitmap.to_pil().copy()
    finally:
        bitmap.close()


def pdf_parts(data, notes):
    if not data.startswith(b"%PDF-"):
        raise ValueError("Invalid PDF")
    try:
        doc = pdf.PdfDocument(data)
    except pdf.PdfiumError as exc:
        if exc.err_code in (pdf.raw.FPDF_ERR_PASSWORD, pdf.raw.FPDF_ERR_SECURITY):
            raise ExtractionError("FILE_ENCRYPTED") from exc
        raise
    try:
        if len(doc) > MAX_PDF_PAGES:
            raise ExtractionError("PDF_PAGE_LIMIT")
        for index in range(len(doc)):
            page = doc[index]
            try:
                label = f"第 {index + 1} 页"
                textpage = page.get_textpage()
                text = textpage.get_text_bounded().strip()
                textpage.close()
                if text:
                    yield label, text, None
                w, h = page.get_size()
                if min(w, h) < 1 or max(w, h) > 20000:
                    raise ExtractionLimit()
                scale = min(2.2, 1800/max(w, h))
                if not any(c.isalnum() for c in text):
                    yield label, None, lambda p=page, s=scale: render(p, s)
                else:
                    objects = page.get_objects(filter=[pdf.raw.FPDF_PAGEOBJ_IMAGE])
                    boxes = []
                    rotated = False
                    for ordinal, obj in enumerate(islice(objects, 33)):
                        if ordinal == 32:
                            notes.add(label + " 配图数量过多，仅检查前 32 项")
                            break
                        if page.get_rotation():
                            yield label+" · 图文", None, lambda p=page, s=scale: render(p, s)
                            rotated = True
                            break
                        x, y, right, top = obj.get_bounds()
                        x, y, right, top = max(x, 0), max(y, 0), min(w, right), min(h, top)
                        if min(right-x, top-y) < 10:
                            continue
                        boxes.append((x, y, right, top))
                    if not rotated and boxes:
                        # Skip smaller boxes already contained inside a larger composited crop.
                        selected = []
                        for box in sorted(boxes, key=lambda b: (b[2]-b[0])*(b[3]-b[1]), reverse=True):
                            area = (box[2]-box[0]) * (box[3]-box[1])
                            covered = False
                            for outer in selected:
                                iw = max(0, min(box[2], outer[2]) - max(box[0], outer[0]))
                                ih = max(0, min(box[3], outer[3]) - max(box[1], outer[1]))
                                if iw * ih >= 0.90 * area:
                                    covered = True
                                    break
                            if not covered:
                                selected.append(box)
                        selected.sort(key=lambda b: (-b[3], b[0]))
                        for x, y, right, top in selected:
                            bw, bh = right - x, top - y
                            crop = (x, y, w-right, h-top)
                            zoom = min(4.0, 2000/max(bw, bh), (2_400_000/(bw*bh))**0.5)
                            yield label+" · 配图", None, lambda p=page, s=zoom, c=crop: render(p, s, c)
            finally:
                page.close()
    finally:
        doc.close()


def parts(ext, data, budget, notes):
    if ext in IMAGES:
        yield "图片", None, data
    elif ext in PLAIN:
        yield "正文", plain(ext, data), None
    elif ext == "pdf":
        yield from pdf_parts(data, notes)
    elif ext == "xls":
        if not data.startswith(bytes.fromhex("D0CF11E0A1B11AE1")):
            raise ValueError("Invalid XLS")
        book = xlrd.open_workbook(file_contents=data, on_demand=True, ragged_rows=True)
        try:
            for i in range(book.nsheets):
                sheet = book.sheet_by_index(i)
                for row in sheet.get_rows():
                    yield sheet.name, "\t".join(str(c.value) for c in row), None
                book.unload_sheet(i)
        finally:
            book.release_resources()
    else:
        archive = Archive(data, budget)
        try:
            if ext in ("docx", "pptx"):
                yield from office(archive, ext)
            elif ext == "xlsx":
                yield from sheets(archive)
            elif ext == "epub":
                yield from epub(archive)
            elif ext == "zip":
                for name in sorted(archive.names):
                    if name.endswith("/"):
                        continue
                    kind = name.rsplit(".", 1)[-1].lower()
                    if kind not in (DOCS | IMAGES) - {"zip"}:
                        notes.add("压缩包内的嵌套 ZIP 或不支持的格式已跳过")
                        continue
                    budget["files"] -= 1
                    if budget["files"] < 0:
                        raise ExtractionLimit()
                    try:
                        payload = archive.read(name)
                        for source, text, image in parts(kind, payload, budget, notes):
                            yield name[:120] + " · " + source, text, image
                    except (ValueError, KeyError, csv.Error, zipfile.BadZipFile, ET.ParseError,
                            pdf.PdfiumError, xlrd.biffh.XLRDError):
                        if min(budget.values()) < 0:
                            raise
                        notes.add(name[:120] + " 无法解析，已跳过")
            else:
                raise ValueError("Unknown type")
        finally:
            archive.z.close()
